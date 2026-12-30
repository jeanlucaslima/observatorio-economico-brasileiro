package observatorio.connectors

import java.io.ByteArrayInputStream
import java.io.IOException
import java.math.BigDecimal
import java.math.MathContext
import java.net.URI
import java.time.Duration
import java.time.YearMonth
import java.util.zip.ZipInputStream
import observatorio.knowledge.ArtifactPointer
import observatorio.knowledge.Dataset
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

/** The licence is not stated on the publication's page. The catalogue's ODbL is stated for its own files, not for this workbook. */
internal val RMD = Dataset(
    "stn-rmd", "RMD", "Relatório Mensal da Dívida Pública Federal", STN.id,
    "https://www.tesourotransparente.gov.br/publicacoes/relatorio-mensal-da-divida-rmd",
)

/** A ZIP with one workbook, attached to each month's report. Every edition has an address of its own and the whole history. */
internal val RMD_PUBLICATION = Distribution("stn-rmd-publication", RMD.id, "Workbook of annexes attached to the monthly debt report", RMD.url)

/** The workbook stores shares as fractions, such as 0.21 for 21%, and they are kept so. */
internal val FRACTION_OF_TOTAL = MeasurementUnit("fraction-of-total", "Fraction of the total", "of total")
internal val YEARS = MeasurementUnit("years", "Years", "years")

/** How a sheet arranges its months. */
internal enum class RmdLayout {
    /** One row per month. Each heading has two columns: the amount, and beside it the share of the total. */
    ROWS,

    /** One column per month. */
    COLUMNS,

    /** Three columns per month, of which the last is the average cost. */
    COST_COLUMNS,
}

/**
 * One line of a table, wherever it runs. [block] is the heading above it, as the same [label] appears under several.
 * [share] takes the share of the total instead of the amount. Nothing before [from] is read.
 */
internal class RmdLine(
    val table: RmdTable, val slug: String, val block: String, val label: String, val title: String, val from: YearMonth, val share: Boolean,
) {
    val seriesId = "stn-rmd-${table.sheet}-$slug"
    val unit = if (share) FRACTION_OF_TOTAL else table.unit
}

/**
 * One annex. [title] and [stated] (the unit) are as the sheet writes them, with single spaces. [starts] gives the first month
 * of each block, or of the table under the empty name. [unread] are lines we know and leave out, by block.
 */
internal class RmdTable(
    val sheet: String, val title: String, val stated: String, val unit: MeasurementUnit, val layout: RmdLayout, val about: String,
    val starts: Map<String, YearMonth>, val unread: Map<String, Set<String>> = emptyMap(),
    /** The sheet has months before the start, calculated by another method. */
    val hasOlderMethod: Boolean = false,
    lines: RmdTable.() -> List<RmdLine>,
) {
    val lines = lines(this)

    fun line(slug: String, block: String, label: String, title: String, from: YearMonth = starts[block] ?: starts.getValue(""), share: Boolean = false) =
        RmdLine(this, slug, block, label, title, from, share)

    /** The amount and its share of the total. */
    fun both(slug: String, block: String, label: String, amount: String, share: String, from: YearMonth = starts[block] ?: starts.getValue("")) =
        listOf(line(slug, block, label, amount, from), line("$slug-share", block, label, share, from, share = true))
}

private fun month(year: Int, month: Int) = YearMonth.of(year, month)

private const val TOTAL = "Total"
private const val BILLIONS = "(R\$ Bilhões)"
private const val IN_YEARS = "(Anos)"
private const val PER_YEAR = "(% a.a.)"

private fun composition(sheet: String, title: String, debt: String, starts: YearMonth, about: String) = RmdTable(
    sheet, title, BILLIONS, BRL_BILLION, RmdLayout.ROWS, about, mapOf("" to starts), mapOf("" to setOf("Demais", TOTAL)),
) {
    listOf(
        Triple("fixed-rate", "Prefixado", "at a fixed rate"), Triple("inflation-linked", "Índice Preços", "linked to price indices"),
        Triple("floating-rate", "Taxa Flutuante", "at a floating rate (mostly the Selic)"), Triple("exchange-rate-linked", "Câmbio", "linked to exchange rates"),
    ).flatMap { (slug, label, what) -> both(slug, "", label, "$debt: stock $what", "$debt: share $what") }
}

private val HOLDERS = RmdTable(
    "2.7", "ANEXO 2.7- DETENTORES DOS TÍTULOS PÚBLICOS FEDERAL - DPMFi", BILLIONS, BRL_BILLION, RmdLayout.ROWS,
    "Domestic federal securities debt held by the public, by holder group. Groups were redefined between December 2010 and February 2011, and credit cooperatives moved from other holders to financial institutions in September 2025",
    mapOf("" to month(2007, 1)), mapOf("" to setOf(TOTAL)),
) {
    listOf(
        Triple("financial-institutions", "Instituições Financeiras", "financial institutions"), Triple("investment-funds", "Fundos de Investimento", "investment funds"),
        Triple("pension-funds", "Previdência", "pension funds (open, closed and civil servants' schemes)"), Triple("non-residents", "Não-residentes", "non-residents"),
        Triple("tesouro-direto", "Tesouro Direto", "individuals through Tesouro Direto"), Triple("government", "Governo", "government funds (such as FAT and FGTS)"),
        Triple("insurers", "Seguradoras", "insurers and reinsurers"), Triple("others", "Outros", "other holders"),
    ).flatMap { (slug, label, who) ->
        // A note says the government group exists only from January 2011, but the table has it from December 2010. The zeros before that are not amounts.
        both(slug, "", label, "DPMFi: stock held by $who", "DPMFi: share held by $who", if (slug == "government") month(2010, 12) else month(2007, 1))
    }
}

private val MATURITIES = RmdTable(
    "3.1", "ANEXO 3.1 - VENCIMENTOS DA DPF", BILLIONS, BRL_BILLION, RmdLayout.ROWS, "Debt held by the public by time to maturity",
    mapOf("DPF" to month(2006, 1), "DPMFi" to month(1999, 12), "DPFe" to month(2006, 1)),
    mapOf("DPF" to setOf(TOTAL), "DPMFi" to setOf(TOTAL), "DPFe" to setOf(TOTAL, "Até 12 meses", "De 1 a 2 anos", "De 2 a 3 anos", "De 3 a 4 anos", "De 4 a 5 anos", "Acima de 5 anos")),
) {
    // The months before November 2006 are written `N/D` for the DPF.
    listOf("DPF" to month(2006, 11), "DPMFi" to month(1999, 12)).flatMap { (debt, from) ->
        val key = debt.lowercase()
        both("$key-within-12-months", debt, "Até 12 meses", "$debt: stock maturing within 12 months", "$debt: share maturing within 12 months", from) + listOf(
            Triple("1-to-2-years", "De 1 a 2 anos", "in 1 to 2 years"), Triple("2-to-3-years", "De 2 a 3 anos", "in 2 to 3 years"),
            Triple("3-to-4-years", "De 3 a 4 anos", "in 3 to 4 years"), Triple("4-to-5-years", "De 4 a 5 anos", "in 4 to 5 years"),
            Triple("over-5-years", "Acima de 5 anos", "in more than 5 years"),
        ).map { (slug, label, term) -> line("$key-$slug-share", debt, label, "$debt: share maturing $term", from, share = true) }
    }
}

private val EXTERNAL_DETAIL = setOf(
    "Dívida Mobiliária", "Global USD", "Euro", "Euros", "Global BRL", "Reestruturada", "Demais", "Dívida Contratual", "Organismos Multilaterais",
    "Credores Privados/ Ag. Gov.", "Clube de Paris",
)

/** Annex 3.7 gives the average term by security instead. It is not read. */
private val AVERAGE_TERM = RmdTable(
    "3.8", "ANEXO 3.8 - PRAZO MÉDIO DA DPF, POR INDEXADOR", IN_YEARS, YEARS, RmdLayout.COLUMNS, "Average term (prazo médio) of the debt held by the public",
    mapOf("" to month(1999, 12)), mapOf("DPMFi" to setOf("Demais"), "DPFe" to EXTERNAL_DETAIL),
) {
    listOf(
        // The totals have December 2005, then nothing until November 2006.
        line("dpf", "DPF", "DPF", "DPF: average term, years", month(2005, 12)), line("dpmfi", "DPMFi", "DPMFi", "DPMFi: average term, years"),
        line("dpmfi-fixed-rate", "DPMFi", "Prefixados", "DPMFi at a fixed rate: average term, years"),
        line("dpmfi-inflation-linked", "DPMFi", "Índice de Preços", "DPMFi linked to price indices: average term, years"),
        line("dpmfi-floating-rate", "DPMFi", "Taxa Flutuante", "DPMFi at a floating rate: average term, years"),
        line("dpmfi-exchange-rate-linked", "DPMFi", "Câmbio", "DPMFi linked to exchange rates: average term, years"),
        line("dpfe", "DPFe", "DPFe", "DPFe: average term, years", month(2005, 12)),
    )
}

private val AVERAGE_LIFE = RmdTable(
    "3.10", "ANEXO 3.10 - VIDA MÉDIA DA DPF", IN_YEARS, YEARS, RmdLayout.COLUMNS,
    "Average life (vida média: weighted average time to maturity) of the debt held by the public, by the method in use since January 2014",
    mapOf("" to month(2014, 1)), mapOf("DPMFi" to setOf("Prefixado", "Índice de Preços", "Taxa Flutuante", "Câmbio", "Demais"), "DPFe" to EXTERNAL_DETAIL), hasOlderMethod = true,
) { listOf("DPF", "DPMFi", "DPFe").map { line(it.lowercase(), it, it, "$it: average life, years") } }

private val AVERAGE_COST = RmdTable(
    "4.2", "ANEXO 4.2 - CUSTO MÉDIO DA DPF, ACUMULADO NOS ÚLTIMOS 12 MESES", PER_YEAR, Units.percentPerYear, RmdLayout.COLUMNS,
    "Average cost of the outstanding debt held by the public, accumulated over 12 months",
    mapOf("" to month(2005, 12)), mapOf("DPMFi" to setOf("NTN-B1", "NTN-C", "NTN - D", "Dívida Securitizada", "TDA", "Demais"), "DPFe" to EXTERNAL_DETAIL),
) {
    listOf("DPF", "DPMFi", "DPFe").map { line(it.lowercase(), it, it, "$it: average cost accumulated over 12 months") } +
        listOf("LFT", "LTN", "NTN-B", "NTN-F").map { line("dpmfi-${it.lowercase()}", "DPMFi", it, "DPMFi, $it: average cost accumulated over 12 months") }
}

private val COST_OF_ISSUES = RmdTable(
    "4.3", "ANEXO 4.3 - CUSTO MÉDIO DAS EMISSÕES EM OFERTA PÚBLICA DA DPMFi NOS ÚLTIMOS 12 MESES", PER_YEAR, Units.percentPerYear, RmdLayout.COST_COLUMNS,
    "Average cost of securities issued in public offerings over the last 12 months, by the method in use since January 2021", mapOf("" to month(2021, 1)), hasOlderMethod = true,
) {
    listOf(line("dpmfi", "DPMFi", "DPMFi", "DPMFi: average cost of public offerings in the last 12 months")) + listOf("LTN", "NTN-F", "NTN-B", "NTN-B1", "LFT").map {
        line("dpmfi-${it.lowercase()}", "DPMFi", it, "DPMFi, $it: average cost of public offerings in the last 12 months", if (it == "NTN-B1") month(2023, 12) else month(2021, 1))
    }
}

internal val RMD_TABLES = listOf(
    composition("2.4", "ANEXO 2.4 - COMPOSIÇÃO DA DPF", "DPF", month(2000, 12), "Federal public debt held by the public, domestic and external, by what its return is linked to"),
    composition("2.5", "ANEXO 2.5 - COMPOSIÇÃO DA DPMFi", "DPMFi", month(1999, 12), "Domestic federal securities debt held by the public, by what its return is linked to"),
    HOLDERS, MATURITIES, AVERAGE_TERM, AVERAGE_LIFE, AVERAGE_COST, COST_OF_ISSUES,
)

/** Composition, holders, maturity and cost of the federal public debt. Its stock by security is read from the catalogue by [treasuryDebt]. */
internal fun treasuryDebtReport(page: String = RMD.url!!): PortfolioPart {
    val lines = RMD_TABLES.flatMap { it.lines }
    // The October report's workbook was saved on 26 November. The bounds are our estimate, not a published rule.
    val descriptors = lines.map {
        SeriesDescriptor(
            it.seriesId, RMD_PUBLICATION.id, EveryMonths.MONTHLY, AfterPeriodEnds(Duration.ofDays(25), Duration.ofDays(60), KNOWLEDGE_ZONE),
            HistoricalCoverage(it.from.atDay(1)), RevisionPolicy(RevisionScope.Everything, Duration.ofDays(30)), Duration.ofHours(12),
        )
    }
    fun indicator(line: RmdLine) = "federal-debt-rmd-${line.table.sheet}-${line.slug}"
    return PortfolioPart(
        datasets = listOf(RMD),
        distributions = listOf(RMD_PUBLICATION),
        indicators = lines.map {
            Indicator(
                indicator(it), indicator(it).uppercase().replace('-', '_').replace('.', '_'), listOf(it.block, it.label).filter(String::isNotEmpty).distinct().joinToString(": "), STN.id,
                "${it.title}. ${it.table.about} (annex ${it.table.sheet} of the monthly debt report)",
            )
        },
        series = lines.map {
            Series(it.seriesId, "${it.table.sheet}-${it.slug}", it.title, indicator(it), RMD.id, Frequency.MONTHLY, Transformation.NONE, it.unit, BRAZIL + FEDERAL_GOVERNMENT_DEBT)
        },
        services = listOf(RmdService(RMD, RMD_PUBLICATION, descriptors, RMD_TABLES, URI(page))),
    )
}

/**
 * The annexes of the National Treasury's monthly debt report, a workbook inside a ZIP.
 *
 * - The publication's page redirects to the latest report, which links the ZIP. Its address changes with every edition,
 *   so the page is asked first and the ZIP is a follow-up.
 * - Each edition holds the whole history and restates recent months, so every reading covers everything.
 * - Each annex is judged on its own: one that is not laid out as expected is left out whole, and the others are read.
 * - Values are kept exactly as stored. An empty cell and `N/D` are no value, never zero.
 */
internal class RmdService(
    dataset: Dataset,
    private val distribution: Distribution,
    series: List<SeriesDescriptor>,
    private val tables: List<RmdTable>,
    private val page: URI,
) : SourceService {
    override val interpreter = Interpreter("stn-rmd", "1")
    override val datasets = listOf(DatasetDescriptor(dataset, listOf(DistributionDescriptor(distribution)), series))
    private val ids = series.map { it.seriesId }

    init {
        require(tables.flatMap { table -> table.lines.map { it.seriesId } }.toSet() == ids.toSet()) { "Each series needs its line" }
    }

    /** One group whatever is asked: the workbook cannot be had in parts. */
    override fun plan(need: SyncNeed) = listOf(RequestGroup(ids, need.from, need.to, listOf(SourceRequest(distribution.id, page))))

    override fun followUps(artifact: Artifact): List<SourceRequest> {
        if (isZip(artifact)) return emptyList()
        return links(artifact.text()).singleOrNull()?.let { listOf(SourceRequest(distribution.id, URI(it))) }.orEmpty()
    }

    override fun interpret(artifacts: List<Artifact>): Interpretation {
        val artifact = artifacts.singleOrNull(::isZip) ?: return artifacts.first().let { page ->
            val found = if (isZip(page)) "several" else "${links(page.text()).size} links to one"
            Interpretation(emptyList(), emptyList(), listOf(problem("stn-rmd.attachment", page, "Expected one ZIP of annexes, found $found")))
        }
        val book = try {
            Xlsx.read(onlyWorkbook(artifact.bytes))
        } catch (e: UnreadableWorkbook) {
            return Interpretation(emptyList(), emptyList(), listOf(problem("stn-rmd.layout", artifact, "Not a ZIP with one readable workbook: ${e.message}")))
        }
        val parts = tables.map { table ->
            try {
                read(table, book, artifact)
            } catch (e: OtherLayout) {
                Interpretation(emptyList(), emptyList(), table.lines.map { problem("stn-rmd.layout", artifact, "Annex ${table.sheet}: ${e.message}", table.sheet, it.seriesId) })
            }
        }
        return Interpretation(parts.flatMap { it.candidates }, parts.flatMap { it.covers }, parts.flatMap { it.problems })
    }

    private fun read(table: RmdTable, book: Workbook, artifact: Artifact): Interpretation {
        val sheet = book.sheet(table.sheet) ?: refuse("no such sheet")
        val title = (sheet[2, 1] as? Cell.Text)?.value?.clean()
        val units = sheet.row(3)?.cells.orEmpty().filterIsInstance<Cell.Text>().map { it.value.clean() }.filter(String::isNotEmpty)
        if (title != table.title || units != listOf(table.stated)) refuse("not '${table.title}' in '${table.stated}', but '$title' in $units")
        val grid = if (table.layout == RmdLayout.ROWS) rows(table, sheet, book) else columns(table, sheet)

        val problems = mutableListOf<Finding>()
        val candidates = mutableListOf<ObservationCandidate>()
        val covers = mutableListOf<StatedCoverage>()
        for (line in table.lines) {
            val cells = grid.singleOrNull { it.block == line.block && it.label == line.label }
            if (cells == null) {
                problems += problem("stn-rmd.line", artifact, "Annex ${table.sheet} has no line '${line.label}' under '${line.block}', or more than one", table.sheet, line.seriesId)
                continue
            }
            val read = sortedSetOf<YearMonth>()
            for ((month, cell) in if (line.share) cells.shares else cells.amounts) {
                if (month < line.from || cell.isNoValue()) continue
                val locator = "${table.sheet}!${cell.ref}"
                if (cell !is Cell.Number) {
                    problems += problem("stn-rmd.value", artifact, "Not a number: $cell", locator, line.seriesId, month.atDay(1))
                    continue
                }
                read += month
                candidates += ObservationCandidate(
                    line.seriesId, ReferencePeriod.month(month), cell.value, ValueKind.OBSERVED, listOf(Evidence(artifact.retrieval.id, EvidenceClaim.OBSERVATION_VALUE, locator)),
                )
            }
            if (read.isNotEmpty()) covers += StatedCoverage(line.seriesId, read.first().atDay(1), read.last().atDay(1))
        }

        fun note(rule: String, dimension: QualityDimension, message: String) {
            problems += Finding("stn-rmd.$rule", dimension, Severity.WARNING, artifact.retrieval.datasetId, "Annex ${table.sheet}: $message", evidence = listOf(ArtifactPointer(artifact.retrieval.id, table.sheet)))
        }
        // A line we do not know is news about the table, and never a reason to guess.
        val known = table.lines.map { it.block to it.label }.toSet() + table.unread.flatMap { (block, labels) -> labels.map { block to it } }
        grid.filter { (it.block to it.label) !in known }.forEach { note("unknown-line", QualityDimension.COMPLETENESS, "a line this parser does not read: '${it.label}' under '${it.block}'") }
        if (table.layout == RmdLayout.ROWS) {
            grid.groupBy { it.block }.forEach { (block, lines) ->
                val (sums, shares) = disagreements(lines)
                fun List<YearMonth>.shown() = "in $size months, the last ${last()}"
                if (sums.isNotEmpty()) note("sum", QualityDimension.CONSISTENCY, "the amounts${block.named()} do not add up to the total ${sums.shown()}")
                if (shares.isNotEmpty()) note("share", QualityDimension.CONSISTENCY, "a share${block.named()} is not its amount over the total ${shares.shown()}")
            }
        }
        return Interpretation(candidates, covers, problems)
    }

    /** The cells of one line by month. Only tables with one row per month have [shares]. */
    private class Line(val block: String, val label: String) {
        val amounts = sortedMapOf<YearMonth, Cell>()
        val shares = sortedMapOf<YearMonth, Cell>()
    }

    private fun rows(table: RmdTable, sheet: Sheet, book: Workbook): List<Line> {
        val lines = mutableListOf<Line>()
        val months = mutableMapOf<String, MutableList<YearMonth>>()
        var block = ""
        var headings = emptyMap<Int, Line>()
        for (row in sheet.rows.filter { it.index > UNIT_ROW }) {
            val first = row[1]
            val text = (first as? Cell.Text)?.value?.clean()
            if (text == "Mês") {
                headings = row.cells.filter { it.column > 1 && !it.isNoValue() }.associate { cell ->
                    if (cell !is Cell.Text || cell.column % 2 != 0) refuse("${cell.ref} is not a heading over an amount and its share")
                    cell.column to Line(block, cell.value.clean())
                }
                if (months.put(block, mutableListOf()) != null) refuse("row ${row.index} starts '$block' again")
                lines += headings.values
                continue
            }
            if (text != null && text in table.starts) {
                block = text
                headings = emptyMap()
                continue
            }
            val values = row.cells.filter { it.column > 1 && !it.isBlank() }
            if (values.isEmpty()) continue
            val month = when (first) {
                is Cell.Number -> book.date(first.value)?.takeIf { it.dayOfMonth == 1 || it.dayOfMonth == it.lengthOfMonth() }?.let(YearMonth::from)
                is Cell.Text -> text?.let(::monthOf)
                else -> null
            } ?: refuse("row ${row.index} has values, but no month")
            val run = months[block] ?: refuse("row ${row.index} has values, but no headings")
            run += month
            for (cell in values) {
                val amount = headings[cell.column]
                when {
                    amount != null -> amount.amounts[month] = cell
                    else -> (headings[cell.column - 1] ?: refuse("${cell.ref} is under no heading")).shares[month] = cell
                }
            }
        }
        if (months.keys != table.starts.keys) refuse("expected the blocks ${table.starts.keys}, found ${months.keys}")
        months.forEach { (name, run) -> checkRun(run, table.starts.getValue(name)) }
        // Nothing in the sheet says what the second columns are, but the arithmetic does.
        lines.groupBy { it.block }.forEach { (name, of) ->
            if (disagreements(of).second.size * 2 > months.getValue(name).size) refuse("the columns beside the amounts${name.named()} are not shares of the total")
        }
        return lines
    }

    private fun columns(table: RmdTable, sheet: Sheet): List<Line> {
        val start = table.starts.getValue("")
        val header = sheet.row(HEADER_ROW)?.cells.orEmpty().filter { it.column > 1 && !it.isBlank() }
        val cost = table.layout == RmdLayout.COST_COLUMNS
        fun month(cell: Cell) = (cell as? Cell.Text)?.value?.clean()?.let(::monthOf)
        // Months of an older method, if any, are to the left. They are written in other ways and not read.
        val from = header.indexOfFirst { month(it) == start }
        if (from < 0 || (from > 0 && !table.hasOlderMethod)) refuse("row $HEADER_ROW does not start in $start")
        val run = header.drop(from).map { cell -> cell.column to (month(cell) ?: refuse("${cell.ref} is not a month")) }
        checkRun(run.map { it.second }, start)
        val step = if (cost) COST_HEADINGS.size else 1
        if (run.zipWithNext().any { (a, b) -> a.first + step != b.first }) refuse("the months of row $HEADER_ROW are not side by side")
        if (cost) {
            val found = sheet.row(HEADER_ROW + 1)?.cells.orEmpty().filter { it.column >= run.first().first && !it.isBlank() }.map { it.column to (it as? Cell.Text)?.value?.clean() }
            if (found != run.flatMap { (column, _) -> COST_HEADINGS.mapIndexed { i, heading -> column + i to heading } }) refuse("row ${HEADER_ROW + 1} is not $COST_HEADINGS for every month")
        }
        val months = run.associate { (column, month) -> column + step - 1 to month }

        val lines = mutableListOf<Line>()
        var block = ""
        for (row in sheet.rows.filter { it.index > if (cost) HEADER_ROW + 1 else HEADER_ROW }) {
            val values = row.cells.filter { it.column > 1 && !it.isBlank() }
            val label = (row[1] as? Cell.Text)?.value?.clean().orEmpty()
            if (label in BLOCKS) block = label
            if (values.isEmpty()) continue
            if (label.isEmpty()) refuse("row ${row.index} has values, but no label")
            values.find { it.column > months.keys.max() }?.let { refuse("${it.ref} is outside the months of row $HEADER_ROW") }
            lines += Line(block, label).also { line -> values.forEach { cell -> months[cell.column]?.let { line.amounts[it] = cell } } }
        }
        return lines
    }

    private fun checkRun(months: List<YearMonth>, start: YearMonth) {
        if (months.firstOrNull() != start || months.zipWithNext().any { (a, b) -> a.plusMonths(1) != b }) refuse("the months are not an unbroken run from $start")
    }

    /** The months in which the amounts do not add up to the total, and those in which a share is not its amount over the total. */
    private fun disagreements(lines: List<Line>): Pair<List<YearMonth>, List<YearMonth>> {
        val total = lines.singleOrNull { it.label == TOTAL } ?: refuse("no single '$TOTAL'")
        val parts = lines - total
        fun Map<YearMonth, Cell>.number(month: YearMonth) = (this[month] as? Cell.Number)?.value
        val totals = total.amounts.keys.mapNotNull { month -> total.amounts.number(month)?.takeIf { it.signum() > 0 }?.let { month to it } }
        val sums = totals.filter { (month, whole) -> (parts.sumOf { it.amounts.number(month) ?: BigDecimal.ZERO } - whole).abs() > whole.multiply(TOLERANCE) }
        val shares = totals.filter { (month, whole) ->
            parts.any { part ->
                val amount = part.amounts.number(month)
                val share = part.shares.number(month)
                (amount != null || share != null) && (amount == null || share == null || (amount.divide(whole, MathContext.DECIMAL64) - share).abs() > TOLERANCE)
            }
        }
        return sums.map { it.first } to shares.map { it.first }
    }

    private class OtherLayout(message: String) : IllegalArgumentException(message)

    private companion object {
        const val UNIT_ROW = 3
        const val HEADER_ROW = 5
        const val MAX_ENTRIES = 8
        const val MAX_ENTRY_BYTES = 32 shl 20
        val BLOCKS = setOf("DPF", "DPMFi", "DPFe")
        val COST_HEADINGS = listOf("Taxa média", "Variação do Indexador", "CME")
        /** Some early months are rounded, by up to 0.00012 of the total. */
        val TOLERANCE = BigDecimal("0.001")
        val MONTHS = listOf("jan", "fev", "mar", "abr", "mai", "jun", "jul", "ago", "set", "out", "nov", "dez")
        val MONTH = Regex("""([A-Za-z]{3})/(\d{2})\*?""")

        /** Each attachment is linked twice, both times with its file name as the title. */
        val ATTACHMENT = Regex("""<a\b[^>]*href="(https://thot-arquivos\.tesouro\.gov\.br/publicacao-anexo/\d+)"[^>]*title="([^"]*)"""", RegexOption.IGNORE_CASE)
        val ANNEXES = Regex("""Anexo\b.*\.zip""", RegexOption.IGNORE_CASE)

        fun refuse(message: String): Nothing = throw OtherLayout(message)

        fun links(html: String) = ATTACHMENT.findAll(html).filter { ANNEXES.matches(it.groupValues[2].trim()) }.map { it.groupValues[1] }.distinct().toList()

        fun isZip(artifact: Artifact) = artifact.bytes.size > 4 && artifact.bytes[0] == 'P'.code.toByte() && artifact.bytes[1] == 'K'.code.toByte()

        /** The one `.xlsx` in the ZIP. The download may be anything, so what comes out is counted, whatever the ZIP claims. */
        fun onlyWorkbook(bytes: ByteArray): ByteArray {
            fun unusable(message: String): Nothing = throw UnreadableWorkbook(message)
            val found = mutableListOf<ByteArray>()
            var entries = 0
            try {
                // Names not marked as UTF-8 may be in an old code page (`Março`), which would fail as UTF-8. Only their ends matter here.
                ZipInputStream(ByteArrayInputStream(bytes), Charsets.ISO_8859_1).use { zip ->
                    while (true) {
                        val entry = zip.nextEntry ?: break
                        if (++entries > MAX_ENTRIES) unusable("more than $MAX_ENTRIES files in the ZIP")
                        val content = zip.readNBytes(MAX_ENTRY_BYTES)
                        if (zip.read() >= 0) unusable("a file unzips to more than $MAX_ENTRY_BYTES bytes")
                        if (entry.name.endsWith(".xlsx", ignoreCase = true)) found += content
                    }
                }
            } catch (e: IOException) {
                throw UnreadableWorkbook("a damaged ZIP: ${e.message}", e)
            }
            return found.singleOrNull() ?: unusable("${found.size} workbooks in the ZIP")
        }

        /** `Out/26` is October 2026, and `mar/18*` a restated March 2018. The unbroken run settles the century. */
        fun monthOf(text: String): YearMonth? {
            val (name, year) = MONTH.matchEntire(text)?.destructured ?: return null
            val number = MONTHS.indexOf(name.lowercase()).takeIf { it >= 0 } ?: return null
            return YearMonth.of(year.toInt().let { if (it >= 90) 1900 + it else 2000 + it }, number + 1)
        }

        fun Cell.isBlank() = this is Cell.Text && value.isBlank()

        /** `N/D` is how these tables write "not available". */
        fun Cell.isNoValue() = isBlank() || this is Cell.Text && value.trim() == "N/D"

        fun String.named() = if (isEmpty()) "" else " of the $this"

        /** With single spaces and without a footnote's number, such as in `Previdência 3`. */
        fun String.clean() = replace(Regex("""\s+"""), " ").trim().replace(Regex(""" \d$"""), "")
    }
}
