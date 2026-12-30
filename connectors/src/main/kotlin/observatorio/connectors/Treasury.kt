package observatorio.connectors

import java.math.BigDecimal
import java.math.MathContext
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
 * One line of a table, by default 1.1. [code] is the Treasury's own numbering, and [label] the line as the workbook writes
 * it, without its footnote mark and extra spaces. Both must match: the numbering has changed before, and a number alone
 * could then silently come to mean something else.
 *
 * [since] is the first period read. The breakdowns were not made from the start, and the months before hold 0 while the
 * line they divide does not: those zeros say "not separated", not "nothing", so they are not read. Lines of 1.1 have the
 * same zeros, but are kept as they were first recorded, from 1997.
 */
internal class RtnLine(val code: String, val label: String, val title: String, val sheet: String = "1.1", val since: YearMonth = YearMonth.of(1997, 1)) {
    val seriesId = "stn-rtn-$sheet-$code"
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
internal fun treasury(page: String = RTN.url!!, tables: List<RtnTable> = RTN_TABLES): PortfolioPart {
    val all = tables.flatMap { table -> table.lines.map { table to it } }
    // The bulletin comes out near the end of the following month, and each edition restates about six months. Both are
    // what we saw, not a published rule. The yearly shares restate every year whose GDP was revised.
    val descriptors = all.map { (table, line) ->
        SeriesDescriptor(
            line.seriesId, RTN_PUBLICATION.id, if (table.kind == RtnKind.MONTHLY_AMOUNT) EveryMonths.MONTHLY else EveryMonths.YEARLY,
            AfterPeriodEnds(Duration.ofDays(25), Duration.ofDays(45), KNOWLEDGE_ZONE),
            HistoricalCoverage(line.since.atDay(1)), RevisionPolicy(RevisionScope.Everything, Duration.ofDays(30)), Duration.ofHours(12),
        )
    }
    // Codes repeat from table to table. Those of 1.1 stand alone, because they came first.
    fun indicator(table: RtnTable, line: RtnLine) = "central-government-rtn-${if (table.main) "" else "${table.sheet}-"}${line.code}"
    return PortfolioPart(
        sources = listOf(STN),
        datasets = listOf(RTN),
        distributions = listOf(RTN_PUBLICATION, RTN_CKAN),
        indicators = all.map { (table, line) ->
            val code = if (table.main) "RTN_${line.code}" else "RTN_TABLE_${table.sheet}_${line.code}"
            Indicator(indicator(table, line), code.replace(Regex("[.-]"), "_").uppercase(), line.label, STN.id, "${line.title}. ${table.description}")
        },
        series = all.map { (table, line) ->
            Series(
                line.seriesId, if (table.main) line.code else "${table.sheet}/${line.code}", "Central government: ${line.title.replaceFirstChar(Char::lowercase)}", indicator(table, line), RTN.id,
                if (table.kind == RtnKind.MONTHLY_AMOUNT) Frequency.MONTHLY else Frequency.YEARLY, Transformation.NONE,
                if (table.kind == RtnKind.MONTHLY_AMOUNT) Units.brlMillion else FRACTION_OF_GDP, BRAZIL + CENTRAL_GOVERNMENT,
            )
        },
        services = listOf(RtnService(RTN, RTN_PUBLICATION, descriptors, tables, URI(page))),
    )
}

/**
 * The Treasury's historical series workbook: table 1.1, the central government's primary result, monthly, in millions of
 * reais at current prices, and the other [tables] of the same file.
 *
 * - The bulletin's page links the current workbook, whose address changes with every edition. So the page is asked
 *   first and the workbook is a follow-up. The catalogue's fixed address lags by days and is not used.
 * - Each edition holds the whole history and restates recent months, so every reading covers everything.
 * - Values are kept exactly as stored, which is with the full precision of the Treasury's own arithmetic.
 * - An empty cell is no value. It is never read as zero.
 * - Each table stands or falls alone. One other than 1.1 is dropped with a warning, not an error, because an error that
 *   names no period would put in doubt what the sound tables say.
 */
internal class RtnService(
    dataset: Dataset,
    private val distribution: Distribution,
    series: List<SeriesDescriptor>,
    private val tables: List<RtnTable>,
    private val page: URI,
) : SourceService {
    // Version 1 read table 1.1 alone.
    override val interpreter = Interpreter("stn-rtn", "2")
    override val datasets = listOf(DatasetDescriptor(dataset, listOf(DistributionDescriptor(distribution)), series))
    private val ids = tables.flatMap { table -> table.lines.map { it.seriesId } }

    init {
        require(ids.toSet() == series.map { it.seriesId }.toSet()) { "Each series needs its line" }
    }

    /** One group whatever is asked: the workbook cannot be had in parts. */
    override fun plan(need: SyncNeed) = listOf(RequestGroup(ids, need.from, need.to, listOf(SourceRequest(distribution.id, page))))

    override fun followUps(artifact: Artifact): List<SourceRequest> {
        if (isWorkbook(artifact)) return emptyList()
        return workbookLinks(artifact.text()).singleOrNull()?.let { listOf(SourceRequest(distribution.id, URI(it))) }.orEmpty()
    }

    override fun interpret(artifacts: List<Artifact>): Interpretation {
        val artifact = artifacts.singleOrNull(::isWorkbook) ?: return artifacts.first().let { page ->
            val links = if (isWorkbook(page)) "several workbooks" else "${workbookLinks(page.text()).size} links to a historical series workbook"
            Interpretation(emptyList(), emptyList(), listOf(problem("stn-rtn.workbook", page, "Expected one workbook, found $links")))
        }
        val book = try {
            Xlsx.read(artifact.bytes)
        } catch (e: UnreadableWorkbook) {
            return Interpretation(emptyList(), emptyList(), listOf(problem("stn-rtn.layout", artifact, "Not a readable workbook: ${e.message}")))
        }
        var main: Reading? = null
        val read = tables.map { table ->
            try {
                read(table, book, artifact, main).also { if (table.main) main = it }.interpretation
            } catch (e: NotTheTable) {
                val finding = problem("stn-rtn.layout", artifact, e.message, table.sheet)
                Interpretation(emptyList(), emptyList(), listOf(if (table.main) finding else finding.copy(severity = Severity.WARNING)))
            }
        }
        return Interpretation(read.flatMap { it.candidates }, read.flatMap { it.covers }, read.flatMap { it.problems })
    }

    /** What a table says: its values by line code and first day of the period. */
    private class Reading(val values: Map<String, Map<LocalDate, BigDecimal>>, val interpretation: Interpretation)

    /** The sheet is missing or is not what we take it for, so nothing in it is read. */
    private class NotTheTable(override val message: String) : Exception(message)

    private fun read(table: RtnTable, book: Workbook, artifact: Artifact, main: Reading?): Reading {
        val name = table.sheet
        val sheet = book.sheet(name) ?: throw NotTheTable("No sheet '$name'")
        // The title and the unit are what make a number in this sheet mean what the catalog says it means.
        val title = (sheet[2, 1] as? Cell.Text)?.value.orEmpty().clean()
        val unit = (sheet[3, 1] as? Cell.Text)?.value.orEmpty().clean()
        if (table.title.any { it !in title } || unit != table.kind.unit) throw NotTheTable("Not table $name as we know it: '$title', '$unit'")

        val periods = periods(table, book, sheet)
        val rows = sheet.rows.filter { it.index > HEADER }.mapNotNull { row -> (row[1] as? Cell.Text)?.value?.clean()?.let { it to row } }
            .takeWhile { (label, _) -> if (table.main) NUMBERED.containsMatchIn(label) else !label.startsWith(NOTES) }
        fun row(label: String) = rows.singleOrNull { it.first == label }?.second

        val problems = mutableListOf<Finding>()
        val candidates = mutableListOf<ObservationCandidate>()
        val covers = mutableListOf<StatedCoverage>()
        val read = mutableMapOf<String, Map<LocalDate, BigDecimal>>()
        for (line in table.lines) {
            val row = row(line.label)
            if (row == null) {
                val message = "No line '${line.label}', or more than one"
                if (!table.main) throw NotTheTable("$name: $message")
                problems += problem("stn-rtn.line", artifact, message, "$name!A", line.seriesId)
                continue
            }
            val values = sortedMapOf<LocalDate, BigDecimal>()
            for (cell in row.cells.filter { it.column > 1 }) {
                val period = periods[cell.column]
                when {
                    period == null -> problems += problem("stn-rtn.column", artifact, "A value outside the ${table.periodName}s of row $HEADER", "$name!${cell.ref}", line.seriesId)
                    period.start < line.since.atDay(1) -> Unit
                    cell !is Cell.Number -> problems += problem("stn-rtn.value", artifact, "Not a number: $cell", "$name!${cell.ref}", line.seriesId, period.start)
                    else -> {
                        values[period.start] = cell.value
                        candidates += ObservationCandidate(
                            line.seriesId, period, cell.value, ValueKind.OBSERVED,
                            listOf(Evidence(artifact.retrieval.id, EvidenceClaim.OBSERVATION_VALUE, "$name!${cell.ref}")),
                        )
                    }
                }
            }
            read[line.code] = values
            if (values.isNotEmpty()) covers += StatedCoverage(line.seriesId, values.firstKey(), values.lastKey())
        }
        if (table.kind == RtnKind.YEARLY_SHARE_OF_GDP) checkShares(table, read, sheet, periods, main)

        fun note(rule: String, dimension: QualityDimension, message: String, period: LocalDate? = null) {
            problems += Finding("stn-rtn.$rule", dimension, Severity.WARNING, artifact.retrieval.datasetId, message, null, period, listOf(ArtifactPointer(artifact.retrieval.id, name)))
        }
        // A line we do not know is news about the table, and never a reason to guess. The details repeat the lines of 1.1.
        val known = (table.lines + RTN_LINES).mapTo(mutableSetOf()) { it.label }
        rows.map { it.first }.filter { NUMBERED.containsMatchIn(it) && it !in known && !table.others.containsMatchIn(it) }
            .forEach { note("unknown-line", QualityDimension.COMPLETENESS, "A line this parser does not read: '$it'") }
        if (table.main) {
            // The table's own arithmetic: revenue less transfers less expenditure is the primary result.
            val (revenue, transfers, expenditure, result) = listOf("1", "2", "4", "5").map { read[it].orEmpty() }
            result.forEach { (month, stated) ->
                val computed = listOf(revenue[month], transfers[month], expenditure[month]).takeIf { null !in it }?.let { (r, t, e) -> r!! - t!! - e!! }
                if (computed != null && (computed - stated).abs() > TOLERANCE) note("identity", QualityDimension.CONSISTENCY, "Lines 1 - 2 - 4 give $computed, but line 5 says $stated", month)
            }
        }
        for (sum in table.sums) {
            val whole = row(sum.whole) ?: throw NotTheTable("$name: No line '${sum.whole}', or more than one")
            for ((column, period) in periods) {
                val stated = (whole[column] as? Cell.Number)?.value ?: continue
                val parts = sum.parts.map { read.getValue(it)[period.start] }
                val less = sum.less.map { read.getValue(it)[period.start] }
                if (null in parts || null in less) continue
                val computed = parts.sumOf { it!! } - less.sumOf { it!! }
                val tolerance = if (table.kind == RtnKind.MONTHLY_AMOUNT) SUM_TOLERANCE else SHARE_TOLERANCE
                if ((computed - stated).abs() > tolerance) note("identity", QualityDimension.CONSISTENCY, "The parts of '${sum.whole}' give $computed, but the line says $stated", period.start)
            }
        }
        return Reading(read, Interpretation(candidates, covers, problems))
    }

    /** The period of each column. The header must be an unbroken run of months, or of years. */
    private fun periods(table: RtnTable, book: Workbook, sheet: Sheet): Map<Int, ReferencePeriod> {
        val step = if (table.kind == RtnKind.MONTHLY_AMOUNT) 1L else 12L
        val starts = sortedMapOf<Int, YearMonth>()
        for (cell in sheet.row(HEADER)?.cells.orEmpty().filter { it.column > 1 }) {
            val number = (cell as? Cell.Number)?.value
            starts[cell.column] = when (table.kind) {
                RtnKind.MONTHLY_AMOUNT -> number?.let(book::date)?.takeIf { it.dayOfMonth == 1 }?.let(YearMonth::from) ?: throw NotTheTable("${table.sheet}!${cell.ref} is not the first day of a month")
                RtnKind.YEARLY_SHARE_OF_GDP -> number?.let { runCatching { it.intValueExact() }.getOrNull() }?.takeIf { it in 1900..2200 }?.let { YearMonth.of(it, 1) }
                    ?: throw NotTheTable("${table.sheet}!${cell.ref} is not a year")
            }
        }
        val unbroken = starts.values.zipWithNext().all { (a, b) -> a.plusMonths(step) == b } && starts.keys.zipWithNext().all { (a, b) -> a + 1 == b }
        if (starts.isEmpty() || !unbroken) throw NotTheTable("${table.sheet}: row $HEADER is not an unbroken run of ${table.periodName}s")
        return starts.mapValues { (_, start) -> ReferencePeriod(start.atDay(1), start.plusMonths(step - 1).atEndOfMonth()) }
    }

    /**
     * The sheet says "%" and holds fractions. To know that it still does, and which GDP it means, each share times the
     * sheet's own GDP must be the sum of the twelve months of the same line in table 1.1.
     */
    private fun checkShares(table: RtnTable, shares: Map<String, Map<LocalDate, BigDecimal>>, sheet: Sheet, periods: Map<Int, ReferencePeriod>, main: Reading?) {
        val gdp = sheet.rows.singleOrNull { (it[1] as? Cell.Text)?.value?.clean() == GDP } ?: throw NotTheTable("${table.sheet}: no line '$GDP', or more than one")
        val months = main?.values ?: throw NotTheTable("${table.sheet}: without table ${RtnTable.MAIN} its shares cannot be checked")
        for ((column, period) in periods) {
            val year = (0L..11L).map { period.start.plusMonths(it) }
            for ((code, values) in shares) {
                val share = values[period.start] ?: continue
                val amounts = months[code]?.let { line -> year.map { line[it] } } ?: continue
                // A year that table 1.1 does not hold to its end is not a year yet.
                if (null in amounts) throw NotTheTable("${table.sheet}: ${period.start.year} has a share of GDP, but not twelve months in table ${RtnTable.MAIN}")
                val product = (gdp[column] as? Cell.Number)?.value?.multiply(share, MathContext.DECIMAL64)
                if (product == null || (product - amounts.sumOf { it!! }).abs() > TOLERANCE) throw NotTheTable("${table.sheet}: line $code of ${period.start.year} is not the year's amount over GDP")
            }
        }
    }

    private val RtnTable.periodName get() = if (kind == RtnKind.MONTHLY_AMOUNT) "month" else "year"

    private fun isWorkbook(artifact: Artifact) = artifact.bytes.size > 4 && artifact.bytes[0] == 'P'.code.toByte() && artifact.bytes[1] == 'K'.code.toByte()

    private companion object {
        const val HEADER = 5
        const val GDP = "PIB Nominal (R\$ Milhões)"

        /** What the first note under a table starts with. */
        const val NOTES = "Obs."
        val NUMBERED = Regex("""^\d+(\.\d+)*\.?\s""")
        val TOLERANCE = BigDecimal("0.01")

        /** The breakdown of benefits is stated by another ministry, and once misses the line by 0.018 million. */
        val SUM_TOLERANCE = BigDecimal("0.05")
        val SHARE_TOLERANCE = BigDecimal("0.000001")

        /** Attachments whose link text names a historical series workbook. The numbers in their addresses say nothing. */
        val ATTACHMENT = Regex("""<a\b[^>]*href="(https://thot-arquivos\.tesouro\.gov\.br/publicacao-anexo/\d+)"[^>]*>(.*?)</a>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        val SERIES_WORKBOOK = Regex("""s[eé]rie[\s_-]*hist[oó]rica.*\.xlsx""", RegexOption.IGNORE_CASE)

        fun workbookLinks(html: String) = ATTACHMENT.findAll(html)
            .filter { SERIES_WORKBOOK.containsMatchIn(it.groupValues[2].replace(Regex("<[^>]+>"), "")) }.map { it.groupValues[1] }.distinct().toList()

        /** A label without its footnote mark, such as `1/`, and with single spaces. */
        fun String.clean() = replace(Regex("""\s+\d+/\s*$"""), "").replace(Regex("""\s+"""), " ").trim()
    }
}
