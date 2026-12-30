package observatorio.connectors

import java.math.BigDecimal
import java.net.URI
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
import observatorio.knowledge.Indicator
import observatorio.knowledge.Interpreter
import observatorio.knowledge.KNOWLEDGE_ZONE
import observatorio.knowledge.MeasurementUnit
import observatorio.knowledge.ReferencePeriod
import observatorio.knowledge.Series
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

internal val DPF = Dataset(
    "stn-dpf-stock", "DPF_ESTOQUE", "Estoque da Dívida Pública Federal", STN.id,
    "https://www.tesourotransparente.gov.br/ckan/dataset/estoque-da-divida-publica-federal", "ODbL",
)

/** The catalogue's files, overwritten each month. The workbook is read; the file of single securities is only kept. */
internal val DPF_CKAN = Distribution("stn-dpf-stock-ckan", DPF.id, "Files of the Tesouro Transparente catalogue, overwritten each month", DPF.url)

/** The federal public debt is the National Treasury's own debt: narrower than the general government's, and gross. */
internal val FEDERAL_GOVERNMENT_DEBT = Dimension("institutional-sector", "observatorio-sector", "federal-public-debt", "Dívida Pública Federal")

/**
 * One line of annex 2.1. The same label appears in several blocks (`LTN`, `Demais`), so a line is its [block], which is the
 * heading in capitals above it, and its [label].
 */
internal class DpfLine(val key: String, val block: String, val label: String, val title: String, val from: String = "2000-12-01") {
    val seriesId = "stn-dpf-2.1-$key"
}

private const val PUBLIC = "DPF EM PODER DO PÚBLICO"
private const val DOMESTIC = "DPMFi"
private const val EXTERNAL = "DPFe"
private const val CENTRAL_BANK = "DPMFi EM PODER DO BANCO CENTRAL"

internal val DPF_LINES = listOf(
    DpfLine("dpf", PUBLIC, PUBLIC, "Federal public debt held by the public"),
    DpfLine("dpmfi", DOMESTIC, DOMESTIC, "Domestic federal securities debt (DPMFi) held by the public"),
    // The split by security starts later than the totals. Each security type stands for one kind of return.
    DpfLine("dpmfi-lft", DOMESTIC, "LFT", "DPMFi held by the public: LFT (floating, Selic)", "2006-01-01"),
    DpfLine("dpmfi-ltn", DOMESTIC, "LTN", "DPMFi held by the public: LTN (fixed rate)", "2006-01-01"),
    DpfLine("dpmfi-ntn-b", DOMESTIC, "NTN-B", "DPMFi held by the public: NTN-B (IPCA-linked)", "2006-01-01"),
    DpfLine("dpmfi-ntn-b1", DOMESTIC, "NTN-B1", "DPMFi held by the public: NTN-B1 (IPCA-linked, retail)", "2023-01-01"),
    DpfLine("dpmfi-ntn-c", DOMESTIC, "NTN-C", "DPMFi held by the public: NTN-C (IGP-M-linked)", "2006-01-01"),
    DpfLine("dpmfi-ntn-f", DOMESTIC, "NTN-F", "DPMFi held by the public: NTN-F (fixed rate, with coupons)", "2006-01-01"),
    DpfLine("dpfe", EXTERNAL, EXTERNAL, "External federal debt (DPFe), converted to reais at the month's last exchange rate"),
    DpfLine("dpfe-securities", EXTERNAL, "Dívida Mobiliária", "External federal debt: securities"),
    DpfLine("dpfe-contractual", EXTERNAL, "Dívida Contratual", "External federal debt: contractual"),
    DpfLine("dpmfi-central-bank", CENTRAL_BANK, CENTRAL_BANK, "Domestic federal securities held by the Banco Central (not part of the debt held by the public)"),
)

internal val BRL_BILLION = MeasurementUnit("brl-billion", "Billions of reais", "R$ bi")

/** The National Treasury's debt statistics. */
internal fun treasuryDebt(
    workbook: String = "https://www.tesourotransparente.gov.br/ckan/dataset/0998f610-bc25-4ce3-b32c-a873447500c2/resource/0402cb77-5e4c-4414-966f-0e87d802a29a/download/estoque-da-divida-publica-federal.xlsx",
): PortfolioPart {
    // The debt report comes out near the end of the following month, and the catalogue some days after it. Our estimates.
    val descriptors = DPF_LINES.map {
        SeriesDescriptor(
            it.seriesId, DPF_CKAN.id, EveryMonths.MONTHLY, AfterPeriodEnds(Duration.ofDays(25), Duration.ofDays(60), KNOWLEDGE_ZONE),
            HistoricalCoverage(LocalDate.parse(it.from)), RevisionPolicy(RevisionScope.Everything, Duration.ofDays(30)), Duration.ofHours(12),
        )
    }
    return PortfolioPart(
        datasets = listOf(DPF),
        distributions = listOf(DPF_CKAN),
        indicators = DPF_LINES.map { Indicator("federal-debt-${it.key}", "FEDERAL_DEBT_${it.key.uppercase().replace('-', '_')}", "Estoque: ${it.label}", STN.id, "${it.title}. End-of-month stock (annex 2.1 of the monthly debt report)") },
        series = DPF_LINES.map {
            Series(it.seriesId, it.key, it.title, "federal-debt-${it.key}", DPF.id, Frequency.MONTHLY, Transformation.NONE, BRL_BILLION, BRAZIL + FEDERAL_GOVERNMENT_DEBT)
        },
        services = listOf(DpfService(DPF, DPF_CKAN, descriptors, DPF_LINES, URI(workbook))),
    )
}

/**
 * Annex 2.1 of the monthly debt report as the catalogue serves it: the stock of the federal public debt at the end of
 * each month, in billions of reais, one column per month.
 *
 * - One address, overwritten each month, with the whole history.
 * - Months are text, such as `Out/26`. The run must be unbroken from December 2000, which also settles the century.
 * - An empty cell is no value: several securities have none in the early years.
 */
internal class DpfService(
    dataset: Dataset,
    private val distribution: Distribution,
    series: List<SeriesDescriptor>,
    private val lines: List<DpfLine>,
    private val workbook: URI,
) : SourceService {
    override val interpreter = Interpreter("stn-dpf", "1")
    override val datasets = listOf(DatasetDescriptor(dataset, listOf(DistributionDescriptor(distribution)), series))

    init {
        require(lines.map { it.seriesId }.toSet() == series.map { it.seriesId }.toSet()) { "Each series needs its line" }
    }

    override fun plan(need: SyncNeed) = listOf(RequestGroup(lines.map { it.seriesId }, need.from, need.to, listOf(SourceRequest(distribution.id, workbook))))

    override fun interpret(artifacts: List<Artifact>): Interpretation {
        val artifact = artifacts.single()
        fun unusable(message: String) = Interpretation(emptyList(), emptyList(), listOf(problem("stn-dpf.layout", artifact, message)))
        val table = try {
            Xlsx.read(artifact.bytes).sheet(SHEET)
        } catch (e: UnreadableWorkbook) {
            return unusable("Not a readable workbook: ${e.message}")
        } ?: return unusable("No sheet '$SHEET'")

        fun texts(row: Int) = table.row(row)?.cells.orEmpty().filterIsInstance<Cell.Text>().map { it.value.clean() }
        if (TITLE !in texts(2) || UNIT !in texts(3)) return unusable("Not annex 2.1 in billions of reais: ${texts(2)}, ${texts(3)}")

        val months = sortedMapOf<Int, YearMonth>()
        for (cell in table.row(HEADER)?.cells.orEmpty().filter { it.column > 1 }) {
            months[cell.column] = (cell as? Cell.Text)?.value?.let(::month) ?: return unusable("$SHEET!${cell.ref} is not a month")
        }
        val unbroken = months.values.firstOrNull() == FIRST && months.values.zipWithNext().all { (a, b) -> a.plusMonths(1) == b } &&
            months.keys.zipWithNext().all { (a, b) -> a + 1 == b }
        if (!unbroken) return unusable("Row $HEADER is not an unbroken run of months from $FIRST")

        var block = ""
        val rows = table.rows.filter { it.index > HEADER }.mapNotNull { row ->
            val label = (row[1] as? Cell.Text)?.value?.clean() ?: return@mapNotNull null
            if (label in BLOCKS) block = label
            (block to label) to row
        }
        val problems = mutableListOf<Finding>()
        val candidates = mutableListOf<ObservationCandidate>()
        val covers = mutableListOf<StatedCoverage>()
        for (line in lines) {
            val row = rows.singleOrNull { it.first == line.block to line.label }?.second
            if (row == null) {
                problems += problem("stn-dpf.line", artifact, "No line '${line.label}' under '${line.block}', or more than one", "$SHEET!A", line.seriesId)
                continue
            }
            val read = sortedSetOf<YearMonth>()
            for (cell in row.cells.filter { it.column > 1 }) {
                val month = months[cell.column]
                when {
                    month == null -> problems += problem("stn-dpf.column", artifact, "A value outside the months of row $HEADER", "$SHEET!${cell.ref}", line.seriesId)
                    cell !is Cell.Number -> problems += problem("stn-dpf.value", artifact, "Not a number: $cell", "$SHEET!${cell.ref}", line.seriesId, month.atDay(1))
                    else -> {
                        read += month
                        candidates += ObservationCandidate(
                            line.seriesId, ReferencePeriod.month(month), cell.value, ValueKind.OBSERVED,
                            listOf(Evidence(artifact.retrieval.id, EvidenceClaim.OBSERVATION_VALUE, "$SHEET!${cell.ref}")),
                        )
                    }
                }
            }
            if (read.isNotEmpty()) covers += StatedCoverage(line.seriesId, read.first().atDay(1), read.last().atDay(1))
        }
        return Interpretation(candidates, covers, problems)
    }

    private companion object {
        const val SHEET = "2.1"
        const val HEADER = 5
        const val TITLE = "ANEXO 2.1 - ESTOQUE DA DPF"
        const val UNIT = "(R\$ Bilhões)"
        val FIRST: YearMonth = YearMonth.of(2000, 12)
        val BLOCKS = setOf(PUBLIC, DOMESTIC, EXTERNAL, CENTRAL_BANK)
        val MONTHS = listOf("Jan", "Fev", "Mar", "Abr", "Mai", "Jun", "Jul", "Ago", "Set", "Out", "Nov", "Dez")

        /** `Out/26` is October 2026. The table starts in 2000, and the unbroken run checks the rest. */
        fun month(text: String): YearMonth? {
            val (name, year) = Regex("""([A-Z][a-z]{2})/(\d{2})""").matchEntire(text.trim())?.destructured ?: return null
            return MONTHS.indexOf(name).takeIf { it >= 0 }?.let { YearMonth.of(2000 + year.toInt(), it + 1) }
        }

        /** A label without its footnote mark, such as `¹`, and with single spaces. */
        fun String.clean() = replace(Regex("""[¹²³]"""), "").replace(Regex("""\s+"""), " ").trim()
    }
}
