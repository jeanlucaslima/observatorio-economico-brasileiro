package observatorio.connectors

import java.math.BigDecimal
import java.math.MathContext
import java.net.URI
import java.time.Duration
import java.time.LocalDate
import observatorio.knowledge.ArtifactPointer
import observatorio.knowledge.Dataset
import observatorio.knowledge.Dimension
import observatorio.knowledge.Distribution
import observatorio.knowledge.Evidence
import observatorio.knowledge.EvidenceClaim
import observatorio.knowledge.Finding
import observatorio.knowledge.Frequency
import observatorio.knowledge.Indicator
import observatorio.knowledge.Interpreter
import observatorio.knowledge.KNOWLEDGE_ZONE
import observatorio.knowledge.MeasurementUnit
import observatorio.knowledge.QualityDimension
import observatorio.knowledge.ReferencePeriod
import observatorio.knowledge.Series
import observatorio.knowledge.Severity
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

/** The licence is not stated on the publication's page, and the catalogue does not list this dataset. */
internal val CTB = Dataset(
    "stn-ctb", "CTB", "Carga Tributária Bruta do Governo Geral", STN.id,
    "https://www.tesourotransparente.gov.br/publicacoes/carga-tributaria-do-governo-geral",
)
internal val CTB_PUBLICATION = Distribution("stn-ctb-publication", CTB.id, "Workbook of tables attached to the yearly bulletin", CTB.url)

/** A level of government as the workbook names it. The general government is the three levels together, without state-owned companies. */
internal class CtbLevel(val key: String, val label: String, val title: String)

internal val CTB_LEVELS = listOf(
    CtbLevel("general-government", "Governo Geral", "general government"),
    CtbLevel("central-government", "Governo Central", "central government"),
    CtbLevel("state-governments", "Governos Estaduais", "state governments"),
    CtbLevel("municipal-governments", "Governos Municipais", "municipal governments"),
)

/** The workbook stores the share of GDP as a fraction, such as 0.32, and it is kept so. */
internal val FRACTION_OF_GDP = MeasurementUnit("fraction-of-gdp", "Fraction of GDP", "of GDP")

private fun ctbSeries(level: CtbLevel, share: Boolean) = "stn-ctb-${level.key}${if (share) "-gdp" else ""}"

/** The National Treasury's yearly estimate of the gross tax burden. The Receita Federal publishes another, by its own method. */
internal fun treasuryTaxBurden(page: String = CTB.url!!): PortfolioPart {
    val all = CTB_LEVELS.flatMap { level -> listOf(false, true).map { level to it } }
    // The bulletin of a year came out in the following March or April when we looked. Our estimate.
    val descriptors = all.map { (level, share) ->
        SeriesDescriptor(
            ctbSeries(level, share), CTB_PUBLICATION.id, EveryMonths.YEARLY, AfterPeriodEnds(Duration.ofDays(80), Duration.ofDays(150), KNOWLEDGE_ZONE),
            HistoricalCoverage(LocalDate.of(2010, 1, 1)), RevisionPolicy(RevisionScope.Everything, Duration.ofDays(90)), Duration.ofDays(7),
        )
    }
    val amount = Indicator("gross-tax-burden", "GROSS_TAX_BURDEN", "Carga tributária bruta", STN.id, "Taxes and contributions collected by a level of government, by the Treasury's estimate")
    val share = Indicator("gross-tax-burden-to-gdp", "GROSS_TAX_BURDEN_TO_GDP", "Carga tributária bruta/PIB", STN.id, "Taxes and contributions collected by a level of government as a share of GDP, by the Treasury's estimate")
    return PortfolioPart(
        datasets = listOf(CTB),
        distributions = listOf(CTB_PUBLICATION),
        indicators = listOf(amount, share),
        series = all.map { (level, isShare) ->
            Series(
                ctbSeries(level, isShare), level.label, "Gross tax burden of the ${level.title}${if (isShare) ", share of GDP" else ""}", (if (isShare) share else amount).id, CTB.id,
                Frequency.YEARLY, Transformation.NONE, if (isShare) FRACTION_OF_GDP else Units.brlMillion,
                BRAZIL + Dimension("institutional-sector", "observatorio-sector", level.key, level.label),
            )
        },
        services = listOf(CtbService(CTB, CTB_PUBLICATION, descriptors, URI(page))),
    )
}

/**
 * Table 1 of the workbook attached to the Treasury's yearly bulletin of the gross tax burden: one column per year, and
 * the four levels of government twice, first in millions of reais at current prices and then as fractions of GDP.
 *
 * - The workbook's address changes with each bulletin, so the publication's page is asked first.
 * - The two blocks have the same labels. They are told apart by their order, and that reading is then checked with
 *   the table's own GDP line: each fraction must be its amount over GDP.
 * - Each bulletin restates earlier years, so every reading covers everything.
 */
internal class CtbService(dataset: Dataset, private val distribution: Distribution, series: List<SeriesDescriptor>, private val page: URI) : SourceService {
    override val interpreter = Interpreter("stn-ctb", "1")
    override val datasets = listOf(DatasetDescriptor(dataset, listOf(DistributionDescriptor(distribution)), series))
    private val ids = series.map { it.seriesId }

    override fun plan(need: SyncNeed) = listOf(RequestGroup(ids, need.from, need.to, listOf(SourceRequest(distribution.id, page))))

    override fun followUps(artifact: Artifact): List<SourceRequest> {
        if (isWorkbook(artifact)) return emptyList()
        return links(artifact.text()).singleOrNull()?.let { listOf(SourceRequest(distribution.id, URI(it))) }.orEmpty()
    }

    override fun interpret(artifacts: List<Artifact>): Interpretation {
        val artifact = artifacts.singleOrNull(::isWorkbook) ?: return artifacts.first().let {
            Interpretation(emptyList(), emptyList(), listOf(problem("stn-ctb.workbook", it, "Expected one workbook '$FILE' linked from the page")))
        }
        fun unusable(message: String) = Interpretation(emptyList(), emptyList(), listOf(problem("stn-ctb.layout", artifact, message)))
        val table = try {
            Xlsx.read(artifact.bytes).sheet(SHEET)
        } catch (e: UnreadableWorkbook) {
            return unusable("Not a readable workbook: ${e.message}")
        } ?: return unusable("No sheet '$SHEET'")
        fun label(row: Int) = (table[row, 1] as? Cell.Text)?.value?.replace(Regex("""\s+"""), " ")?.trim()
        if (TITLE.any { it !in label(1).orEmpty() } || label(2) != UNIT) return unusable("Not the yearly table by level of government: '${label(1)}', '${label(2)}'")

        val years = sortedMapOf<Int, Int>()
        for (cell in table.row(HEADER)?.cells.orEmpty().filter { it.column > 1 }) {
            val year = (cell as? Cell.Number)?.value?.let { runCatching { it.intValueExact() }.getOrNull() }?.takeIf { it in 1900..2200 }
            years[cell.column] = year ?: return unusable("$SHEET!${cell.ref} is not a year")
        }
        if (years.isEmpty() || !years.values.zipWithNext().all { (a, b) -> a + 1 == b }) return unusable("Row $HEADER is not an unbroken run of years")
        // Rows 5 to 8 are amounts, 9 to 12 fractions, 13 GDP: nothing else is accepted.
        val expected = CTB_LEVELS.map { it.label } + CTB_LEVELS.map { it.label } + GDP
        val found = (HEADER + 1..HEADER + expected.size).map(::label)
        if (found != expected) return unusable("Rows after the header are not the levels twice and then GDP: $found")

        val problems = mutableListOf<Finding>()
        val candidates = mutableListOf<ObservationCandidate>()
        val covers = mutableListOf<StatedCoverage>()
        val read = mutableMapOf<Pair<Int, Int>, BigDecimal>()
        CTB_LEVELS.flatMap { level -> listOf(false, true).map { level to it } }.forEach { (level, share) ->
            val row = HEADER + 1 + CTB_LEVELS.indexOf(level) + if (share) CTB_LEVELS.size else 0
            val series = ctbSeries(level, share)
            val seen = sortedSetOf<Int>()
            for (cell in table.row(row)?.cells.orEmpty().filter { it.column > 1 }) {
                val year = years[cell.column]
                when {
                    year == null -> problems += problem("stn-ctb.column", artifact, "A value outside the years of row $HEADER", "$SHEET!${cell.ref}", series)
                    cell !is Cell.Number -> problems += problem("stn-ctb.value", artifact, "Not a number: $cell", "$SHEET!${cell.ref}", series, LocalDate.of(year, 1, 1))
                    else -> {
                        seen += year
                        read[row to year] = cell.value
                        candidates += ObservationCandidate(
                            series, ReferencePeriod(LocalDate.of(year, 1, 1), LocalDate.of(year, 12, 31)), cell.value, ValueKind.OBSERVED,
                            listOf(Evidence(artifact.retrieval.id, EvidenceClaim.OBSERVATION_VALUE, "$SHEET!${cell.ref}")),
                        )
                    }
                }
            }
            if (seen.isNotEmpty()) covers += StatedCoverage(series, LocalDate.of(seen.first(), 1, 1), LocalDate.of(seen.last(), 1, 1))
        }
        // If a fraction is not its amount over GDP, the blocks are not what we took them for: nothing is recorded.
        val gdp = table.row(HEADER + expected.size)?.cells.orEmpty().mapNotNull { cell -> years[cell.column]?.let { year -> (cell as? Cell.Number)?.let { year to it.value } } }.toMap()
        for ((place, fraction) in read.filterKeys { it.first > HEADER + CTB_LEVELS.size }) {
            val (row, year) = place
            val amount = read[row - CTB_LEVELS.size to year]
            val product = gdp[year]?.let { fraction.multiply(it, MathContext.DECIMAL64) }
            if (amount == null || product == null || (product - amount).abs() > amount.abs().multiply(TOLERANCE)) return unusable("$year, row $row: the fraction is not the amount of row ${row - CTB_LEVELS.size} over GDP")
        }
        for (year in years.values) {
            for (block in listOf(HEADER + 1, HEADER + 1 + CTB_LEVELS.size)) {
                val parts = (1..3).map { read[block + it to year] }
                val total = read[block to year]
                if (total != null && null !in parts && (parts.sumOf { it!! } - total).abs() > total.abs().multiply(TOLERANCE)) {
                    problems += Finding(
                        "stn-ctb.identity", QualityDimension.CONSISTENCY, Severity.WARNING, artifact.retrieval.datasetId, "The three levels do not add up to the general government in row $block",
                        null, LocalDate.of(year, 1, 1), listOf(ArtifactPointer(artifact.retrieval.id, SHEET)),
                    )
                }
            }
        }
        return Interpretation(candidates, covers, problems)
    }

    private fun isWorkbook(artifact: Artifact) = artifact.bytes.size > 4 && artifact.bytes[0] == 'P'.code.toByte() && artifact.bytes[1] == 'K'.code.toByte()

    private companion object {
        const val SHEET = "Tabela 1"
        const val HEADER = 4
        const val UNIT = "R\$ Milhões - Valores Correntes e % do PIB"
        const val GDP = "PIB"
        const val FILE = "Base CTB GG.xlsx"
        val TITLE = listOf("Carga Tributária Bruta total do Governo Geral por esfera de governo", "Anual")
        val TOLERANCE = BigDecimal("0.000001")
        val ATTACHMENT = Regex("""<a\b[^>]*href="(https://thot-arquivos\.tesouro\.gov\.br/publicacao-anexo/\d+)"[^>]*title="([^"]*)"""", RegexOption.IGNORE_CASE)

        /** The page links the workbook more than once, each time with its file name as the title. */
        fun links(html: String) = ATTACHMENT.findAll(html).filter { it.groupValues[2].trim() == FILE }.map { it.groupValues[1] }.distinct().toList()
    }
}
