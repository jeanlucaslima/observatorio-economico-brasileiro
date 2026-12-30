package observatorio.connectors

import java.math.BigDecimal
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

/** Neither publication's page states a licence, and the catalogue does not list these datasets. */
internal val EFGG = Dataset(
    "stn-efgg", "EFGG", "Estatísticas Fiscais do Governo Geral (GFSM 2014)", STN.id,
    "https://www.tesourotransparente.gov.br/publicacoes/estatisticas-fiscais-do-governo-geral",
)
internal val COFOG_GG = Dataset(
    "stn-cofog-gg", "COFOG_GG", "Despesas por função do Governo Geral (COFOG)", STN.id,
    "https://www.tesourotransparente.gov.br/publicacoes/cofog-despesas-por-funcao-do-governo-geral",
)
internal val EFGG_PUBLICATION = Distribution("stn-efgg-publication", EFGG.id, "Workbook of the latest quarterly publication", EFGG.url)
internal val COFOG_GG_PUBLICATION = Distribution("stn-cofog-gg-publication", COFOG_GG.id, "Workbook attached to the latest yearly publication", COFOG_GG.url)

/**
 * One row of the Statement of Government Operations: its [code] in the first column (blank for the two balances) and its
 * [label] in the second, without footnote marks. Both are needed, as labels repeat.
 */
internal class GfsLine(val key: String, val code: String, val label: String, val name: String, val title: String)

internal val GFS_LINES = listOf(
    GfsLine("revenue", "1", "Receita", "Receita", "Revenue"),
    GfsLine("taxes", "11", "Impostos", "Impostos", "Taxes"),
    GfsLine("social-contributions", "12", "Contribuições sociais", "Contribuições sociais", "Social contributions"),
    GfsLine("transfers", "13", "Transferências / Doações", "Transferências recebidas", "Grants and transfers received"),
    GfsLine("other-revenue", "14", "Outras receitas", "Outras receitas", "Other revenue"),
    GfsLine("expenditure", "2M", "Despesa (2+31)", "Despesa total", "Total expenditure (expense plus net investment in nonfinancial assets)"),
    GfsLine("expense", "2", "Gasto", "Gasto", "Expense"),
    GfsLine("compensation", "21", "Remuneração de empregados", "Remuneração de empregados", "Compensation of employees"),
    GfsLine("goods-services", "22", "Uso de bens e serviços", "Uso de bens e serviços", "Use of goods and services"),
    GfsLine("interest", "24", "Juros", "Juros (despesa)", "Interest expense"),
    GfsLine("social-benefits", "27", "Benefícios previdenciários e assistenciais", "Benefícios previdenciários e assistenciais", "Social security and assistance benefits"),
    GfsLine("net-investment", "31", "Investimento líquido", "Investimento líquido", "Net investment in nonfinancial assets"),
    GfsLine("net-lending", "", "Capacidade (+)/Necessidade(-) líquida de financiamento (1-2M)", "Capacidade/necessidade líquida de financiamento", "Net lending (+) or net borrowing (-)"),
    GfsLine("primary-net-lending", "", "Capacidade (+)/Necessidade(-) líquida de financiamento primária ((1-1411)-(2M-24))", "Capacidade/necessidade líquida de financiamento primária", "Primary net lending (+) or net borrowing (-)"),
    GfsLine("net-operating-balance", "3.", "Resultado operacional líquido - ROL (1-2)", "Resultado operacional líquido", "Net operating balance (revenue less expense)"),
)

/** The consolidated general government's grants are what is left after its levels' transfers cancel out: not worth a series. */
private fun gfsLines(level: CtbLevel) = GFS_LINES.filter { level.key != "general-government" || it.key != "transfers" }

/** A function of government by its COFOG code as the workbook numbers it. `7` is the total. */
internal class CofogFunction(val key: String, val code: String, val label: String, val title: String)

internal val COFOG_FUNCTIONS = listOf(
    CofogFunction("total", "7", "Despesa total", "all functions"),
    CofogFunction("general-public-services", "701", "Serviços públicos gerais", "general public services (interest included)"),
    CofogFunction("defence", "702", "Defesa", "defence"),
    CofogFunction("public-order", "703", "Ordem pública e segurança", "public order and safety"),
    CofogFunction("economic-affairs", "704", "Assuntos econômicos", "economic affairs"),
    CofogFunction("environment", "705", "Proteção ambiental", "environmental protection"),
    CofogFunction("housing", "706", "Habitação e serviços comunitários", "housing and community amenities"),
    CofogFunction("health", "707", "Saúde", "health"),
    CofogFunction("culture", "708", "Lazer, cultura e religião", "recreation, culture and religion"),
    CofogFunction("education", "709", "Educação", "education"),
    CofogFunction("social-protection", "710", "Proteção social", "social protection"),
)

private val GENERAL_GOVERNMENT = CTB_LEVELS.single { it.key == "general-government" }

/**
 * The levels below the Union, each with a workbook attached to the quarterly publication under this title. The central
 * government has none: the attachment on the *budgetary* central government is a narrower sector, and is not read.
 */
private class Attached(val level: CtbLevel, val file: String, val heading: String)

private val ATTACHED = listOf(
    Attached(CTB_LEVELS.single { it.key == "state-governments" }, "demonstrativos-governos-estaduais.xlsx", "Governos Estaduais"),
    Attached(CTB_LEVELS.single { it.key == "municipal-governments" }, "demonstrativos-governos-municipais.xlsx", "Governos Municipais"),
)

private val ATTACHMENT = Regex("""<a\b[^>]*href="(https://thot-arquivos\.tesouro\.gov\.br/publicacao-anexo/\d+)"[^>]*title="([^"]*)"""", RegexOption.IGNORE_CASE)

private fun attachments(html: String, file: String) = ATTACHMENT.findAll(html).filter { it.groupValues[2].trim() == file }.map { it.groupValues[1] }.toList()

private fun sector(level: CtbLevel) = BRAZIL + Dimension("institutional-sector", "observatorio-sector", level.key, level.label)

private fun gfsSeries(line: GfsLine, level: CtbLevel, quarterly: Boolean = false) = "stn-gfs-${line.key}-${level.key}${if (quarterly) "-quarterly" else ""}"

private fun gfsShareSeries(line: GfsLine, level: CtbLevel) = "${gfsSeries(line, level)}-gdp"

private fun cofogSeries(function: CofogFunction) = "stn-gfs-function-${function.key}-general-government"

private fun sectorText(level: CtbLevel) = when (level.key) {
    "general-government" -> "General government (central, state and municipal together), consolidated: transfers and interest between levels eliminated"
    "central-government" -> "Central government (fiscal and social security budgets, with RGPS and civil servants' pensions; without the Banco Central and state-owned companies)"
    "state-governments" -> "State governments, the Federal District included"
    else -> "Municipal governments, with the source's estimate for those that did not report"
} + if (level.key == "general-government") "" else "; transfers to other levels of government not eliminated"

private const val ACCOUNTING = "GFSM 2014 as compiled by the National Treasury: revenue on a cash basis except interest (accrued), expenditure on an accrual basis (liquidated). "
private const val NOT_OTHERS = "Until 2019 the central government's interest, and so its expense, expenditure and net lending and the general " +
    "government's, include the Banco Central's results on reserves and currency derivatives; from 2020 they do not (the workbook's note 7). " +
    "Interest between levels of government stays in each level's figures, dependent state-owned companies are inside the state governments, and " +
    "income tax withheld by states and municipalities counts as central. " +
    "Not the RTN's primary result, not the Banco Central's consolidated public sector, not the federal public debt"
private const val BASIS = "${ACCOUNTING}R$ million at current prices. $NOT_OTHERS"
private const val SHARE_BASIS = "${ACCOUNTING}Yearly share of GDP as the Treasury states it, kept as the fraction the workbook holds (0.25 is 25% of GDP). $NOT_OTHERS"

/** The National Treasury's government finance statistics: the general government and its three levels. */
internal fun treasuryGeneralGovernment(gfsPage: String = EFGG.url!!, cofogPage: String = COFOG_GG.url!!): PortfolioPart {
    val yearly = CTB_LEVELS.flatMap { level -> gfsLines(level).map { it to level } }
    val quarterly = (listOf(GENERAL_GOVERNMENT) + ATTACHED.map { it.level }).flatMap { level -> gfsLines(level).map { it to level } }
    // A quarter came out about three months after its end (the second quarter of 2026 on 1 October), a year's functions about
    // a year after. Our estimates. Every publication may restate the whole history.
    fun descriptor(id: String, distribution: Distribution, months: EveryMonths, from: Long, to: Long) = SeriesDescriptor(
        id, distribution.id, months, AfterPeriodEnds(Duration.ofDays(from), Duration.ofDays(to), KNOWLEDGE_ZONE),
        HistoricalCoverage(LocalDate.of(2010, 1, 1)), RevisionPolicy(RevisionScope.Everything, Duration.ofDays(90)), Duration.ofDays(7),
    )
    val gfsDescriptors = yearly.map { (line, level) -> descriptor(gfsSeries(line, level), EFGG_PUBLICATION, EveryMonths.YEARLY, 80, 180) } +
        quarterly.map { (line, level) -> descriptor(gfsSeries(line, level, true), EFGG_PUBLICATION, EveryMonths.QUARTERLY, 80, 120) } +
        yearly.map { (line, level) -> descriptor(gfsShareSeries(line, level), EFGG_PUBLICATION, EveryMonths.YEARLY, 80, 180) }
    val cofogDescriptors = COFOG_FUNCTIONS.map { descriptor(cofogSeries(it), COFOG_GG_PUBLICATION, EveryMonths.YEARLY, 340, 400) }

    fun indicatorId(line: GfsLine, level: CtbLevel) = "gfs-${line.key}-${level.key}"
    fun shareId(line: GfsLine, level: CtbLevel) = "${indicatorId(line, level)}-gdp"
    fun series(id: String, level: CtbLevel, name: String, title: String, indicator: String, dataset: Dataset, frequency: Frequency, unit: MeasurementUnit = Units.brlMillion) =
        Series(id, name, title, indicator, dataset.id, frequency, Transformation.NONE, unit, sector(level))

    return PortfolioPart(
        datasets = listOf(EFGG, COFOG_GG),
        distributions = listOf(EFGG_PUBLICATION, COFOG_GG_PUBLICATION),
        indicators = yearly.map { (line, level) ->
            Indicator(
                indicatorId(line, level), indicatorId(line, level).uppercase().replace('-', '_'), "${line.name} (${level.label}, GFS)", STN.id,
                "${line.title}. ${sectorText(level)}. $BASIS",
            )
        } + yearly.map { (line, level) ->
            Indicator(
                shareId(line, level), shareId(line, level).uppercase().replace('-', '_'), "${line.name}/PIB (${level.label}, GFS)", STN.id,
                "${line.title}, as a share of GDP. ${sectorText(level)}. $SHARE_BASIS",
            )
        } + COFOG_FUNCTIONS.map {
            Indicator(
                "gfs-function-${it.key}-general-government", "GFS_FUNCTION_${it.key.uppercase().replace('-', '_')}_GENERAL_GOVERNMENT",
                "Despesa por função: ${it.label} (Governo Geral, COFOG)", STN.id,
                "Expenditure on ${it.title}. ${sectorText(GENERAL_GOVERNMENT)}. COFOG on GFSM 2014: accrual basis (liquidated), transfers between levels on a cash basis. " +
                    "R$ million at current prices. A separate yearly compilation, which may not match the quarterly statistics' total expenditure",
            )
        },
        series = yearly.map { (line, level) ->
            series(gfsSeries(line, level), level, line.key, "${line.title}, ${level.title}, yearly", indicatorId(line, level), EFGG, Frequency.YEARLY)
        } + quarterly.map { (line, level) ->
            val of = if (level == GENERAL_GOVERNMENT) "general government" else level.title
            series(gfsSeries(line, level, true), level, line.key, "${line.title}, $of, quarterly", indicatorId(line, level), EFGG, Frequency.QUARTERLY)
        } + yearly.map { (line, level) ->
            series(gfsShareSeries(line, level), level, line.key, "${line.title}, ${level.title}, share of GDP, yearly", shareId(line, level), EFGG, Frequency.YEARLY, FRACTION_OF_GDP)
        } + COFOG_FUNCTIONS.map {
            series(cofogSeries(it), GENERAL_GOVERNMENT, it.key, "General government expenditure on ${it.title}, yearly", "gfs-function-${it.key}-general-government", COFOG_GG, Frequency.YEARLY)
        },
        services = listOf(
            GfsService(EFGG, EFGG_PUBLICATION, gfsDescriptors, URI(gfsPage)),
            CofogService(COFOG_GG, COFOG_GG_PUBLICATION, cofogDescriptors, URI(cofogPage)),
        ),
    )
}

/**
 * A workbook linked from a publication's page: its address changes with each publication, so the page is asked first.
 * Each publication restates earlier periods, so every reading covers everything.
 */
internal abstract class TreasuryPublicationService(dataset: Dataset, private val distribution: Distribution, series: List<SeriesDescriptor>, private val page: URI) : SourceService {
    override val datasets = listOf(DatasetDescriptor(dataset, listOf(DistributionDescriptor(distribution)), series))
    private val ids = series.map { it.seriesId }

    override fun plan(need: SyncNeed) = listOf(RequestGroup(ids, need.from, need.to, listOf(SourceRequest(distribution.id, page))))

    override fun followUps(artifact: Artifact): List<SourceRequest> {
        if (isWorkbook(artifact)) return emptyList()
        val html = artifact.text()
        val main = links(html).distinct().singleOrNull() ?: return emptyList()
        return listOf(SourceRequest(distribution.id, URI(main))) + others(html)
    }

    /** What else the page links that is read along with the main workbook. */
    protected open fun others(html: String): List<SourceRequest> = emptyList()

    protected fun optional(url: String) = SourceRequest(distribution.id, URI(url), required = false)

    override fun interpret(artifacts: List<Artifact>): Interpretation {
        val artifact = artifacts.singleOrNull(::isWorkbook) ?: return noWorkbook(artifacts.first(), "Expected one workbook linked from the page")
        return interpret(artifact) { read(it) }
    }

    protected fun noWorkbook(artifact: Artifact, message: String) =
        Interpretation(emptyList(), emptyList(), listOf(problem("${interpreter.serviceId}.workbook", artifact, message)))

    /** What [read] takes from one workbook. A workbook that is not as expected gives nothing, whatever the others give. */
    protected fun interpret(artifact: Artifact, read: Reading.(Workbook) -> Unit): Interpretation {
        val reading = Reading(artifact)
        return try {
            reading.read(Xlsx.read(artifact.bytes))
            Interpretation(reading.candidates, reading.covers, reading.problems)
        } catch (e: UnreadableWorkbook) {
            reading.unusable("Not a readable workbook: ${e.message}")
        } catch (e: UnknownLayout) {
            reading.unusable(e.message.orEmpty())
        }
    }

    /** The workbook's address, as the page links it. */
    protected abstract fun links(html: String): List<String>

    protected abstract fun Reading.read(workbook: Workbook)

    protected class UnknownLayout(message: String) : Exception(message)

    protected inner class Reading(val artifact: Artifact) {
        val candidates = mutableListOf<ObservationCandidate>()
        val covers = mutableListOf<StatedCoverage>()
        val problems = mutableListOf<Finding>()

        /** Nothing is recorded from a workbook that is not laid out as expected. */
        fun unusable(message: String) = Interpretation(emptyList(), emptyList(), listOf(problem("${interpreter.serviceId}.layout", artifact, message)))

        /** The sheet, if its title, unit and corner heading are the expected ones. */
        fun sheet(workbook: Workbook, name: String, title: List<String>, corner: String, unit: String = UNIT): Sheet {
            val sheet = workbook.sheet(name) ?: throw UnknownLayout("No sheet '$name'")
            val heading = listOf(sheet.label(1, 1), sheet.label(2, 1), sheet.label(4, 1))
            if (title.any { it !in heading[0].orEmpty() } || heading[1] != unit || heading[2] != corner) throw UnknownLayout("$name is not the expected table: $heading")
            return sheet
        }

        /** The one row with this code in column A and this label in column B. */
        fun row(sheet: Sheet, code: String, label: String): Row = sheet.rows.singleOrNull {
            it.index > 4 && code(it[1]) == code && (it[2] as? Cell.Text)?.value?.let(::clean) == label
        } ?: throw UnknownLayout("No row '$code' '$label' in ${sheet.name}, or more than one")

        /** The values of [row] in the columns of [periods]. An empty cell and `n.d.` (not available, as the sheet says) are no value. */
        fun values(sheet: Sheet, row: Row, series: String, periods: Map<Int, ReferencePeriod>): Map<Int, BigDecimal> {
            val read = sortedMapOf<Int, BigDecimal>()
            for ((column, period) in periods) {
                val cell = row[column] ?: continue
                if (cell is Cell.Text && cell.value.trim() == "n.d.") continue
                if (cell !is Cell.Number) {
                    problems += problem("${interpreter.serviceId}.value", artifact, "Not a number: $cell", "${sheet.name}!${cell.ref}", series, period.start)
                    continue
                }
                read[column] = cell.value
                candidates += ObservationCandidate(
                    series, period, cell.value, ValueKind.OBSERVED,
                    listOf(Evidence(artifact.retrieval.id, EvidenceClaim.OBSERVATION_VALUE, "${sheet.name}!${cell.ref}")),
                )
            }
            if (read.isNotEmpty()) covers += StatedCoverage(series, periods.getValue(read.firstKey()).start, periods.getValue(read.lastKey()).start)
            return read
        }

        /** Says that a sum the table states about itself does not hold, within the rounding of its stored values. */
        fun identity(sheet: Sheet, what: String, total: BigDecimal?, parts: List<BigDecimal?>, period: LocalDate, tolerance: BigDecimal = TOLERANCE) {
            if (total == null || null in parts || (parts.sumOf { it!! } - total).abs() <= tolerance) return
            problems += Finding(
                "${interpreter.serviceId}.identity", QualityDimension.CONSISTENCY, Severity.WARNING, artifact.retrieval.datasetId, "$what does not hold", null, period,
                listOf(ArtifactPointer(artifact.retrieval.id, sheet.name)),
            )
        }
    }

    protected companion object {
        const val UNIT = "R\$ Milhões - Valores Correntes"

        /** In R$ million. */
        val TOLERANCE = BigDecimal("0.01")

        /** A label without its footnote marks, such as ` 3/` or, stuck to the word, `3/`, and with single spaces. */
        fun clean(text: String) = text.replace(Regex("""\s*\d{1,2}/"""), "").replace(Regex("""\s+"""), " ").trim()

        /** Codes are stored as numbers (`11`) or text (`2M`, `3.`). */
        fun code(cell: Cell?) = when (cell) {
            is Cell.Number -> cell.value.stripTrailingZeros().toPlainString()
            is Cell.Text -> cell.value.trim()
            else -> ""
        }

        fun Sheet.label(row: Int, column: Int) = (this[row, column] as? Cell.Text)?.value?.let(::clean)

        fun year(cell: Cell) = (cell as? Cell.Number)?.value?.let { runCatching { it.intValueExact() }.getOrNull() }?.takeIf { it in 1900..2200 }

        fun yearPeriod(year: Int) = ReferencePeriod(LocalDate.of(year, 1, 1), LocalDate.of(year, 12, 31))

        fun isWorkbook(artifact: Artifact) = artifact.bytes.size > 4 && artifact.bytes[0] == 'P'.code.toByte() && artifact.bytes[1] == 'K'.code.toByte()
    }
}

/**
 * The workbooks of the quarterly publication. Of the main one, three sheets are read:
 *
 * - `2.1`, yearly, in R$ million at current prices: eight columns per year, of which the central government
 *   (consolidated), the states, the municipalities and the general government are read.
 * - `2.1.a`, the same table as shares of GDP, stored as fractions. It must have the same years.
 * - `1.2`, quarterly, in R$ million: the consolidated general government, one column per quarter from 2010.
 *
 * Of each of the two attached to it, on the states and on the municipalities, sheet `1.1` is read: the same statement
 * by quarter, in R$ million. Each workbook is told by the address the page gives it, and is read on its own.
 */
internal class GfsService(dataset: Dataset, distribution: Distribution, series: List<SeriesDescriptor>, page: URI) : TreasuryPublicationService(dataset, distribution, series, page) {
    override val interpreter = Interpreter("stn-gfs", "2")

    /** The page's download button. Its attachments are addressed otherwise. */
    override fun links(html: String) = LINK.findAll(html).map { it.groupValues[1] }.toList()

    override fun others(html: String) = ATTACHED.mapNotNull { attachments(html, it.file).distinct().singleOrNull()?.let(::optional) }

    override fun interpret(artifacts: List<Artifact>): Interpretation {
        val (books, pages) = artifacts.partition(::isWorkbook)
        val page = pages.firstOrNull() ?: return noWorkbook(artifacts.first(), "Expected the publication's page")
        val html = page.text()
        fun book(links: List<String>) = links.distinct().singleOrNull()?.let { url -> books.singleOrNull { it.retrieval.requestUrl == url } }
        val main = book(links(html)) ?: return noWorkbook(page, "Expected one workbook linked from the page")
        val readings = listOf(interpret(main) { read(it) }) + ATTACHED.map { attached ->
            val workbook = book(attachments(html, attached.file))
                ?: return@map noWorkbook(page, "Expected one attachment '${attached.file}' linked from the page, and its workbook")
            interpret(workbook) { subnational(it, attached) }
        }
        return Interpretation(readings.flatMap { it.candidates }, readings.flatMap { it.covers }, readings.flatMap { it.problems })
    }

    override fun Reading.read(workbook: Workbook) {
        val amounts = sheet(workbook, "2.1", listOf("Demonstrativo de Operações do Governo Geral por esfera de governo", "Anual"), CORNER)
        val shares = sheet(workbook, "2.1.a", listOf("Demonstrativo de Operações do Governo Geral por esfera de governo", "Anual"), CORNER, SHARE_UNIT)
        val years = years(amounts)
        years(shares).let { if (it != years) throw UnknownLayout("2.1.a has the years $it and 2.1 has $years") }
        yearly(amounts, years, "", TOLERANCE, ::gfsSeries)
        yearly(shares, years, " (share of GDP)", SHARE_TOLERANCE, ::gfsShareSeries)
        val sheet = sheet(workbook, "1.2", listOf("Demonstrativo de Operações do Governo Geral", "Trimestral"), CORNER)
        quarterly(sheet, GENERAL_GOVERNMENT)
    }

    private fun Reading.subnational(workbook: Workbook, attached: Attached) {
        val title = listOf("Demonstrativo de Operações dos ${attached.heading}", "Trimestral")
        quarterly(sheet(workbook, "1.1", title, "Resultado de Operações - ${attached.heading}"), attached.level)
    }

    /** The years of a yearly sheet by sector, if its blocks are laid out as expected. */
    private fun Reading.years(sheet: Sheet): List<Int> {
        val starts = sheet.row(4)?.cells.orEmpty().filter { it.column > 2 }
        val years = starts.map { year(it) ?: throw UnknownLayout("${sheet.name}!${it.ref} is not a year") }
        if (starts.isEmpty() || starts.withIndex().any { (i, cell) -> cell.column != FIRST_COLUMN + i * BLOCK || years[i] != years[0] + i }) {
            throw UnknownLayout("Row 4 of ${sheet.name} is not a year every $BLOCK columns: $years")
        }
        for (cell in starts) {
            val at = cell.column
            val found = BLOCK_LABELS.map { (row, offset, _) -> sheet.label(row, at + offset) }
            if (found != BLOCK_LABELS.map { it.third }) throw UnknownLayout("The sectors of the year at ${sheet.name}!${cell.ref} are not the expected ones: $found")
        }
        if (sheet.rows.any { row -> row.index > 6 && row.cells.any { it is Cell.Number && it.column >= FIRST_COLUMN + years.size * BLOCK } }) {
            throw UnknownLayout("Values right of the last year of ${sheet.name}")
        }
        return years
    }

    private fun Reading.yearly(sheet: Sheet, years: List<Int>, what: String, tolerance: BigDecimal, series: (GfsLine, CtbLevel) -> String) {
        for (level in CTB_LEVELS) {
            val periods = years.indices.associate { FIRST_COLUMN + it * BLOCK + OFFSETS.getValue(level.key) to yearPeriod(years[it]) }
            statement(sheet, level, periods, what, tolerance) { series(it, level) }
        }
    }

    private fun Reading.quarterly(sheet: Sheet, level: CtbLevel) {
        val periods = sheet.row(4)?.cells.orEmpty().filter { it.column > 2 }.mapIndexed { i, cell ->
            val year = 2010 + i / 4
            val expected = "$year-${QUARTERS[i % 4]}"
            if (cell.column != 3 + i || (cell as? Cell.Text)?.value?.trim() != expected) throw UnknownLayout("${sheet.name}!${cell.ref} is not the quarter $expected")
            val start = LocalDate.of(year, 1 + i % 4 * 3, 1)
            cell.column to ReferencePeriod(start, start.plusMonths(3).minusDays(1))
        }.toMap()
        if (periods.isEmpty()) throw UnknownLayout("No quarters in row 4 of ${sheet.name}")
        if (sheet.rows.any { row -> row.index > 4 && row.cells.any { it is Cell.Number && it.column > 2 && it.column !in periods } }) throw UnknownLayout("Values outside the quarters of ${sheet.name}")
        statement(sheet, level, periods, "", TOLERANCE) { gfsSeries(it, level, true) }
    }

    /** The lines of one sector, then the statement's own identities as a check that they were read for what they are. */
    private fun Reading.statement(sheet: Sheet, level: CtbLevel, periods: Map<Int, ReferencePeriod>, what: String, tolerance: BigDecimal, series: (GfsLine) -> String) {
        val rows = gfsLines(level).associate { it.key to row(sheet, it.code, it.label) }
        val read = gfsLines(level).associate { it.key to values(sheet, rows.getValue(it.key), series(it), periods) }
        for ((column, period) in periods) {
            fun v(key: String) = read.getValue(key)[column]
            val at = "in ${level.title} for ${period.start}$what"
            identity(sheet, "Expenditure = expense + net investment $at", v("expenditure"), listOf(v("expense"), v("net-investment")), period.start, tolerance)
            identity(sheet, "Revenue = expenditure + net lending $at", v("revenue"), listOf(v("expenditure"), v("net-lending")), period.start, tolerance)
            identity(sheet, "Revenue = expense + net operating balance $at", v("revenue"), listOf(v("expense"), v("net-operating-balance")), period.start, tolerance)
        }
    }

    private companion object {
        const val CORNER = "Resultado de Operações - Governo Geral"
        const val SHARE_UNIT = "Valores em % do PIB"

        /** In fractions of GDP. */
        val SHARE_TOLERANCE = BigDecimal("0.000000001")
        const val FIRST_COLUMN = 3
        const val BLOCK = 8
        val QUARTERS = listOf("I", "II", "III", "IV")

        /** Row, offset within a year's block, label. */
        val BLOCK_LABELS = listOf(
            Triple(5, 0, "Governo Central"), Triple(6, 3, "Governo Central"), Triple(5, 4, "Governos Estaduais"), Triple(5, 5, "Governos Municipais"),
            Triple(5, 6, "Coluna de Consolidação"), Triple(5, 7, "Governo Geral"),
        )
        val OFFSETS = mapOf("central-government" to 3, "state-governments" to 4, "municipal-governments" to 5, "general-government" to 7)
        val LINK = Regex("""href="(https://thot-arquivos\.tesouro\.gov\.br/publicacao/\d+)"""")
    }
}

/** Sheet `1.5` of the workbook of expenditure by function: the general government, one column per year, in R$ million. */
internal class CofogService(dataset: Dataset, distribution: Distribution, series: List<SeriesDescriptor>, page: URI) : TreasuryPublicationService(dataset, distribution, series, page) {
    override val interpreter = Interpreter("stn-cofog-gg", "1")

    override fun links(html: String) = attachments(html, FILE)

    override fun Reading.read(workbook: Workbook) {
        val sheet = sheet(workbook, "1.5", listOf("Despesa por função de governo", "Governo Geral - Brasil - Anual"), "Governo Geral")
        val periods = sheet.row(4)?.cells.orEmpty().filter { it.column > 2 }.mapIndexed { i, cell ->
            val year = year(cell)
            if (cell.column != 3 + i || year != 2010 + i) throw UnknownLayout("1.5!${cell.ref} is not the year ${2010 + i}")
            cell.column to yearPeriod(year)
        }.toMap()
        if (periods.isEmpty()) throw UnknownLayout("No years in row 4 of 1.5")
        if (sheet.rows.any { row -> row.index > 4 && row.cells.any { it is Cell.Number && it.column > 2 && it.column !in periods } }) throw UnknownLayout("Values outside the years of 1.5")
        val rows = COFOG_FUNCTIONS.map { it to row(sheet, it.code, it.label) }
        val read = rows.map { (function, row) -> values(sheet, row, cofogSeries(function), periods) }
        for ((column, period) in periods) {
            identity(sheet, "The ten functions add up to the total for ${period.start.year}", read.first()[column], read.drop(1).map { it[column] }, period.start)
        }
    }

    private companion object {
        const val FILE = "COFOG GG.xlsx"
    }
}
