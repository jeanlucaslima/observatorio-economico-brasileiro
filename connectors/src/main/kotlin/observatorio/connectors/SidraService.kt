package observatorio.connectors

import com.fasterxml.jackson.databind.JsonNode
import java.net.URI
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import observatorio.knowledge.Dataset
import observatorio.knowledge.Distribution
import observatorio.knowledge.Evidence
import observatorio.knowledge.EvidenceClaim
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

/** One variable of a table. [unit] is what the source calls its unit, checked on every value. */
data class SidraVariable(val code: Int, val unit: String)

/** One SIDRA table, which is one dataset. [variables] gives the variable behind each described series. */
data class SidraTable(
    val number: Int,
    val dataset: Dataset,
    val distribution: Distribution,
    val series: List<SeriesDescriptor>,
    val variables: Map<String, SidraVariable>,
) {
    init {
        require(variables.keys == series.map { it.seriesId }.toSet()) { "Each series needs its variable" }
        require(variables.values.distinctBy { it.code }.size == variables.size) { "Two series share a variable" }
    }
}

/**
 * Monthly national series from IBGE's SIDRA API.
 *
 * - The first row names the columns. It is checked, because moving quarters look exactly like months otherwise.
 * - A window without values gets only that row.
 * - Values may be symbols: `...` not available, `..` not applicable, `X` withheld.
 */
class SidraService(private val tables: List<SidraTable>) : SourceService {
    override val interpreter = Interpreter("ibge-sidra", "1")
    override val datasets = tables.map { DatasetDescriptor(it.dataset, listOf(DistributionDescriptor(it.distribution)), it.series) }

    override fun plan(need: SyncNeed): List<RequestGroup> {
        val table = tables.single { it.distribution.id == need.distributionId }
        val codes = need.seriesIds.map { requireNotNull(table.variables[it]) { "Unknown series '$it'" }.code }
        val (from, to) = YearMonth.from(need.from) to YearMonth.from(need.to)
        val uri = "${table.distribution.url}/values/t/${table.number}/n1/all/v/${codes.joinToString(",")}/p/${from.format(MONTH)}-${to.format(MONTH)}"
        return listOf(RequestGroup(need.seriesIds, from.atDay(1), to.atEndOfMonth(), listOf(SourceRequest(table.distribution.id, URI(uri)))))
    }

    override fun interpret(artifacts: List<Artifact>): Interpretation {
        val artifact = artifacts.single()
        val (number, codes, first, last) = checkNotNull(ADDRESS.find(artifact.retrieval.requestUrl)) { "Not a SIDRA request" }.destructured
        val table = tables.single { it.number == number.toInt() }
        val asked = codes.split(",").associateWith { code -> table.variables.entries.single { it.value.code == code.toInt() } }
        val months = YearMonth.parse(first, MONTH)..YearMonth.parse(last, MONTH)

        val rows = artifact.json()?.takeIf { it.isArray && !it.isEmpty } ?: return unusable("ibge-sidra.layout", artifact, "Not a table")
        val columns = rows.first().properties().associate { it.value.asText() to it.key }
        val variable = columns["Variável (Código)"]
        val month = columns["Mês (Código)"]
        if (variable == null || month == null || columns["Valor"] != "V" || columns["Unidade de Medida"] != "MN") {
            return unusable("ibge-sidra.layout", artifact, "Not a monthly table with the expected columns")
        }

        val problems = rows.drop(1).withIndex().mapNotNull { (i, row) -> check(row, artifact, "/${i + 1}", asked, variable, month, months) }
        val unreadable = problems.mapTo(mutableSetOf()) { it.evidence.single().locator }
        val candidates = rows.drop(1).withIndex().filter { "/${it.index + 1}" !in unreadable }.map { (i, row) ->
            val text = row["V"].asText()
            ObservationCandidate(
                asked.getValue(row[variable].asText()).key, ReferencePeriod.month(YearMonth.parse(row[month].asText(), MONTH)), number(text),
                if (text in SYMBOLS) ValueKind.MISSING else ValueKind.OBSERVED,
                listOf(Evidence(artifact.retrieval.id, EvidenceClaim.OBSERVATION_VALUE, "/${i + 1}/V")), missingReason = SYMBOLS[text],
            )
        }
        return Interpretation(
            candidates, asked.values.map { StatedCoverage(it.key, months.start.atDay(1), months.endInclusive.atDay(1)) }, problems,
        )
    }

    private fun check(
        row: JsonNode, artifact: Artifact, locator: String, asked: Map<String, Map.Entry<String, SidraVariable>>,
        variableColumn: String, monthColumn: String, months: ClosedRange<YearMonth>,
    ) = run {
        val served = asked[row.path(variableColumn).asText()]
        val month = runCatching { YearMonth.parse(row.path(monthColumn).asText(), MONTH) }.getOrNull()
        val text = row.path("V").asText()
        fun problem(rule: String, message: String) =
            problem("ibge-sidra.$rule", artifact, "$message: ${row.toString().take(300)}", locator, served?.key, month?.atDay(1))
        when {
            served == null -> problem("variable", "Not a variable that was asked for")
            month == null || month !in months -> problem("month", "Not a month that was asked for")
            text in SYMBOLS -> null
            number(text) == null -> problem("value", "Neither a number nor a known symbol")
            row.path("MN").asText() != served.value.unit -> problem("unit", "Expected unit '${served.value.unit}'")
            else -> null
        }
    }

    private companion object {
        val MONTH: DateTimeFormatter = DateTimeFormatter.ofPattern("uuuuMM")
        val ADDRESS = Regex("""/values/t/(\d+)/n1/all/v/([\d,]+)/p/(\d{6})-(\d{6})$""")
        val SYMBOLS = mapOf("..." to MissingReason.UNAVAILABLE, ".." to MissingReason.UNAVAILABLE, "X" to MissingReason.SUPPRESSED)
    }
}
