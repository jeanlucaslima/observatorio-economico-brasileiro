package observatorio.connectors

import java.math.BigDecimal
import java.net.URI
import java.net.URISyntaxException
import java.time.Duration
import java.time.YearMonth
import observatorio.knowledge.ArtifactPointer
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
import observatorio.knowledge.QualityDimension
import observatorio.knowledge.ReferencePeriod
import observatorio.knowledge.Series
import observatorio.knowledge.Severity
import observatorio.knowledge.Source
import observatorio.knowledge.Transformation
import observatorio.knowledge.ValueKind
import observatorio.knowledge.knowledgeDate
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

private const val CONFAZ_PAGES = "https://www.confaz.fazenda.gov.br/boletim-arrecadacao"

private val CONFAZ = Source("confaz", "CONFAZ", "Conselho Nacional de Política Fazendária", "https://www.confaz.fazenda.gov.br")

/** The licence is the one its dados.gov.br entry states. That entry links the workbook by CNAE only. */
private val STATE_TAXES = Dataset(
    "confaz-state-taxes", "BOLETIM_TRIBUTOS_ESTADUAIS", "Boletim de Arrecadação dos Tributos Estaduais", CONFAZ.id,
    "https://dados.gov.br/dados/conjuntos-dados/boletim-de-arrecadacao-dos-tributos-estaduais", "CC BY",
)

private val REAIS = MeasurementUnit("brl", "Reais", "R$")

/** What a column belongs to. A state that sent nothing for one of the first two has zeros in all of its columns. */
internal enum class TaxBlock { ICMS, OTHER_TAXES, ICMS_BREAKDOWN, EVERYTHING }

/**
 * A column read as a series for each state. [label] is the column's heading, or its start.
 *
 * [mayBeZero] says a state may truly collect nothing in a month. In any other line a zero stands for something left out,
 * such as the ICMS on electricity of a state that does not tell it apart, so it is not taken for a value.
 */
internal class TaxLine(val slug: String, val label: String, val title: String, val block: TaxBlock, val about: String, val mayBeZero: Boolean = false)

/** One of the two workbooks. [icmsParts] and [otherParts] are the columns that make up each total, by heading. */
internal class TaxTable(
    val slug: String, val page: String, val what: String, val title: String, val from: YearMonth, val through: YearMonth?, val binary: Boolean,
    val icms: String, val otherTaxes: String, val everything: String, val icmsParts: List<String>, val otherParts: List<String>, val lines: List<TaxLine>,
) {
    val distributionId = "confaz-state-taxes-by-$slug"

    fun indicatorId(line: TaxLine) = "confaz-state-tax-$slug-${line.slug}"

    fun seriesId(line: TaxLine, state: String) = "confaz-$slug-${line.slug}-uf$state"
}

private const val IPVA = "Tax on motor vehicles (IPVA)"
private const val ITCD = "Tax on inheritances and gifts (ITCD, also ITCMD)"

private fun section(letter: String, slug: String, title: String, mayBeZero: Boolean = false) = TaxLine(
    "icms-$slug", "Seção: $letter - ", "ICMS from $title", TaxBlock.ICMS_BREAKDOWN, "ICMS by the taxpayer's main activity: section $letter of the CNAE", mayBeZero,
)

/**
 * The classification of Convênio ICMS 98/96.
 *
 * In the file every number is one column to the left of its heading. A column `id_usuario` lost its numbers and kept its
 * heading. This is certain: only so do the parts give the totals, and only so are the figures those that CONFAZ's old
 * query pages showed (São Paulo, December 1998, ICMS: R$ 1,940,123 thousand). See [ConfazService.shifted].
 */
internal val TAXES_BY_SECTOR = TaxTable(
    "sector", "setor-economico", "by economic sector (Convênio ICMS 98/96)", "by sector, 1997 to 2023", YearMonth.of(1997, 1), YearMonth.of(2023, 12), binary = true,
    icms = "va_icms_total", otherTaxes = "va_outros_tributos_total", everything = "va_receita_tributaria_total",
    icmsParts = listOf("primario", "secundario", "terciario", "energia", "combustiveis", "divida_ativa", "outras").map { "va_icms_$it" },
    otherParts = listOf("ipva", "itcd", "taxas", "outros").map { "va_outros_tributos_$it" },
    lines = listOf(
        TaxLine("total", "va_receita_tributaria_total", "All state taxes", TaxBlock.EVERYTHING, "ICMS and all other state taxes and fees"),
        TaxLine("icms", "va_icms_total", "ICMS", TaxBlock.ICMS, "Tax on goods, transport and communication, by all sectors, with active debt and others"),
        TaxLine("ipva", "va_outros_tributos_ipva", "IPVA", TaxBlock.OTHER_TAXES, IPVA),
        TaxLine("itcd", "va_outros_tributos_itcd", "ITCD", TaxBlock.OTHER_TAXES, ITCD, mayBeZero = true),
        TaxLine("other-taxes", "va_outros_tributos_total", "State taxes other than ICMS", TaxBlock.OTHER_TAXES, "IPVA, ITCD, fees and others"),
        TaxLine("icms-primary", "va_icms_primario", "ICMS from the primary sector", TaxBlock.ICMS_BREAKDOWN, "ICMS of the primary sector", mayBeZero = true),
        TaxLine("icms-secondary", "va_icms_secundario", "ICMS from the secondary sector", TaxBlock.ICMS_BREAKDOWN, "ICMS of the secondary sector, without electricity and fuels"),
        TaxLine("icms-tertiary", "va_icms_terciario", "ICMS from the tertiary sector", TaxBlock.ICMS_BREAKDOWN, "ICMS of the tertiary sector, without electricity and fuels"),
        TaxLine("icms-energy", "va_icms_energia", "ICMS from electricity", TaxBlock.ICMS_BREAKDOWN, "ICMS on electricity, stated apart from the sectors"),
        TaxLine("icms-fuels", "va_icms_combustiveis", "ICMS from fuels", TaxBlock.ICMS_BREAKDOWN, "ICMS on fuels, stated apart from the sectors"),
    ),
)

/** The classification of Convênio ICMS 205/2023. Sections with under 2% of the ICMS are only used to check the total. */
internal val TAXES_BY_CNAE = TaxTable(
    "cnae", "cnae", "by CNAE activity (Convênio ICMS 205/2023)", "by CNAE, from 2024", YearMonth.of(2024, 1), null, binary = false,
    icms = "TOTAL DO ICMS TOTAL DA SEÇÃO", otherTaxes = "TOTAL DA ARRECADAÇÃO DE OUTROS TRIBUTOS", everything = "TOTAL DA ARRECADAÇÃO ICMS + OUTROS TRIBUTOS",
    icmsParts = (('A'..'U').map { "$it" } + "ZZ").map { "Seção: $it - " },
    otherParts = listOf("IPVA - ", "ITCMD - ", "TAXA - ", "ORTB - "),
    lines = listOf(
        TaxLine("total", "TOTAL DA ARRECADAÇÃO ICMS + OUTROS TRIBUTOS", "All state taxes", TaxBlock.EVERYTHING, "ICMS and all other state taxes and fees. Active debt has columns of its own, which this total does not add"),
        TaxLine("icms", "TOTAL DO ICMS TOTAL DA SEÇÃO", "ICMS", TaxBlock.ICMS, "Tax on goods, transport and communication, of all activities. Active debt has a column of its own, which this total does not add"),
        TaxLine("ipva", "IPVA - ", "IPVA", TaxBlock.OTHER_TAXES, IPVA),
        TaxLine("itcd", "ITCMD - ", "ITCD", TaxBlock.OTHER_TAXES, ITCD, mayBeZero = true),
        TaxLine("other-taxes", "TOTAL DA ARRECADAÇÃO DE OUTROS TRIBUTOS", "State taxes other than ICMS", TaxBlock.OTHER_TAXES, "IPVA, ITCD, fees and others"),
        section("A", "agriculture", "agriculture, livestock, forestry and fishing"),
        section("B", "extractive", "extractive industries"),
        section("C", "manufacturing", "manufacturing, which includes oil refining"),
        section("D", "electricity-gas", "electricity and gas"),
        section("G", "trade", "trade and vehicle repair, which includes trade in fuels"),
        section("H", "transport", "transport, storage and mail"),
        section("J", "information-communication", "information and communication"),
        section("ZZ", "unidentified", "activities not identified", mayBeZero = true),
    ),
)

/**
 * What each state collected in each month, as the states tell CONFAZ, in two classifications that are never one series.
 *
 * Neither workbook states a national figure by month, and none is summed here.
 */
internal fun confaz(pages: String = CONFAZ_PAGES): PortfolioPart {
    val names = STATES.toMap()
    val books = listOf(TAXES_BY_SECTOR, TAXES_BY_CNAE).map { table ->
        val distribution = Distribution(table.distributionId, STATE_TAXES.id, "Workbook ${table.what}, linked by its page", "$pages/${table.page}")
        val series = table.lines.flatMap { line ->
            UF_CODES.map { (letters, code) ->
                Series(
                    table.seriesId(line, code), "${table.slug}/${line.label.trim()}/$letters", "${line.title} collected, ${names.getValue(code)} (${table.title})", table.indicatorId(line),
                    STATE_TAXES.id, Frequency.MONTHLY, Transformation.NONE, REAIS, listOf(Dimension.geography(GeographyScheme.STATE, code, names.getValue(code))),
                )
            }
        }
        // States send a month by the 20th of the next. The editions of 23 June and 3 September 2026 ended in May and July. The bounds are our estimate.
        val descriptors = series.map {
            SeriesDescriptor(
                it.id, distribution.id, EveryMonths.MONTHLY, AfterPeriodEnds(Duration.ofDays(20), Duration.ofDays(120), KNOWLEDGE_ZONE),
                HistoricalCoverage(table.from.atDay(1), table.through?.atDay(1)), RevisionPolicy(RevisionScope.Everything, Duration.ofDays(30)), Duration.ofHours(12),
            )
        }
        Triple(distribution, series, ConfazService(distribution, descriptors, table))
    }
    return PortfolioPart(
        sources = listOf(CONFAZ),
        datasets = listOf(STATE_TAXES),
        distributions = books.map { it.first },
        indicators = listOf(TAXES_BY_SECTOR, TAXES_BY_CNAE).flatMap { table ->
            table.lines.map {
                Indicator(
                    table.indicatorId(it), table.indicatorId(it).uppercase().replace('-', '_'), "${it.title}, ${table.title}", CONFAZ.id,
                    "${it.about}. Collected by the state in the month, at current prices, as the state told CONFAZ, ${table.what}. Not comparable with the other classification",
                )
            }
        },
        series = books.flatMap { it.second },
        services = books.map { it.third },
        // The workbook by sector has ended. The one by CNAE costs a page and a workbook, but the nightly run is at its limit of first requests.
        onRequest = true,
    )
}

/**
 * One of the two workbooks of the bulletin, found through the page that links it, as its name changes with every edition.
 *
 * - One row for each state and month. Rows are there for months a state has not reported, with zero in every column.
 *   Such a month has no value, and neither has a part of the ICMS that a state did not break down. See [TaxLine.mayBeZero].
 * - The first row holds sums of whole columns, over all states and months left visible by a filter. They are not read.
 * - A row stated twice is read once if both say the same. Otherwise the month is refused.
 * - Totals are read as stated and compared with their parts. A difference is a finding, and nothing is corrected.
 * - The edition of September 2026 on dados.gov.br has the columns of the ICMS total and of the overall total empty. They then have no value.
 */
internal class ConfazService(private val distribution: Distribution, series: List<SeriesDescriptor>, private val table: TaxTable) : SourceService {
    override val interpreter = Interpreter("confaz-state-taxes-${table.slug}", "1")
    override val datasets = listOf(DatasetDescriptor(STATE_TAXES, listOf(DistributionDescriptor(distribution)), series))
    private val seriesIds = series.map { it.seriesId }

    /** One group whatever is asked: the workbook cannot be had in parts. */
    override fun plan(need: SyncNeed) = listOf(RequestGroup(seriesIds, need.from, need.to, listOf(SourceRequest(distribution.id, URI(distribution.url)))))

    override fun followUps(artifact: Artifact): List<SourceRequest> =
        if (isBook(artifact)) emptyList() else links(artifact).singleOrNull()?.let { listOf(SourceRequest(distribution.id, it)) }.orEmpty()

    /** The page links its workbook twice. */
    private fun links(page: Artifact): List<URI> {
        val base = URI(page.retrieval.requestUrl)
        return LINK.findAll(page.text()).map { it.groupValues[1] }.filter { it.endsWith(if (table.binary) ".xls" else ".xlsx", ignoreCase = true) }.mapNotNull {
            try {
                base.resolve(URI(it))
            } catch (_: URISyntaxException) {
                null
            }
        }.filter { it.scheme == base.scheme && it.host == base.host }.distinct().toList()
    }

    private fun isBook(artifact: Artifact) =
        Xls.looksLike(artifact.bytes) || (artifact.bytes.size > 4 && artifact.bytes[0] == 'P'.code.toByte() && artifact.bytes[1] == 'K'.code.toByte())

    override fun interpret(artifacts: List<Artifact>): Interpretation {
        val file = artifacts.singleOrNull(::isBook)
            ?: return unusable("confaz.page", artifacts.first(), "Expected a page with a link to one workbook, found ${links(artifacts.first()).size} and none that answered with one")
        return try {
            read(file)
        } catch (e: IllegalArgumentException) {
            Interpretation(emptyList(), emptyList(), listOf(problem("confaz.layout", file, "Not the workbook we know: ${e.message}")))
        }
    }

    /** A state and month, with its [cells] by the heading they belong to. */
    private class Entry(val state: String, val month: YearMonth, val cells: Map<String, Cell?>) {
        val numbers = cells.mapValues { (it.value as? Cell.Number)?.value }

        /** Whether anything at all is stated in these columns. */
        fun states(columns: List<String>) = columns.any { numbers.getValue(it).let { value -> value != null && value.signum() != 0 } }

        fun sum(columns: List<String>): BigDecimal = columns.fold(BigDecimal.ZERO) { sum, column -> sum + (numbers.getValue(column) ?: BigDecimal.ZERO) }
    }

    /** What was noticed about a state in some months. One finding for all of them, or a report would be nothing but this. */
    private class Notes {
        private val found = linkedMapOf<Triple<String, QualityDimension, String>, MutableMap<YearMonth, String>>()

        fun add(rule: String, dimension: QualityDimension, series: String, month: YearMonth, detail: String = "") {
            found.getOrPut(Triple(rule, dimension, series)) { sortedMapOf() }[month] = detail
        }

        fun findings(message: (String) -> String, file: Artifact) = found.map { (key, months) ->
            val (rule, dimension, series) = key
            val shown = months.entries.take(MOST_SHOWN).joinToString { (month, detail) -> "$month$detail" } + if (months.size > MOST_SHOWN) ", … to ${months.keys.last()}" else ""
            Finding(
                "confaz.$rule", dimension, Severity.WARNING, file.retrieval.datasetId, "${message(rule)}. Months: ${months.size} ($shown)", series,
                evidence = listOf(ArtifactPointer(file.retrieval.id)),
            )
        }
    }

    private fun read(file: Artifact): Interpretation {
        val book = if (table.binary) Xls.read(file.bytes) else Xlsx.read(file.bytes)
        val sheet = requireNotNull(book.sheets.singleOrNull { tidy(it[HEADER_ROW, 3]) == "co_periodo" }) { "no single sheet with 'co_periodo' in C$HEADER_ROW" }
        val columns = columns(sheet)
        val problems = mutableListOf<Finding>()
        val entries = entries(sheet, columns, file, problems)
        if (table.binary) require(shifted(entries)) { "the numbers are not where the totals add up, one column left of their headings" }

        val notes = Notes()
        fun series(slug: String, state: String) = table.seriesId(table.lines.single { it.slug == slug }, state)
        val reporting = entries.filter { it.states(table.icmsParts) || it.states(table.otherParts) }.groupBy({ it.month }, { it.state }).mapValues { it.value.distinct().size }
        require(reporting.isNotEmpty()) { "no state has a value" }
        // Rows of months to come are no news, nor is a month that one state sends early.
        val latest = reporting.filterValues { it * 2 > reporting.values.max() }.keys.max()
        val candidates = mutableListOf<ObservationCandidate>()
        for ((key, same) in entries.groupBy { it.state to it.month }) {
            val (state, month) = key
            val entry = same.first()
            if (same.any { it.numbers != entry.numbers }) {
                table.lines.forEach { problems += problem("confaz.duplicate", file, "$month is stated twice, with other values", series = table.seriesId(it, state), period = month.atDay(1)) }
                continue
            }
            if (same.size > 1) notes.add("repeated-row", QualityDimension.UNIQUENESS, series("total", state), month)

            val breakdown = entry.states(table.icmsParts)
            val icms = breakdown || entry.states(listOf(table.icms))
            val others = entry.states(table.otherParts) || entry.states(listOf(table.otherTaxes))
            if (month <= latest) {
                if (!icms) notes.add("not-reported", QualityDimension.COMPLETENESS, series("icms", state), month)
                if (!others) notes.add("not-reported", QualityDimension.COMPLETENESS, series("other-taxes", state), month)
                if (icms && !breakdown) notes.add("no-breakdown", QualityDimension.COMPLETENESS, series("icms", state), month)
            }
            for (line in table.lines) {
                val reported = when (line.block) {
                    TaxBlock.ICMS -> icms
                    TaxBlock.ICMS_BREAKDOWN -> breakdown
                    TaxBlock.OTHER_TAXES -> others
                    TaxBlock.EVERYTHING -> icms && others
                }
                val cell = entry.cells.getValue(line.label)
                if (!reported || cell == null) continue
                val id = table.seriesId(line, state)
                val locator = "${sheet.name}!${cell.ref}"
                if (cell !is Cell.Number || cell.isDate) {
                    problems += problem("confaz.value", file, "Not an amount: $cell", locator, id, month.atDay(1))
                    continue
                }
                if (cell.value.signum() == 0 && !line.mayBeZero) {
                    notes.add("unstated", QualityDimension.COMPLETENESS, id, month)
                    continue
                }
                if (cell.value.signum() < 0) notes.add("negative", QualityDimension.VALIDITY, id, month)
                candidates += ObservationCandidate(
                    id, ReferencePeriod.month(month), cell.value, ValueKind.OBSERVED, listOf(Evidence(file.retrieval.id, EvidenceClaim.OBSERVATION_VALUE, locator)),
                )
            }

            fun compare(slug: String, column: String, parts: List<String>) {
                val stated = entry.numbers.getValue(column) ?: return
                val sum = entry.sum(parts)
                if ((stated - sum).abs() > TOLERANCE) notes.add("sum", QualityDimension.CONSISTENCY, series(slug, state), month, " states ${stated.rounded()}, parts give ${sum.rounded()}")
            }
            if (breakdown) compare("icms", table.icms, table.icmsParts)
            if (others) compare("other-taxes", table.otherTaxes, table.otherParts)
            if (icms && others) compare("total", table.everything, listOf(table.icms, table.otherTaxes))
        }
        // Two months with the same amounts to the cent in two totals: one is a copy of the other.
        entries.filter { it.states(listOf(table.icms)) && it.states(listOf(table.otherTaxes)) }
            .groupBy { Triple(it.state, it.numbers[table.icms], it.numbers[table.otherTaxes]) }.values.filter { same -> same.distinctBy { it.month }.size > 1 }
            .forEach { same -> same.forEach { notes.add("same-as-another-month", QualityDimension.CONSISTENCY, series("total", it.state), it.month) } }
        // Whole sectors are missing in some months, as in Santa Catarina in December 2024. The parts still give the total, so only the months around tell.
        for ((state, of) in entries.filter { it.states(table.icmsParts) || it.states(listOf(table.icms)) }.distinctBy { it.state to it.month }.groupBy { it.state }) {
            val amounts = of.sortedBy { it.month }.map { it.month to (it.numbers.getValue(table.icms) ?: it.sum(table.icmsParts)) }
            amounts.forEachIndexed { i, (month, amount) ->
                val around = amounts.subList(maxOf(0, i - NEARBY), minOf(amounts.size, i + NEARBY + 1)).filter { it.first != month }.map { it.second }.sorted()
                if (around.size < NEARBY) return@forEachIndexed
                val usual = around[around.size / 2]
                if (amount * TWICE < usual || amount > usual * TWICE) notes.add("far-from-usual", QualityDimension.VALIDITY, series("icms", state), month, " has ${amount.rounded()}, months around it about ${usual.rounded()}")
            }
        }
        if (entries.none { it.cells.getValue(table.icms) != null }) {
            problems += Finding(
                "confaz.no-totals", QualityDimension.COMPLETENESS, Severity.WARNING, file.retrieval.datasetId, "This edition leaves the columns of the ICMS total and of the overall total empty",
                evidence = listOf(ArtifactPointer(file.retrieval.id, sheet.name)),
            )
        }

        candidates.sortWith(compareBy({ it.seriesId }, { it.period.start }))
        val covers = candidates.groupBy { it.seriesId }.map { (id, of) -> StatedCoverage(id, of.first().period.start, of.last().period.start) }
        return Interpretation(candidates, covers, problems + notes.findings(MESSAGES::getValue, file))
    }

    /** Where the numbers of each heading are. */
    private fun columns(sheet: Sheet): Map<String, Int> {
        val headings = sheet.row(HEADER_ROW)?.cells.orEmpty().associate { it.column to tidy(it) }
        if (table.binary) {
            val found = (1..SECTOR_HEADINGS.size).map { headings[it] }
            require(found == SECTOR_HEADINGS) { "row $HEADER_ROW is $found" }
            return SECTOR_HEADINGS.withIndex().drop(FIRST_AMOUNT).associate { (i, heading) -> heading to i }
        }
        require((1..CNAE_HEADINGS.size).map { headings[it] } == CNAE_HEADINGS) { "row $HEADER_ROW does not start with $CNAE_HEADINGS" }
        val wanted = (table.icmsParts + table.otherParts + table.lines.map { it.label } + table.icms + table.otherTaxes + table.everything).distinct()
        val columns = wanted.associateWith { label ->
            val exact = !label.endsWith("- ")
            headings.filterValues { if (exact) it == label else it.startsWith(label) }.keys.singleOrNull() ?: throw IllegalArgumentException("not one column '$label' in row $HEADER_ROW")
        }
        // A part of the ICMS we do not know would make every total look wrong.
        val sections = headings.filterValues { it.startsWith("Seção") }.keys
        require(sections == table.icmsParts.map(columns::getValue).toSet()) { "row $HEADER_ROW has sections we do not know" }
        return columns
    }

    private fun entries(sheet: Sheet, columns: Map<String, Int>, file: Artifact, problems: MutableList<Finding>): List<Entry> {
        val today = file.retrieval.retrievedAt.knowledgeDate()
        return sheet.rows.filter { it.index > HEADER_ROW }.mapNotNull { row ->
            fun whole(column: Int) = (row[column] as? Cell.Number)?.value?.let { it.toBigIntegerExactOrNull()?.toInt() }
            val year = whole(4)
            val number = whole(5)
            val code = UF_CODES[tidy(row[2])]
            if (code == null || year == null || number !in 1..12 || whole(3) != year * 100 + number!! || YearMonth.of(year, number) < table.from || table.through?.let { YearMonth.of(year, number) > it } == true) {
                problems += problem("confaz.row", file, "No state and month we can read: ${row.cells.take(5)}", "${sheet.name}!A${row.index}")
                return@mapNotNull null
            }
            // A month that has not ended cannot have been collected.
            Entry(code, YearMonth.of(year, number), columns.mapValues { (_, column) -> row[column] }).takeIf { it.month.atEndOfMonth() < today }
        }
    }

    /**
     * Whether the numbers are where [columns] looks for them in the old workbook, one column left of their headings. The
     * headings cannot tell. The sums can: were the numbers moved back under them, no total would be that of its parts.
     */
    private fun shifted(entries: List<Entry>): Boolean {
        val agree = entries.count { it.numbers.getValue(table.icms)?.let { total -> (total - it.sum(table.icmsParts)).abs() <= TOLERANCE } == true }
        return entries.isNotEmpty() && agree * 10 >= entries.size * 9
    }

    private companion object {
        const val HEADER_ROW = 2
        const val MOST_SHOWN = 12

        /** How many months on each side say what is usual for a state. */
        const val NEARBY = 3
        val TWICE = BigDecimal(2)

        /** The old workbook has months in whole reais, whose parts are off by a few. */
        val TOLERANCE = BigDecimal(10)
        val LINK = Regex("""<a\b[^>]*?\bhref="([^"]+)"""", RegexOption.IGNORE_CASE)
        val SPACES = Regex("""\s+""")

        /** `id_usuario` has no numbers, so the rest begins under it. */
        val SECTOR_HEADINGS = listOf("id_arrecadacao", "id_uf", "co_periodo", "ANO2", "MÊS", "id_usuario") + (
            listOf(
                "primario", "secundario", "terciario", "terciario_atacadista", "terciario_varejista", "terciario_transportes", "terciario_comunicacao", "terciario_outros",
                "energia", "energia_secundario", "energia_terciario", "combustiveis", "combustiveis_secundario", "combustiveis_terciario", "divida_ativa", "outras", "total",
            ).map { "va_icms_$it" } + listOf("ipva", "itcd", "taxas", "outros", "total").map { "va_outros_tributos_$it" } + "va_receita_tributaria_total"
            )

        /** The place of the first amount's heading, counted from zero. As columns are counted from one, it is also the column of the amount. */
        const val FIRST_AMOUNT = 6
        val CNAE_HEADINGS = listOf("id_uf", "Descrição da UF", "co_periodo", "ano", "mes")

        val MESSAGES = mapOf(
            "repeated-row" to "The same row is there more than once and was read once",
            "not-reported" to "The state's row has zero in all of these columns, which is taken as not reported",
            "no-breakdown" to "The ICMS is stated without its sectors",
            "unstated" to "A zero that cannot be an amount was left out",
            "far-from-usual" to "The ICMS is under half or over twice that of the months around it, and was kept as stated",
            "negative" to "A negative amount, kept as stated",
            "sum" to "A stated total is not the sum of its parts, and was kept as stated",
            "same-as-another-month" to "ICMS and other taxes are to the cent those of another month of the list, so one may be a copy",
        )

        fun tidy(cell: Cell?) = (cell as? Cell.Text)?.value?.replace(SPACES, " ")?.trim().orEmpty()

        fun BigDecimal.rounded(): String = setScale(0, java.math.RoundingMode.HALF_EVEN).toPlainString()

        fun BigDecimal.toBigIntegerExactOrNull() = if (stripTrailingZeros().scale() <= 0) toBigInteger() else null
    }
}
