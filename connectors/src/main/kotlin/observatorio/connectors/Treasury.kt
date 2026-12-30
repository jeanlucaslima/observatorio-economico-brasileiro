package observatorio.connectors

import java.math.BigDecimal
import java.net.URI
import java.time.Duration
import java.time.LocalDate
import java.time.YearMonth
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

internal val RTN = Dataset(
    "stn-rtn", "RTN", "Resultado do Tesouro Nacional: série histórica", STN.id,
    "https://www.tesourotransparente.gov.br/publicacoes/boletim-resultado-do-tesouro-nacional-rtn", "ODbL",
)

/** The workbook attached to each month's bulletin. Every edition restates recent months, and each has an address of its own. */
internal val RTN_PUBLICATION = Distribution("stn-rtn-publication", RTN.id, "Historical series workbook attached to the monthly bulletin", RTN.url)

/** The copy in the Tesouro Transparente catalogue: one address, overwritten, and seen to lag the bulletin by days. Kept as files only. */
internal val RTN_CKAN = Distribution(
    "stn-rtn-ckan", RTN.id, "Historical series workbook in the Tesouro Transparente catalogue",
    "https://www.tesourotransparente.gov.br/ckan/dataset/resultado-do-tesouro-nacional",
)

/** These statistics describe the central government: National Treasury, social security (RGPS) and the Banco Central. */
internal val CENTRAL_GOVERNMENT = Dimension("institutional-sector", "observatorio-sector", "central-government", "Governo Central")

/**
 * One line of table 1.1. [code] is the Treasury's own numbering, and [label] the line as the workbook writes it, without
 * its footnote mark and extra spaces. Both must match: the numbering has changed before, and a number alone could then
 * silently come to mean something else.
 */
internal class RtnLine(val code: String, val label: String, val title: String) {
    val seriesId = "stn-rtn-1.1-$code"
}

/** Lines 1 to 7 of table 1.1. Lines 8 to 10 are the Banco Central's below-the-line figures, which we take from the Banco Central. */
internal val RTN_LINES = listOf(
    RtnLine("1", "1. RECEITA TOTAL", "Total revenue"),
    RtnLine("1.1", "1.1 - Receita Administrada pela RFB", "Revenue administered by the federal revenue service (RFB)"),
    RtnLine("1.1.01", "1.1.01 Imposto sobre a Importação", "Import tax"),
    RtnLine("1.1.02", "1.1.02 IPI", "IPI (tax on industrialised products)"),
    RtnLine("1.1.03", "1.1.03 Imposto sobre a Renda", "Income tax"),
    RtnLine("1.1.04", "1.1.04 IOF", "IOF (tax on financial operations)"),
    RtnLine("1.1.05", "1.1.05 Cofins", "Cofins"),
    RtnLine("1.1.06", "1.1.06 PIS/Pasep", "PIS/Pasep"),
    RtnLine("1.1.07", "1.1.07 CSLL", "CSLL (social contribution on net profit)"),
    RtnLine("1.1.08", "1.1.08 CPMF", "CPMF"),
    RtnLine("1.1.09", "1.1.09 CIDE - Combustíveis", "CIDE on fuels"),
    RtnLine("1.1.10", "1.1.10 Outras Receitas Administradas pela RFB", "Other revenue administered by the RFB"),
    RtnLine("1.2", "1.2 - Incentivos Fiscais", "Tax incentives"),
    RtnLine("1.3", "1.3 - Arrecadação Líquida para o RGPS", "Net social security (RGPS) collection"),
    RtnLine("1.4", "1.4 - Receitas Não Administradas pela RFB", "Revenue not administered by the RFB"),
    RtnLine("1.4.1", "1.4.1 Concessões e Permissões", "Concessions and permissions"),
    RtnLine("1.4.2", "1.4.2 Dividendos e Participações", "Dividends and equity income"),
    RtnLine("1.4.3", "1.4.3 Contr. Plano de Seguridade Social do Servidor", "Civil servants' social security contributions"),
    RtnLine("1.4.4", "1.4.4 Receitas de Exploração de Recursos Naturais", "Revenue from natural resource exploitation"),
    RtnLine("1.4.5", "1.4.5 Receitas Próprias (fontes 50, 81 e 82)", "Own revenue of agencies (sources 50, 81 and 82)"),
    RtnLine("1.4.6", "1.4.6 Contribuição do Salário Educação", "Education salary contribution"),
    RtnLine("1.4.7", "1.4.7 Complemento para o FGTS (LC nº 110/01)", "FGTS complement (LC 110/01), revenue"),
    RtnLine("1.4.8", "1.4.8 Demais Receitas Não Administradas pela RFB", "Other revenue not administered by the RFB"),
    RtnLine("2", "2. TRANSF. POR REPARTIÇÃO DE RECEITA", "Transfers by revenue sharing"),
    RtnLine("2.1", "2.1 FPM / FPE / IPI-EE", "FPM / FPE / IPI-EE transfers"),
    RtnLine("2.2", "2.2 Fundos Constitucionais", "Constitutional funds"),
    RtnLine("2.2.1", "2.2.1 Repasse Total", "Constitutional funds: total transfer"),
    RtnLine("2.2.2", "2.2.2 Superávit dos Fundos", "Constitutional funds: surplus"),
    RtnLine("2.3", "2.3 Transferência de Contribuição do Salário Educação", "Transfer of the education salary contribution"),
    RtnLine("2.4", "2.4 Transferências de Exploração de Recursos Naturais", "Transfers of natural resource revenue"),
    RtnLine("2.5", "2.5 Transferência da CIDE - Combustíveis", "Transfer of CIDE on fuels"),
    RtnLine("2.6", "2.6 Demais Transferências por Repartição de Receita", "Other transfers by revenue sharing"),
    RtnLine("3", "3. RECEITA LÍQUIDA (1-2)", "Net revenue"),
    RtnLine("4", "4. DESPESA TOTAL", "Total expenditure"),
    RtnLine("4.1", "4.1 Benefícios Previdenciários", "Social security benefits (RGPS)"),
    RtnLine("4.2", "4.2 Pessoal e Encargos Sociais", "Personnel and social charges"),
    RtnLine("4.3", "4.3 Outras Despesas Obrigatórias", "Other mandatory expenditure"),
    RtnLine("4.3.01", "4.3.01 Abono e Seguro Desemprego", "Salary bonus and unemployment insurance"),
    RtnLine("4.3.02", "4.3.02 Anistiados", "Amnesty compensation"),
    RtnLine("4.3.03", "4.3.03 Apoio Fin. EE/MM", "Financial support to states and municipalities"),
    RtnLine("4.3.04", "4.3.04 Benefícios de Legislação Especial e Indenizações", "Special legislation benefits and indemnities"),
    RtnLine("4.3.05", "4.3.05 Benefícios de Prestação Continuada da LOAS/RMV", "Continuous cash benefits (BPC/LOAS and RMV)"),
    RtnLine("4.3.06", "4.3.06 Complemento para o FGTS (LC nº 110/01)", "FGTS complement (LC 110/01), expenditure"),
    RtnLine("4.3.07", "4.3.07 Créditos Extraordinários", "Extraordinary credits"),
    RtnLine("4.3.08", "4.3.08 Compensação ao RGPS pelas Desonerações da Folha", "Compensation to the RGPS for payroll tax relief"),
    RtnLine("4.3.09", "4.3.09 Fabricação de Cédulas e Moedas", "Manufacture of banknotes and coins"),
    RtnLine("4.3.10", "4.3.10 FUNDEB (Complem. União)", "FUNDEB (federal complement)"),
    RtnLine("4.3.11", "4.3.11 Fundo Constitucional DF (Custeio e Capital)", "Federal District constitutional fund"),
    RtnLine("4.3.12", "4.3.12 Legislativo/Judiciário/MPU/DPU (Custeio e Capital)", "Legislative, judiciary, public prosecution and defenders (current and capital)"),
    RtnLine("4.3.13", "4.3.13 Lei Kandir (LC nº 87/96 e 102/00) e LC nº 176 de 2020", "Kandir law compensation"),
    RtnLine("4.3.14", "4.3.14 Sentenças Judiciais e Precatórios (Custeio e Capital)", "Court-ordered payments (precatórios), current and capital"),
    RtnLine("4.3.15", "4.3.15 Subsídios, Subvenções e Proagro", "Subsidies, grants and Proagro"),
    RtnLine("4.3.16", "4.3.16 Transferências ANA", "Transfers to ANA"),
    RtnLine("4.3.17", "4.3.17 Transferências Multas ANEEL", "Transfers of ANEEL fines"),
    RtnLine("4.3.18", "4.3.18 Impacto Primário do FIES", "Primary impact of FIES"),
    RtnLine("4.3.19", "4.3.19 Financiamento de Campanha Eleitoral", "Electoral campaign financing"),
    RtnLine("4.3.20", "4.3.20 Demais Despesas Obrigatórias", "Other mandatory expenditure, residual"),
    RtnLine("4.4", "4.4 Despesas do Poder Executivo Sujeitas à Programação Financeira", "Executive branch expenditure subject to financial programming"),
    RtnLine("4.4.1", "4.4.1 Obrigatórias com Controle de Fluxo", "Mandatory expenditure with flow control"),
    RtnLine("4.4.2", "4.4.2 Despesas Discricionárias", "Discretionary expenditure"),
    RtnLine("5", "5. RESULTADO PRIMÁRIO GOVERNO CENTRAL - ACIMA DA LINHA (3 - 4)", "Primary result of the central government, above the line"),
    RtnLine("6", "6. AJUSTES METODOLÓGICOS", "Methodological adjustments"),
    RtnLine("6.1", "6.1 Ajuste Metodológico Itaipu", "Methodological adjustment: Itaipu"),
    RtnLine("6.2", "6.2 Ajuste Metodológico Caixa - Competência", "Methodological adjustment: cash to accrual"),
    RtnLine("6.3", "6.3 Ajuste Metodológico Recursos Não Sacados do PIS/PASEP (EC nº 126/2022)", "Methodological adjustment: unclaimed PIS/Pasep funds"),
    RtnLine("6.4", "6.4 Ajuste Metodológico Compensações LC nº 194/2022", "Methodological adjustment: LC 194/2022 compensations"),
    RtnLine("7", "7. DISCREPÂNCIA ESTATÍSTICA", "Statistical discrepancy"),
)

/** The National Treasury's statistics of the central government. */
internal fun treasury(page: String = RTN.url!!): PortfolioPart {
    // The bulletin comes out near the end of the following month, and each edition restates about six months. Both are
    // what we saw, not a published rule.
    val descriptors = RTN_LINES.map {
        SeriesDescriptor(
            it.seriesId, RTN_PUBLICATION.id, EveryMonths.MONTHLY, AfterPeriodEnds(Duration.ofDays(25), Duration.ofDays(45), KNOWLEDGE_ZONE),
            HistoricalCoverage(LocalDate.of(1997, 1, 1)), RevisionPolicy(RevisionScope.Everything, Duration.ofDays(30)), Duration.ofHours(12),
        )
    }
    return PortfolioPart(
        sources = listOf(STN),
        datasets = listOf(RTN),
        distributions = listOf(RTN_PUBLICATION, RTN_CKAN),
        indicators = RTN_LINES.map {
            Indicator("central-government-rtn-${it.code}", "RTN_${it.code.replace('.', '_')}", it.label, STN.id, "${it.title}. Central government, cash basis, above the line (RTN table 1.1)")
        },
        series = RTN_LINES.map {
            Series(
                it.seriesId, it.code, "Central government: ${it.title.replaceFirstChar(Char::lowercase)}", "central-government-rtn-${it.code}", RTN.id, Frequency.MONTHLY,
                Transformation.NONE, Units.brlMillion, BRAZIL + CENTRAL_GOVERNMENT,
            )
        },
        services = listOf(RtnService(RTN, RTN_PUBLICATION, descriptors, RTN_LINES, URI(page))),
    )
}

/**
 * Table 1.1 of the Treasury's historical series workbook: the central government's primary result, monthly, in
 * millions of reais at current prices.
 *
 * - The bulletin's page links the current workbook, whose address changes with every edition. So the page is asked
 *   first and the workbook is a follow-up. The catalogue's fixed address lags by days and is not used.
 * - Each edition holds the whole history and restates recent months, so every reading covers everything.
 * - Values are kept exactly as stored, which is with the full precision of the Treasury's own arithmetic.
 * - An empty cell is no value. It is never read as zero.
 */
internal class RtnService(
    dataset: Dataset,
    private val distribution: Distribution,
    series: List<SeriesDescriptor>,
    private val lines: List<RtnLine>,
    private val page: URI,
) : SourceService {
    override val interpreter = Interpreter("stn-rtn", "1")
    override val datasets = listOf(DatasetDescriptor(dataset, listOf(DistributionDescriptor(distribution)), series))

    init {
        require(lines.map { it.seriesId }.toSet() == series.map { it.seriesId }.toSet()) { "Each series needs its line" }
    }

    /** One group whatever is asked: the workbook cannot be had in parts. */
    override fun plan(need: SyncNeed) = listOf(RequestGroup(lines.map { it.seriesId }, need.from, need.to, listOf(SourceRequest(distribution.id, page))))

    override fun followUps(artifact: Artifact): List<SourceRequest> {
        if (isWorkbook(artifact)) return emptyList()
        return workbookLinks(artifact.text()).singleOrNull()?.let { listOf(SourceRequest(distribution.id, URI(it))) }.orEmpty()
    }

    override fun interpret(artifacts: List<Artifact>): Interpretation {
        val artifact = artifacts.singleOrNull(::isWorkbook) ?: return artifacts.first().let { page ->
            val links = if (isWorkbook(page)) "several workbooks" else "${workbookLinks(page.text()).size} links to a historical series workbook"
            Interpretation(emptyList(), emptyList(), listOf(problem("stn-rtn.workbook", page, "Expected one workbook, found $links")))
        }
        val sheet = try {
            Xlsx.read(artifact.bytes).let { book -> book.sheet(SHEET)?.let { book to it } }
        } catch (e: UnreadableWorkbook) {
            return unusable(artifact, "Not a readable workbook: ${e.message}")
        } ?: return unusable(artifact, "No sheet '$SHEET'")
        val (book, table) = sheet

        // The title and the unit are what make a number in this sheet mean what the catalog says it means.
        val title = (table[2, 1] as? Cell.Text)?.value.orEmpty().clean()
        val unit = (table[3, 1] as? Cell.Text)?.value.orEmpty().clean()
        if (TITLE.any { it !in title } || unit != UNIT) return unusable(artifact, "Not the monthly table at current prices: '$title', '$unit'")

        val months = sortedMapOf<Int, YearMonth>()
        for (cell in table.row(HEADER)?.cells.orEmpty().filter { it.column > 1 }) {
            val date = (cell as? Cell.Number)?.let { book.date(it.value) }
            if (date == null || date.dayOfMonth != 1) return unusable(artifact, "$SHEET!${cell.ref} is not the first day of a month")
            months[cell.column] = YearMonth.from(date)
        }
        val contiguous = months.values.zipWithNext().all { (a, b) -> a.plusMonths(1) == b } && months.keys.zipWithNext().all { (a, b) -> a + 1 == b }
        if (months.isEmpty() || !contiguous) return unusable(artifact, "Row $HEADER is not an unbroken run of months")

        val rows = table.rows.filter { it.index > HEADER }.mapNotNull { row -> (row[1] as? Cell.Text)?.value?.clean()?.let { it to row } }
            .takeWhile { (label, _) -> NUMBERED.containsMatchIn(label) }
        val problems = mutableListOf<Finding>()
        val candidates = mutableListOf<ObservationCandidate>()
        val covers = mutableListOf<StatedCoverage>()
        val read = mutableMapOf<String, Map<YearMonth, BigDecimal>>()
        for (line in lines) {
            val row = rows.singleOrNull { it.first == line.label }?.second
            if (row == null) {
                problems += problem("stn-rtn.line", artifact, "No line '${line.label}', or more than one", "$SHEET!A", line.seriesId)
                continue
            }
            val values = sortedMapOf<YearMonth, BigDecimal>()
            for (cell in row.cells.filter { it.column > 1 }) {
                val month = months[cell.column]
                when {
                    month == null -> problems += problem("stn-rtn.column", artifact, "A value outside the months of row $HEADER", "$SHEET!${cell.ref}", line.seriesId)
                    cell !is Cell.Number -> problems += problem("stn-rtn.value", artifact, "Not a number: $cell", "$SHEET!${cell.ref}", line.seriesId, month.atDay(1))
                    else -> {
                        values[month] = cell.value
                        candidates += ObservationCandidate(
                            line.seriesId, ReferencePeriod.month(month), cell.value, ValueKind.OBSERVED,
                            listOf(Evidence(artifact.retrieval.id, EvidenceClaim.OBSERVATION_VALUE, "$SHEET!${cell.ref}")),
                        )
                    }
                }
            }
            read[line.code] = values
            if (values.isNotEmpty()) covers += StatedCoverage(line.seriesId, values.firstKey().atDay(1), values.lastKey().atDay(1))
        }

        fun note(rule: String, dimension: QualityDimension, message: String, month: YearMonth? = null) {
            problems += Finding("stn-rtn.$rule", dimension, Severity.WARNING, artifact.retrieval.datasetId, message, null, month?.atDay(1), listOf(ArtifactPointer(artifact.retrieval.id, SHEET)))
        }
        // A line we do not know is news about the table, and never a reason to guess.
        val known = lines.mapTo(mutableSetOf()) { it.label }
        rows.map { it.first }.filter { it !in known && BELOW_THE_LINE.none(it::startsWith) }.forEach { note("unknown-line", QualityDimension.COMPLETENESS, "A line this parser does not read: '$it'") }
        // The table's own arithmetic: revenue less transfers less expenditure is the primary result.
        val (revenue, transfers, expenditure, result) = listOf("1", "2", "4", "5").map { read[it].orEmpty() }
        result.forEach { (month, stated) ->
            val computed = listOf(revenue[month], transfers[month], expenditure[month]).takeIf { null !in it }?.let { (r, t, e) -> r!! - t!! - e!! }
            if (computed != null && (computed - stated).abs() > TOLERANCE) note("identity", QualityDimension.CONSISTENCY, "Lines 1 - 2 - 4 give $computed, but line 5 says $stated", month)
        }
        return Interpretation(candidates, covers, problems)
    }

    private fun unusable(artifact: Artifact, message: String) =
        Interpretation(emptyList(), emptyList(), listOf(problem("stn-rtn.layout", artifact, message)))

    private fun isWorkbook(artifact: Artifact) = artifact.bytes.size > 4 && artifact.bytes[0] == 'P'.code.toByte() && artifact.bytes[1] == 'K'.code.toByte()

    private companion object {
        const val SHEET = "1.1"
        const val HEADER = 5
        const val UNIT = "R\$ Milhões - Valores Correntes"
        val TITLE = listOf("Resultado Primário do Governo Central", "Mensal")
        val NUMBERED = Regex("""^\d+(\.\d+)*\.?\s""")
        val BELOW_THE_LINE = listOf("8. ", "9. ", "10. ")
        val TOLERANCE = BigDecimal("0.01")

        /** Attachments whose link text names a historical series workbook. The numbers in their addresses say nothing. */
        val ATTACHMENT = Regex("""<a\b[^>]*href="(https://thot-arquivos\.tesouro\.gov\.br/publicacao-anexo/\d+)"[^>]*>(.*?)</a>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        val SERIES_WORKBOOK = Regex("""s[eé]rie[\s_-]*hist[oó]rica.*\.xlsx""", RegexOption.IGNORE_CASE)

        fun workbookLinks(html: String) = ATTACHMENT.findAll(html)
            .filter { SERIES_WORKBOOK.containsMatchIn(it.groupValues[2].replace(Regex("<[^>]+>"), "")) }.map { it.groupValues[1] }.distinct().toList()

        /** A label without its footnote mark, such as `1/`, and with single spaces. */
        fun String.clean() = replace(Regex("""\s+\d+/\s*$"""), "").replace(Regex("""\s+"""), " ").trim()
    }
}
