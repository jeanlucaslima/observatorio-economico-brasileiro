package observatorio.connectors

import com.fasterxml.jackson.databind.JsonNode
import java.net.URI
import java.time.LocalDate
import java.time.YearMonth
import observatorio.knowledge.Dataset
import observatorio.knowledge.Distribution
import observatorio.knowledge.Evidence
import observatorio.knowledge.EvidenceClaim
import observatorio.knowledge.Finding
import observatorio.knowledge.Interpreter
import observatorio.knowledge.MissingReason
import observatorio.knowledge.ReferencePeriod
import observatorio.knowledge.ValueKind
import observatorio.source.Artifact
import observatorio.source.DatasetDescriptor
import observatorio.source.DistributionDescriptor
import observatorio.source.Interpretation
import observatorio.source.ObservationCandidate
import observatorio.source.RequestGroup
import observatorio.source.SeriesDescriptor
import observatorio.source.SourceRequest
import observatorio.source.SourceService
import observatorio.source.StatedCoverage
import observatorio.source.SyncNeed

/** How often a table has values. A period is identified by its first month. [label] heads the column of its codes. */
enum class SidraPeriod(internal val months: Int, internal val label: String) {
    MONTH(1, "Mês (Código)"),
    QUARTER(3, "Trimestre (Código)"),
    YEAR(12, "Ano (Código)"),
    ;

    internal fun containing(date: LocalDate): YearMonth = YearMonth.of(date.year, (date.monthValue - 1) / months * months + 1)

    internal fun reference(start: YearMonth) = ReferencePeriod(start.atDay(1), start.plusMonths(months - 1L).atEndOfMonth())

    /** `202603` is March of a monthly table, but the third quarter of a quarterly one. */
    internal fun code(start: YearMonth) = "${if (this == YEAR) start.year else start.year * 100 + (start.monthValue - 1) / months + 1}"

    internal fun parse(code: String): YearMonth? {
        val (year, part) = CODE.matchEntire(code)?.destructured ?: return null
        if (part.isEmpty() != (this == YEAR)) return null
        val number = part.ifEmpty { "1" }.toInt()
        return if (number in 1..12 / months) YearMonth.of(year.toInt(), (number - 1) * months + 1) else null
    }

    private companion object {
        val CODE = Regex("""(\d{4})(\d{2})?""")
    }
}

/**
 * One series of a table: a variable, narrowed to one category of each classification in [categories]
 * (classification to category) and to one [state] (IBGE's two digits) or [municipality] (seven digits),
 * or to Brazil if both are null.
 *
 * [unit] is what the source calls its unit, checked on every value.
 */
data class SidraVariable(
    val code: Int,
    val unit: String,
    val categories: Map<Int, Long> = emptyMap(),
    val state: String? = null,
    val municipality: String? = null,
) {
    /** IBGE's number for the territorial level. */
    internal val level get() = when {
        municipality != null -> 6
        state != null -> 3
        else -> 1
    }
}

/**
 * One way to ask for a SIDRA table. [variables] gives what is behind each described series.
 *
 * All series share the classifications and the territorial level, because they share requests. Configure
 * others as another [SidraTable] with its own distribution. It may belong to the same dataset.
 */
data class SidraTable(
    val number: Int,
    val dataset: Dataset,
    val distribution: Distribution,
    val series: List<SeriesDescriptor>,
    val variables: Map<String, SidraVariable>,
    val period: SidraPeriod = SidraPeriod.MONTH,
    /** The last day of a table that has ended. Nothing later is asked for. */
    val through: LocalDate? = null,
) {
    /** 1 for Brazil, 3 for states and 6 for municipalities. */
    internal val level = variables.values.maxOfOrNull { it.level } ?: 1

    /** The municipalities a request lists. States and Brazil are asked for with `all`. */
    internal val municipalities = variables.values.mapNotNull { it.municipality }.toSortedSet()

    init {
        require(variables.keys == series.map { it.seriesId }.toSet()) { "Each series needs its variable" }
        require(variables.values.distinctBy { it.copy(unit = "") }.size == variables.size) { "Two series share a variable" }
        require(variables.values.distinctBy { it.categories.keys }.size <= 1) { "All series of a table need the same classifications" }
        require(variables.values.all { it.level == level }) { "National series, states and municipalities need a table each" }
        require(variables.values.all { it.state == null || it.municipality == null }) { "A series has one place" }
        require(municipalities.all { MUNICIPALITY.matches(it) }) { "Not a municipality among $municipalities" }
        require(variables.values.all { it.state == null || it.state in STATES }) { "Not a state: ${variables.values.mapNotNull { it.state } - STATES}" }
    }

    internal companion object {
        val MUNICIPALITY = Regex("""\d{7}""")
        val STATES = setOf(
            "11", "12", "13", "14", "15", "16", "17", "21", "22", "23", "24", "25", "26", "27", "28", "29",
            "31", "32", "33", "35", "41", "42", "43", "50", "51", "52", "53",
        )
    }
}

/**
 * Monthly, quarterly and yearly series from IBGE's SIDRA API, for Brazil, its states or some municipalities.
 *
 * - The first row names the columns. It is checked, because moving quarters look exactly like months otherwise.
 * - A window without values gets only that row.
 * - The answer has every combination of what was asked for, and all states or all listed municipalities. Those that are not a series are skipped.
 * - Values may be symbols: `...` not available, `..` not applicable, `X` withheld, `-` nothing to count.
 */
class SidraService(private val tables: List<SidraTable>) : SourceService {
    override val interpreter = Interpreter("ibge-sidra", "1")
    override val datasets = tables.groupBy { it.dataset }.map { (dataset, tables) ->
        DatasetDescriptor(dataset, tables.map { DistributionDescriptor(it.distribution) }, tables.flatMap { it.series })
    }

    init {
        require(tables.distinctBy { it.distribution.id }.size == tables.size) { "Each table needs its own distribution" }
    }

    /** Groups also name the series that were not needed but come with the answer, since they will be read too. */
    override fun plan(need: SyncNeed): List<RequestGroup> {
        val table = tables.single { it.distribution.id == need.distributionId }
        val selection = Selection.of(need.seriesIds.map { requireNotNull(table.variables[it]) { "Unknown series '$it'" } })
        val series = (need.seriesIds + table.variables.filterValues(selection::includes).keys).distinct()
        val perPeriod = selection.combinations * when (table.level) {
            3 -> SidraTable.STATES.size
            6 -> table.municipalities.size
            else -> 1
        }
        val places = if (table.level == 6) table.municipalities.joinToString(",") else "all"
        require(perPeriod <= MAX_VALUES) { "One period of table ${table.number} already has $perPeriod values" }
        val months = MAX_VALUES / perPeriod * table.period.months

        val last = table.period.containing(minOf(need.to, table.through ?: need.to))
        return generateSequence(table.period.containing(need.from)) { it.plusMonths(months) }.takeWhile { it <= last }.map { from ->
            val to = minOf(last, from.plusMonths(months - table.period.months))
            val uri = "${table.distribution.url}/values/t/${table.number}/n${table.level}/$places/v/${selection.variables.joinToString(",")}" +
                "/p/${table.period.code(from)}-${table.period.code(to)}" +
                selection.categories.entries.joinToString("") { (classification, categories) -> "/c$classification/${categories.joinToString(",")}" }
            RequestGroup(series, from.atDay(1), table.period.reference(to).end, listOf(SourceRequest(table.distribution.id, URI(uri))))
        }.toList()
    }

    override fun interpret(artifacts: List<Artifact>): Interpretation {
        val artifact = artifacts.single()
        val table = tables.single { it.distribution.id == artifact.retrieval.distributionId }
        val (number, level, places, codes, first, last, filters) =
            checkNotNull(ADDRESS.find(artifact.retrieval.requestUrl)) { "Not a SIDRA request" }.destructured
        val selection = Selection(
            codes.split(",").mapTo(linkedSetOf()) { it.toInt() },
            FILTER.findAll(filters).associate { it.groupValues[1].toInt() to it.groupValues[2].split(",").mapTo(linkedSetOf()) { id -> id.toLong() } },
        )
        // Municipalities are listed in the request, so only those are asked for.
        val listed = if (places == "all") emptySet() else places.split(",").toSet()
        val asked = table.variables.filterValues { selection.includes(it) && (it.municipality == null || it.municipality in listed) }
        check(
            number.toInt() == table.number && level.toInt() == table.level && (table.level == 6) == listed.isNotEmpty() &&
                Selection.of(asked.values) == selection,
        ) {
            "Not a request for the series of ${table.distribution.id}"
        }
        val window = checkNotNull(table.period.parse(first))..checkNotNull(table.period.parse(last))

        val rows = artifact.json()?.takeIf { it.isArray && !it.isEmpty } ?: return unusable("ibge-sidra.layout", artifact, "Not a table")
        val columns = Columns.of(rows.first(), table, selection)
            ?: return unusable("ibge-sidra.layout", artifact, "Not a ${table.period.name.lowercase()}ly table with the expected columns")

        val seriesByKey = asked.entries.associate { (id, variable) -> variable.copy(unit = "") to id }
        val symbols = if (table.period == SidraPeriod.MONTH && table.level == 1 && selection.categories.isEmpty()) SYMBOLS else SYMBOLS + NOTHING
        val candidates = mutableListOf<ObservationCandidate>()
        val problems = mutableListOf<Finding>()
        rows.drop(1).forEachIndexed { i, row ->
            val key = columns.key(row, table, selection, listed)
            val series = seriesByKey[key]
            val start = table.period.parse(row.path(columns.period).asText())
            val text = row.path("V").asText()
            val value = number(text)
            fun report(rule: String, message: String) {
                problems += problem("ibge-sidra.$rule", artifact, "$message: ${row.toString().take(300)}", "/${i + 1}", series, start?.atDay(1))
            }
            val kind = table.period.name.lowercase()
            when {
                row.path(columns.variable).asText().toIntOrNull() !in selection.variables -> report("variable", "Not a variable that was asked for")
                key == null -> report("coordinate", "Not a place or category that was asked for")
                series == null -> Unit
                start == null || start !in window -> report(kind, "Not a $kind that was asked for")
                text !in symbols && value == null -> report("value", "Neither a number nor a known symbol")
                text !in symbols && row.path("MN").asText() != asked.getValue(series).unit -> report("unit", "Expected unit '${asked.getValue(series).unit}'")
                else -> candidates += ObservationCandidate(
                    series, table.period.reference(start), value, if (text in symbols) ValueKind.MISSING else ValueKind.OBSERVED,
                    listOf(Evidence(artifact.retrieval.id, EvidenceClaim.OBSERVATION_VALUE, "/${i + 1}/V")), missingReason = symbols[text],
                )
            }
        }
        return Interpretation(candidates, asked.keys.map { StatedCoverage(it, window.start.atDay(1), window.endInclusive.atDay(1)) }, problems)
    }

    /** What a request asks for: every combination of these. */
    private data class Selection(val variables: Set<Int>, val categories: Map<Int, Set<Long>>) {
        val combinations get() = categories.values.fold(variables.size.toLong()) { product, it -> product * it.size }

        fun includes(series: SidraVariable) = series.code in variables && series.categories.keys == categories.keys &&
            series.categories.all { (classification, category) -> category in categories.getValue(classification) }

        companion object {
            fun of(series: Collection<SidraVariable>) = Selection(
                series.mapTo(linkedSetOf()) { it.code },
                series.flatMap { it.categories.entries }.groupBy({ it.key }, { it.value }).toSortedMap().mapValues { it.value.toSet() },
            )
        }
    }

    /** Where to find each coordinate of a row. */
    private class Columns(val territory: String, val variable: String, val period: String, val classifications: Map<Int, String>) {
        /** The coordinates of [row] as a series without unit, or null if one of them was not asked for. */
        fun key(row: JsonNode, table: SidraTable, selection: Selection, listed: Set<String>): SidraVariable? {
            val place = row.path(territory).asText()
            val expected = when (table.level) {
                3 -> SidraTable.STATES
                6 -> listed
                else -> BRAZIL
            }
            if (place !in expected) return null
            val code = selection.variables.find { it.toString() == row.path(variable).asText() } ?: return null
            val categories = classifications.mapValues { (classification, column) ->
                selection.categories.getValue(classification).find { it.toString() == row.path(column).asText() } ?: return null
            }
            return SidraVariable(code, "", categories, place.takeIf { table.level == 3 }, place.takeIf { table.level == 6 })
        }

        companion object {
            /**
             * Null if [header] is not what [table] should have. Classifications are headed by their names,
             * which we do not know, so they are the remaining dimensions, in the order they were asked for.
             */
            fun of(header: JsonNode, table: SidraTable, selection: Selection): Columns? {
                val columns = header.properties().associate { it.value.asText() to it.key }
                val heading = when (table.level) {
                    3 -> "Unidade da Federação (Código)"
                    6 -> "Município (Código)"
                    else -> "Brasil (Código)"
                }
                val territory = columns[heading] ?: return null
                val variable = columns["Variável (Código)"] ?: return null
                val period = columns[table.period.label] ?: return null
                val others = header.properties().mapNotNull { DIMENSION.matchEntire(it.key) }.sortedBy { it.groupValues[1].toInt() }.map { it.value } -
                    setOf(territory, variable, period)
                if (columns["Valor"] != "V" || columns["Unidade de Medida"] != "MN" || others.size != selection.categories.size) return null
                return Columns(territory, variable, period, selection.categories.keys.zip(others).toMap())
            }
        }
    }

    private companion object {
        /** Per request. IBGE's own limit is not verified, and others report failures above 50,000. */
        const val MAX_VALUES = 20_000L
        val ADDRESS = Regex("""/values/t/(\d+)/n([136])/(all|\d+(?:,\d+)*)/v/(\d+(?:,\d+)*)/p/(\d+)-(\d+)((?:/c\d+/\d+(?:,\d+)*)*)$""")
        val FILTER = Regex("""/c(\d+)/([\d,]+)""")
        val DIMENSION = Regex("""D(\d+)C""")
        val BRAZIL = setOf("1")
        val SYMBOLS = mapOf("..." to MissingReason.UNAVAILABLE, ".." to MissingReason.UNAVAILABLE, "X" to MissingReason.SUPPRESSED)

        /**
         * IBGE uses it where there is nothing to count, such as wheat in Acre. We do not turn that into a zero.
         * Monthly national tables without classifications still refuse it, as version 1 always has.
         */
        val NOTHING = "-" to MissingReason.UNAVAILABLE
    }
}
