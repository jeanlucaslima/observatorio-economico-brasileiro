package observatorio.connectors

import java.math.BigDecimal
import java.net.URI
import java.net.URISyntaxException
import java.time.Duration
import java.time.LocalDate
import java.time.YearMonth
import observatorio.knowledge.Dataset
import observatorio.knowledge.Dimension
import observatorio.knowledge.Distribution
import observatorio.knowledge.Evidence
import observatorio.knowledge.EvidenceClaim
import observatorio.knowledge.Finding
import observatorio.knowledge.Frequency
import observatorio.knowledge.GeographyScheme
import observatorio.knowledge.Indicator
import observatorio.knowledge.Interpreter
import observatorio.knowledge.KNOWLEDGE_ZONE
import observatorio.knowledge.MeasurementUnit
import observatorio.knowledge.ReferencePeriod
import observatorio.knowledge.Series
import observatorio.knowledge.Source
import observatorio.knowledge.Transformation
import observatorio.knowledge.ValueKind
import observatorio.source.AfterPeriodEnds
import observatorio.source.Artifact
import observatorio.source.DatasetDescriptor
import observatorio.source.DistributionDescriptor
import observatorio.source.EveryMonths
import observatorio.source.HistoricalCoverage
import observatorio.source.Interpretation
import observatorio.source.ObservationCandidate
import observatorio.source.RequestGroup
import observatorio.source.RevisionPolicy
import observatorio.source.RevisionScope
import observatorio.source.SeriesDescriptor
import observatorio.source.SourceRequest
import observatorio.source.SourceService
import observatorio.source.StatedCoverage
import observatorio.source.SyncNeed

internal val MEMP = Source("memp", "MEMP", "Ministério do Empreendedorismo, da Microempresa e da Empresa de Pequeno Porte", "https://www.gov.br/memp")

/** Its files kept by `capture` are in `Archives.kt`. The licence is the one the footer of the site states. It allows no derived works, so republishing needs a decision. */
internal val MAPA = Dataset(
    "memp-mapa-de-empresas", "MAPA_EMPRESAS", "Mapa de Empresas: arquivos mensais de dados", MEMP.id,
    "https://www.gov.br/memp/pt-br/acesso-a-informacao/dados-abertos/repositorio-de-dados-abertos", "CC BY-ND 3.0",
)

private val MAPA_WORKBOOKS = Distribution("memp-mapa-de-empresas-workbooks", MAPA.id, "The workbook of each month that the open data page links", MAPA.url)

internal val COMPANIES = MeasurementUnit("companies", "Companies", "companies")
internal val HOURS = MeasurementUnit("hours", "Hours", "h")

/** [column] is the workbook's own header. [from] is the first month whose value means what [description] says. */
internal class MapaMeasure(val column: String, val slug: String, val title: String, val unit: MeasurementUnit, val from: YearMonth, val description: String) {
    val whole get() = unit == COMPANIES

    fun seriesId(state: String) = "memp-$slug-uf$state"
}

/** The oldest workbook the page linked on 2026-12-30. We found no older one anywhere. */
private val MAPA_FIRST: YearMonth = YearMonth.of(2026, 5)

private const val COUNTED = "Headquarters, branches and individual microentrepreneurs (MEI) in the CNPJ register, without Inova Simples"
private const val FIRST_STATED = "As the month's own workbook states it. Bulletins later give higher figures for the same months, which are not read here"

internal val MAPA_MEASURES = listOf(
    MapaMeasure("Empresas Abertas", "companies-opened", "Companies opened", COMPANIES, MAPA_FIRST, "Companies opened in the month. $COUNTED. $FIRST_STATED"),
    MapaMeasure(
        "Empresas Fechadas", "companies-closed", "Companies closed", COMPANIES, MAPA_FIRST,
        "Companies closed in the month. $COUNTED. A company declared unfit (inapta) is not closed. $FIRST_STATED",
    ),
    MapaMeasure(
        "Empresas Ativas", "active-companies", "Active companies", COMPANIES, MAPA_FIRST,
        "Companies active at the end of the month. $COUNTED. It does not move by openings less closures alone: companies declared unfit " +
            "(inaptas) leave it without being closed, and the ministry says that new rules on this (IN RFB 2.333) reduced it from July 2026",
    ),
    // The workbook names no unit. The bulletin for May to August 2026 gives the same averages by state in hours.
    // From July 2026 branches no longer count, so May and June measure something else and are not read.
    MapaMeasure(
        "Tempo Médio de Abertura", "opening-time", "Average time to open a company", HOURS, YearMonth.of(2026, 7),
        "Average time that public bodies take over the feasibility check and the registration of a company, in the month. Headquarters only, " +
            "without MEI, in places integrated to Redesim. Excludes the applicant's own time and licences",
    ),
)

/** The ministry's statistics of companies opened, closed and active, by state. */
internal fun mapaDeEmpresas(page: String = MAPA.url!!): PortfolioPart {
    val series = MAPA_MEASURES.flatMap { measure ->
        STATES.map { (state, name) ->
            measure to Series(
                measure.seriesId(state), "${measure.column}/$state", "${measure.title}, $name", "memp-${measure.slug}", MAPA.id, Frequency.MONTHLY,
                Transformation.NONE, measure.unit, listOf(Dimension.geography(GeographyScheme.STATE, state, name)),
            )
        }
    }
    // Seen, not promised: the six files were last saved 2 to 21 days after their month. A month's file can be replaced:
    // that of May is a second version, and that of August says its opening times will come later.
    val descriptors = series.map { (measure, it) ->
        SeriesDescriptor(
            it.id, MAPA_WORKBOOKS.id, EveryMonths.MONTHLY, AfterPeriodEnds(Duration.ofDays(1), Duration.ofDays(25), KNOWLEDGE_ZONE),
            HistoricalCoverage(measure.from.atDay(1)), RevisionPolicy(RevisionScope.Everything, Duration.ofDays(30)), Duration.ofHours(12),
        )
    }
    return PortfolioPart(
        sources = listOf(MEMP),
        datasets = listOf(MAPA),
        distributions = listOf(MAPA_WORKBOOKS),
        indicators = MAPA_MEASURES.map { Indicator("memp-${it.slug}", "MEMP_${it.slug.uppercase().replace('-', '_')}", it.title, MEMP.id, it.description) },
        series = series.map { it.second },
        services = listOf(MapaDeEmpresasService(descriptors, URI(page))),
    )
}

/**
 * The workbooks of the Mapa de Empresas, one for each month.
 *
 * - A workbook holds its own month and no other. So the page is asked first, and every workbook it links is a follow-up.
 *   A month whose workbook left the page before it was read cannot be had again.
 * - On one sheet, a table of municipalities and a table of states stand side by side. Only the states are read.
 * - There is no line for Brazil, and none for companies registered abroad, so the states do not add up to the
 *   national figure of the bulletins. Nothing is summed here.
 * - An opening time that is a text, such as "Em revisão", is a missing value. A count must be a number.
 */
internal class MapaDeEmpresasService(series: List<SeriesDescriptor>, private val page: URI) : SourceService {
    override val interpreter = Interpreter("memp-mapa-de-empresas", "1")
    override val datasets = listOf(DatasetDescriptor(MAPA, listOf(DistributionDescriptor(MAPA_WORKBOOKS)), series))
    private val seriesIds = series.map { it.seriesId }

    /** One group whatever is asked: only the page says which months there are. */
    override fun plan(need: SyncNeed) = listOf(RequestGroup(seriesIds, need.from, need.to, listOf(SourceRequest(MAPA_WORKBOOKS.id, page))))

    override fun followUps(artifact: Artifact) = if (isPage(artifact)) workbooks(artifact).map { SourceRequest(MAPA_WORKBOOKS.id, it) } else emptyList()

    override fun interpret(artifacts: List<Artifact>): Interpretation {
        val (pages, files) = artifacts.partition(::isPage)
        if (files.isEmpty()) return Interpretation(emptyList(), emptyList(), listOf(problem("memp-mapa.page", pages.first(), "The page links no workbook of the Mapa de Empresas")))

        val problems = mutableListOf<Finding>()
        val tables = files.mapNotNull { file ->
            try {
                table(file)
            } catch (e: IllegalArgumentException) {
                problems += problem("memp-mapa.layout", file, "Not a workbook we know: ${e.message}")
                null
            }
        }
        val candidates = mutableListOf<ObservationCandidate>()
        val covers = mutableListOf<StatedCoverage>()
        for (month in tables.groupBy { it.month }.toSortedMap().values) {
            // Should a month be linked twice, the file generated last holds. If both are of one day, the engine compares them.
            val last = month.maxOf { it.generated }
            month.filter { it.generated == last }.forEach { read(it, candidates, covers, problems) }
        }
        return Interpretation(candidates, covers.distinct(), problems)
    }

    /** The table of the states in one workbook. [columns] are those of [MAPA_MEASURES]. */
    private class Table(val artifact: Artifact, val month: YearMonth, val generated: LocalDate, val rows: List<Row>, val code: Int, val name: Int, val columns: Map<String, Int>)

    /** @throws IllegalArgumentException if it is not laid out as we know, or its month had not ended. */
    private fun table(artifact: Artifact): Table {
        val book = Xlsx.read(artifact.bytes)
        val sheet = requireNotNull(book.sheet(SHEET)) { "no sheet '$SHEET'" }
        val header = sheet.row(1)?.cells.orEmpty().map { it.column to (it as? Cell.Text)?.value?.trim() }
        // Both tables start with the same columns, and the second is that of the states.
        val starts = header.filter { it.second == REFERENCE }.map { it.first }
        require(starts.size == 2) { "row 1 has ${starts.size} columns '$REFERENCE', not 2" }
        val states = header.filter { it.first >= starts[1] }
        // One file of the six has the state's letters in a column of their own.
        require(states.map { it.second }.filter { it != "UF" } == COLUMNS) { "the states' columns are ${states.map { it.second }}" }
        val columns = states.associate { (column, label) -> label!! to column }

        val rows = sheet.rows.filter { row -> row.index > 1 && row.cells.any { it.column >= starts[1] } }
        fun date(label: String): LocalDate {
            val dates = rows.map { row -> (row[columns.getValue(label)] as? Cell.Number)?.let { book.date(it.value) } }.distinct()
            return requireNotNull(dates.singleOrNull()) { "$label is not one date: $dates" }
        }
        val reference = date(REFERENCE)
        val generated = date(GENERATED)
        val month = YearMonth.from(reference)
        require(reference == month.atEndOfMonth()) { "$reference is not the end of a month" }
        require(generated > reference) { "generated on $generated, before $month had ended" }
        return Table(artifact, month, generated, rows, columns.getValue(CODE), columns.getValue(STATE), columns)
    }

    private fun read(table: Table, candidates: MutableList<ObservationCandidate>, covers: MutableList<StatedCoverage>, problems: MutableList<Finding>) {
        val start = table.month.atDay(1)
        val rows = table.rows.groupBy { (it[table.code] as? Cell.Number)?.value?.toPlainString() }
        (rows.keys - STATES.map { it.first }.toSet()).forEach { code ->
            problems += problem("memp-mapa.state", table.artifact, "Unknown state '$code' in ${table.month}", "$SHEET!${rows.getValue(code).first().index}", period = start)
        }
        for ((state, name) in STATES) {
            val row = rows[state]?.singleOrNull()?.takeIf { (it[table.name] as? Cell.Text)?.value?.trim()?.substringBeforeLast(" - ") == name }
            for (measure in MAPA_MEASURES.filter { table.month >= it.from }) {
                val series = measure.seriesId(state)
                covers += StatedCoverage(series, start, start)
                if (row == null) {
                    problems += problem("memp-mapa.state", table.artifact, "No single row for $state, $name, in ${table.month}", SHEET, series, start)
                    continue
                }
                val column = table.columns.getValue(measure.column)
                val locator = "$SHEET!${Position(row.index, column)}"
                val cell = row[column]
                val value = (cell as? Cell.Number)?.value?.takeIf { !cell.isDate && it.signum() >= 0 && (!measure.whole || it.isWhole()) }
                if (value == null && (measure.whole || cell !is Cell.Text)) {
                    problems += problem("memp-mapa.value", table.artifact, "Not a value of '${measure.column}': $cell", locator, series, start)
                    continue
                }
                candidates += ObservationCandidate(
                    series, ReferencePeriod.month(table.month), value, if (value == null) ValueKind.MISSING else ValueKind.OBSERVED,
                    listOf(Evidence(table.artifact.retrieval.id, EvidenceClaim.OBSERVATION_VALUE, locator)),
                )
            }
        }
    }

    private fun isPage(artifact: Artifact) = artifact.retrieval.requestUrl == page.toString()

    /** The workbooks [artifact] links, told by the text of the link, as their file names follow no rule. */
    private fun workbooks(artifact: Artifact): List<URI> = LINK.findAll(artifact.text())
        .filter { WORKBOOK in it.groupValues[1] && TITLE.containsMatchIn(it.groupValues[2].replace(Regex("<[^>]+>"), "")) }
        .mapNotNull {
            try {
                page.resolve(URI(it.groupValues[1]))
            } catch (_: URISyntaxException) {
                null
            }
        }.distinct().toList()

    private companion object {
        const val SHEET = "Abertas, Fechadas e Ativas"
        const val REFERENCE = "dt_referencia"
        const val GENERATED = "dt_geracao"
        const val CODE = "cod_ibge"
        const val STATE = "Estado"
        val COLUMNS = listOf(REFERENCE, GENERATED, CODE, STATE) + MAPA_MEASURES.map { it.column }

        const val WORKBOOK = ".xlsx"
        val LINK = Regex("""<a\b[^>]*href="([^"]+)"[^>]*>(.*?)</a>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        val TITLE = Regex("""Dados abertos\s*-\s*Mapa de Empresas?\b""", RegexOption.IGNORE_CASE)

        fun BigDecimal.isWhole() = stripTrailingZeros().scale() <= 0
    }
}
