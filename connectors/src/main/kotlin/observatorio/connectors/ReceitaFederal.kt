package observatorio.connectors

import java.math.BigDecimal
import java.net.URI
import java.time.Duration
import java.time.LocalDate
import java.time.YearMonth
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
import observatorio.knowledge.QualityDimension
import observatorio.knowledge.ReferencePeriod
import observatorio.knowledge.Series
import observatorio.knowledge.Severity
import observatorio.knowledge.Source
import observatorio.knowledge.Transformation
import observatorio.knowledge.ValueKind
import observatorio.source.AfterPeriodEnds
import observatorio.source.Artifact
import observatorio.source.DatasetDescriptor
import observatorio.source.DistributionDescriptor
import observatorio.source.EveryMonths
import observatorio.source.ExpectationBasis
import observatorio.source.HistoricalCoverage
import observatorio.source.Interpretation
import observatorio.source.ObservationCandidate
import observatorio.source.PublicationExpectation
import observatorio.source.PublicationPolicy
import observatorio.source.RequestGroup
import observatorio.source.RevisionPolicy
import observatorio.source.RevisionScope
import observatorio.source.SeriesDescriptor
import observatorio.source.SourceRequest
import observatorio.source.SourceService
import observatorio.source.StatedCoverage
import observatorio.source.SyncNeed

internal val RFB = Source("rfb", "RFB", "Secretaria Especial da Receita Federal do Brasil", "https://www.gov.br/receitafederal")

/** The licence is what the site's footer says of all its content. The workbook itself states none. */
internal val RFB_COLLECTION = Dataset(
    "rfb-collection", "ARRECADACAO_RFB", "Arrecadação das receitas federais", RFB.id,
    "https://www.gov.br/receitafederal/pt-br/acesso-a-informacao/dados-abertos/receitadata/arrecadacao/serie-historica", "CC BY-ND 3.0",
)

internal val RFB_HISTORY = Distribution("rfb-collection-history", RFB_COLLECTION.id, "Historical workbook with one sheet per year since 1994, replaced once a year", RFB_COLLECTION.url)

/** The annex restates the last five or six years every month, under a new address each time. */
internal val RFB_MONTHLY = Distribution(
    "rfb-collection-monthly", RFB_COLLECTION.id, "Workbook attached to the monthly report, with the last years by month",
    "https://www.gov.br/receitafederal/pt-br/centrais-de-conteudo/publicacoes/relatorios/arrecadacao-federal",
)

/**
 * One line of the table. [label] is the line as the workbook writes it, without extra spaces. `ENTIDADES FINANCEIRAS` and
 * `DEMAIS EMPRESAS` appear under four taxes, so such a line also needs its [parent], the tax above it.
 */
internal class RfbLine(val key: String, val label: String, val title: String, val parent: String? = null, val note: String? = null) {
    val seriesId = "rfb-collection-$key"
}

private const val FINANCIAL = "ENTIDADES FINANCEIRAS"
private const val OTHER_COMPANIES = "DEMAIS EMPRESAS"
private const val CORPORATE = "I.RENDA-PESSOA JURÍDICA"
private const val COFINS = "COFINS - CONTRIB. P/ A SEGURIDADE SOCIAL"
private const val PIS = "CONTRIBUIÇÃO PARA O PIS/PASEP"
private const val CSLL = "CSLL - CONTRIB. SOCIAL S/ LUCRO LÍQUIDO"
private const val WITHOUT_SOCIAL_SECURITY = "Without social security revenue in 1994, which the workbook states as zero that year, so 1994 does not compare with later years"

/** Every line, in the order of the table. All 32 sheets have the same labels. The notes are what the stored numbers show. */
internal val RFB_LINES = listOf(
    RfbLine("import-tax", "IMPOSTO SOBRE IMPORTAÇÃO", "Import tax"),
    RfbLine("export-tax", "IMPOSTO SOBRE EXPORTAÇÃO", "Export tax"),
    RfbLine("ipi", "I.P.I-TOTAL", "IPI (tax on industrialised products)"),
    RfbLine("ipi-tobacco", "I.P.I-FUMO", "IPI: tobacco"),
    RfbLine("ipi-beverages", "I.P.I-BEBIDAS", "IPI: beverages"),
    RfbLine("ipi-vehicles", "I.P.I-AUTOMÓVEIS", "IPI: vehicles"),
    RfbLine("ipi-imports", "I.P.I-VINCULADO À IMPORTAÇÃO", "IPI: on imports"),
    RfbLine("ipi-other", "I.P.I-OUTROS", "IPI: other"),
    RfbLine("income-tax", "IMPOSTO SOBRE A RENDA-TOTAL", "Income tax"),
    RfbLine("income-tax-individuals", "I.RENDA-PESSOA FÍSICA", "Income tax: individuals"),
    RfbLine("income-tax-companies", CORPORATE, "Income tax: companies"),
    RfbLine("income-tax-companies-financial", FINANCIAL, "Income tax: financial companies", CORPORATE),
    RfbLine("income-tax-companies-other", OTHER_COMPANIES, "Income tax: other companies", CORPORATE),
    RfbLine("income-tax-withheld", "I.RENDA-RETIDO NA FONTE", "Income tax: withheld at source"),
    RfbLine("income-tax-withheld-labour", "I.R.R.F-RENDIMENTOS DO TRABALHO", "Income tax withheld at source: labour income"),
    RfbLine("income-tax-withheld-capital", "I.R.R.F-RENDIMENTOS DE CAPITAL", "Income tax withheld at source: capital income"),
    RfbLine("income-tax-withheld-non-residents", "I.R.R.F-RENDIMENTOS DE RESIDENTES NO EXTERIOR", "Income tax withheld at source: income of non-residents"),
    RfbLine("income-tax-withheld-other", "I.R.R.F-OUTROS RENDIMENTOS", "Income tax withheld at source: other income"),
    RfbLine("iof", "IOF - I. S/ OPERAÇÕES FINANCEIRAS", "IOF (tax on financial operations)"),
    RfbLine("itr", "ITR - I. TERRITORIAL RURAL", "ITR (rural land tax)"),
    RfbLine("cofins", COFINS, "Cofins"),
    RfbLine("cofins-financial", FINANCIAL, "Cofins: financial companies", COFINS, "The workbook states zero until April 1999"),
    RfbLine("cofins-other", OTHER_COMPANIES, "Cofins: other companies", COFINS),
    RfbLine("pis-pasep", PIS, "PIS/Pasep"),
    RfbLine("pis-pasep-financial", FINANCIAL, "PIS/Pasep: financial companies", PIS),
    RfbLine("pis-pasep-other", OTHER_COMPANIES, "PIS/Pasep: other companies", PIS),
    RfbLine("csll", CSLL, "CSLL (social contribution on net profit)"),
    RfbLine("csll-financial", FINANCIAL, "CSLL: financial companies", CSLL),
    RfbLine("csll-other", OTHER_COMPANIES, "CSLL: other companies", CSLL),
    RfbLine("cide-fuels", "CIDE-COMBUSTÍVEIS", "CIDE on fuels", note = "The workbook states zero until 2001"),
    RfbLine("fundaf", "CONTRIBUIÇÃO PARA O FUNDAF", "Contribution to Fundaf", note = "The workbook states zero from 2015 on"),
    RfbLine("pss", "PSS - CONTRIB. DO PLANO DE SEGURIDADE DO SERVIDOR", "Civil servants' social security contributions (PSS)", note = "The workbook states zero until 2005"),
    RfbLine("other-administered", "OUTRAS RECEITAS ADMINISTRADAS", "Other revenue administered by the RFB"),
    RfbLine("subtotal", "SUBTOTAL [A]", "Revenue administered by the RFB, except social security"),
    RfbLine("social-security", "RECEITA PREVIDENCIÁRIA [B]", "Social security revenue", note = "The workbook states zero in 1994"),
    RfbLine("administered-by-rfb", "ADMINISTRADAS PELA RFB [C]=[A]+[B]", "Revenue administered by the RFB", note = WITHOUT_SOCIAL_SECURITY),
    RfbLine("administered-by-others", "ADMINISTRADAS POR OUTROS ÓRGÃOS [D]", "Revenue administered by other bodies"),
    RfbLine("total", "TOTAL GERAL [E]=[C]+[D]", "Total federal revenue", note = WITHOUT_SOCIAL_SECURITY),
)

/** Each total and the lines it is the sum of. The last two are written in the labels, the others are how the table nests. */
private val RFB_SUMS = mapOf(
    "ipi" to listOf("ipi-tobacco", "ipi-beverages", "ipi-vehicles", "ipi-imports", "ipi-other"),
    "income-tax" to listOf("income-tax-individuals", "income-tax-companies", "income-tax-withheld"),
    "income-tax-companies" to listOf("income-tax-companies-financial", "income-tax-companies-other"),
    "income-tax-withheld" to listOf("income-tax-withheld-labour", "income-tax-withheld-capital", "income-tax-withheld-non-residents", "income-tax-withheld-other"),
    "cofins" to listOf("cofins-financial", "cofins-other"),
    "pis-pasep" to listOf("pis-pasep-financial", "pis-pasep-other"),
    "csll" to listOf("csll-financial", "csll-other"),
    "subtotal" to listOf("import-tax", "export-tax", "ipi", "income-tax", "iof", "itr", "cofins", "pis-pasep", "csll", "cide-fuels", "fundaf", "pss", "other-administered"),
    "administered-by-rfb" to listOf("subtotal", "social-security"),
    "total" to listOf("administered-by-rfb", "administered-by-others"),
)

/** One column of the monthly report's table. It measures the same as the line [key] of the yearly workbook. */
internal class RfbMonthlyColumn(val key: String, val label: String) {
    val seriesId = "rfb-collection-monthly-$key"
}

/**
 * The columns that agree with the yearly workbook in every month from 2021 to 2025, though not to the last digit.
 *
 * They are series of their own because of that digit. In 104 of these 300 values the two files differ by up to 6e-11, the
 * noise of binary arithmetic. In one series each would be a second version of the same month, served by both files in turn,
 * so neither could be called current. The other columns group taxes in ways the yearly workbook does not.
 */
internal val RFB_MONTHLY_COLUMNS = listOf(
    RfbMonthlyColumn("income-tax", "I. Renda"),
    RfbMonthlyColumn("social-security", "Receita Previdenciária"),
    RfbMonthlyColumn("administered-by-rfb", "Receitas Administradas pela RFB"),
    RfbMonthlyColumn("administered-by-others", "Receitas Administradas por Outros Órgãos"),
    RfbMonthlyColumn("total", "Total Geral (**)"),
)

/** The sheets start in January 1994, but the real only in July. See [RfbHistoryService]. */
private val FIRST_IN_REAIS: YearMonth = YearMonth.of(1994, 7)

/**
 * All months of a year come out together, early in the next one. Our estimate, from one edition: 2025 came out on 2026-03-26.
 *
 * The file's name ends in its last year, so a year that stays away also means that the address has to be updated.
 */
private val YEARLY_EDITION = PublicationPolicy { period ->
    fun start(month: Int) = LocalDate.of(period.end.year + 1, month, 1).atStartOfDay(KNOWLEDGE_ZONE).toInstant()
    PublicationExpectation.Between(start(2), start(6), ExpectationBasis.USUAL_PATTERN)
}

/** The federal revenue service's own statistics of what it and other federal bodies collect. */
internal fun receitaFederal(
    history: String = "${RFB_COLLECTION.url}/arrecadacao-das-receitas-federais-1994-a-2025.xlsx/@@download/file",
    reports: String = RFB_MONTHLY.url!!,
    states: String = RFB_STATES_FILE,
): PortfolioPart {
    val descriptors = RFB_LINES.map {
        SeriesDescriptor(
            it.seriesId, RFB_HISTORY.id, EveryMonths.MONTHLY, YEARLY_EDITION,
            HistoricalCoverage(FIRST_IN_REAIS.atDay(1)), RevisionPolicy(RevisionScope.Everything, Duration.ofDays(30)), Duration.ofDays(7),
        )
    }
    // The report comes out in the second half of the following month, but see RfbMonthlyService for December. Our estimates.
    val monthly = RFB_MONTHLY_COLUMNS.map {
        SeriesDescriptor(
            it.seriesId, RFB_MONTHLY.id, EveryMonths.MONTHLY, AfterPeriodEnds(Duration.ofDays(15), Duration.ofDays(60), KNOWLEDGE_ZONE),
            HistoricalCoverage(LocalDate.of(2021, 1, 1)), RevisionPolicy(RevisionScope.Everything, Duration.ofDays(30)), Duration.ofHours(12),
        )
    }
    val byState = receitaFederalStates(states)
    return PortfolioPart(
        sources = listOf(RFB),
        datasets = listOf(RFB_COLLECTION) + byState.datasets,
        distributions = listOf(RFB_HISTORY, RFB_MONTHLY) + byState.distributions,
        indicators = RFB_LINES.map {
            Indicator(
                "federal-collection-${it.key}", "RFB_${it.key.uppercase().replace('-', '_')}", listOfNotNull(it.parent, it.label).joinToString(": "), RFB.id,
                listOfNotNull("${it.title}. Federal collection at current prices, as compiled by the RFB", it.note).joinToString(". "),
            )
        } + byState.indicators,
        series = RFB_LINES.map {
            Series(
                it.seriesId, it.key, "Federal collection: ${it.title}", "federal-collection-${it.key}", RFB_COLLECTION.id, Frequency.MONTHLY,
                Transformation.NONE, Units.brlMillion, BRAZIL,
            )
        } + RFB_MONTHLY_COLUMNS.map { column ->
            Series(
                column.seriesId, "monthly-${column.key}", "Federal collection: ${RFB_LINES.single { it.key == column.key }.title} (from the monthly report, 2021 onwards)",
                "federal-collection-${column.key}", RFB_COLLECTION.id, Frequency.MONTHLY, Transformation.NONE, Units.brlMillion, BRAZIL,
            )
        } + byState.series,
        services = listOf(
            RfbHistoryService(RFB_COLLECTION, RFB_HISTORY, descriptors, RFB_LINES, URI(history)),
            RfbMonthlyService(RFB_COLLECTION, RFB_MONTHLY, monthly, RFB_MONTHLY_COLUMNS, reports),
        ) + byState.services,
    )
}

/**
 * Collection of federal revenue by tax, monthly, in millions of reais at current prices: one sheet per year.
 *
 * - Months before July 1994 are not read. The sheet states them in reais, a currency that did not exist yet, and does not
 *   say how they were converted.
 * - An empty cell is no value. A zero is kept, since the workbook states it, even where it seems to mean "not compiled".
 * - The monthly report's annex, which has the current year, is not read into these series. Its lines by tax look the same, but it
 *   has none for the export tax and Fundaf, and its `OUTRAS RECEITAS ADMINISTRADAS` includes the export tax: for November
 *   2025 it says 3681.19 where this workbook says 3681.11, and the difference is that tax. What can be read from it is in [RfbMonthlyService].
 */
internal class RfbHistoryService(
    dataset: Dataset,
    private val distribution: Distribution,
    series: List<SeriesDescriptor>,
    private val lines: List<RfbLine>,
    private val workbook: URI,
) : SourceService {
    override val interpreter = Interpreter("rfb-collection-history", "1")
    override val datasets = listOf(DatasetDescriptor(dataset, listOf(DistributionDescriptor(distribution)), series))

    init {
        require(lines.map { it.seriesId }.toSet() == series.map { it.seriesId }.toSet()) { "Each series needs its line" }
    }

    /** One group whatever is asked: the workbook cannot be had in parts. */
    override fun plan(need: SyncNeed) = listOf(RequestGroup(lines.map { it.seriesId }, need.from, need.to, listOf(SourceRequest(distribution.id, workbook))))

    override fun interpret(artifacts: List<Artifact>): Interpretation {
        val artifact = artifacts.single()
        fun unusable(message: String) = Interpretation(emptyList(), emptyList(), listOf(problem("rfb-collection.layout", artifact, message)))
        val book = try {
            Xlsx.read(artifact.bytes)
        } catch (e: UnreadableWorkbook) {
            return unusable("Not a readable workbook: ${e.message}")
        }
        val (yearly, others) = book.sheets.partition { YEAR.matches(it.name) }
        val sheets = yearly.sortedBy { it.name }
        val years = sheets.map { it.name.toInt() }
        if (years.firstOrNull() != FIRST_IN_REAIS.year || years.zipWithNext().any { (a, b) -> a + 1 != b }) return unusable("The sheets are not an unbroken run of years from ${FIRST_IN_REAIS.year}: $years")
        for (sheet in sheets) {
            // The year, the prices and the unit are what make a number in a sheet mean what the catalog says it means.
            val head = (2..5).map { (sheet[it, 1] as? Cell.Text)?.value.orEmpty().clean() }
            if (head != listOf(TITLE, "PERÍODO: ${sheet.name}", PRICES, UNIT)) return unusable("Sheet '${sheet.name}' is not that year's collection at current prices in millions of reais: $head")
            val columns = sheet.row(HEADER)?.cells.orEmpty().associate { it.column to (it as? Cell.Text)?.value?.clean() }
            if (columns != COLUMNS) return unusable("Row $HEADER of sheet '${sheet.name}' is not the twelve months and their total: ${columns.values}")
        }

        val problems = mutableListOf<Finding>()
        val candidates = mutableListOf<ObservationCandidate>()
        val read = lines.associate { it.key to sortedMapOf<YearMonth, BigDecimal>() }
        val incomplete = mutableSetOf<RfbLine>()
        fun note(rule: String, dimension: QualityDimension, message: String, locator: String, series: String? = null, month: YearMonth? = null) {
            problems += Finding("rfb-collection.$rule", dimension, Severity.WARNING, artifact.retrieval.datasetId, message, series, month?.atDay(1), listOf(ArtifactPointer(artifact.retrieval.id, locator)))
        }
        others.forEach { note("unknown-sheet", QualityDimension.COMPLETENESS, "A sheet this parser does not read: '${it.name}'", it.name) }

        for (sheet in sheets) {
            var parent: String? = null
            val rows = sheet.rows.filter { it.index > HEADER }.map { row ->
                val label = (row[1] as? Cell.Text)?.value?.clean()
                if (label != null && label !in SPLIT) parent = label
                (parent.takeIf { label in SPLIT } to label) to row
            }
            for (line in lines) {
                val row = rows.singleOrNull { it.first == line.parent to line.label }?.second
                if (row == null) {
                    val under = line.parent?.let { " under '$it'" }.orEmpty()
                    problems += problem("rfb-collection.line", artifact, "No line '${line.label}'$under in ${sheet.name}, or more than one", "${sheet.name}!A", line.seriesId)
                    incomplete += line
                    continue
                }
                for (cell in row.cells.filter { it.column > 1 && it.column != TOTAL }) {
                    val locator = "${sheet.name}!${cell.ref}"
                    if (cell.column > TOTAL) {
                        problems += problem("rfb-collection.column", artifact, "A value outside the columns of row $HEADER", locator, line.seriesId)
                        continue
                    }
                    val month = YearMonth.of(sheet.name.toInt(), cell.column - 1)
                    if (month < FIRST_IN_REAIS) continue
                    if (cell !is Cell.Number) {
                        problems += problem("rfb-collection.value", artifact, "Not a number: $cell", locator, line.seriesId, month.atDay(1))
                        continue
                    }
                    read.getValue(line.key)[month] = cell.value
                    candidates += ObservationCandidate(
                        line.seriesId, ReferencePeriod.month(month), cell.value, ValueKind.OBSERVED,
                        listOf(Evidence(artifact.retrieval.id, EvidenceClaim.OBSERVATION_VALUE, locator)),
                    )
                }
            }
            // A line we do not know is news about the table, and never a reason to guess. Text alone is a footnote.
            val known = lines.mapTo(mutableSetOf()) { it.parent to it.label }
            rows.filter { (name, row) -> name !in known && row.cells.any { it.column > 1 } }.forEach { (name, row) ->
                note("unknown-line", QualityDimension.COMPLETENESS, "A line this parser does not read: '${name.second.orEmpty()}'", "${sheet.name}!A${row.index}")
            }
        }

        for ((total, parts) in RFB_SUMS) for ((month, stated) in read[total].orEmpty()) {
            val sum = parts.mapNotNull { read[it]?.get(month) }.takeIf { it.size == parts.size }?.reduce(BigDecimal::add)
            if (sum != null && (sum - stated).abs() > TOLERANCE) {
                note("identity", QualityDimension.CONSISTENCY, "The parts of '$total' add up to $sum, but the workbook says $stated", "${month.year}", "rfb-collection-$total", month)
            }
        }
        // A sheet without the line says nothing about that year, so such a line claims no coverage at all.
        val covers = lines.filter { it !in incomplete }.mapNotNull { line ->
            read.getValue(line.key).takeIf { it.isNotEmpty() }?.let { StatedCoverage(line.seriesId, it.firstKey().atDay(1), it.lastKey().atDay(1)) }
        }
        return Interpretation(candidates, covers, problems)
    }

    private companion object {
        const val HEADER = 6
        const val TOTAL = 14
        const val TITLE = "ARRECADAÇÃO DAS RECEITAS FEDERAIS"
        const val PRICES = "(A PREÇOS CORRENTES)"
        const val UNIT = "UNIDADE: R\$ MILHÕES"
        val COLUMNS: Map<Int, String?> = listOf("RECEITAS", "JAN", "FEV", "MAR", "ABR", "MAI", "JUN", "JUL", "AGO", "SET", "OUT", "NOV", "DEZ", "TOTAL").withIndex().associate { (i, name) -> i + 1 to name }
        val YEAR = Regex("""\d{4}""")
        val SPLIT = setOf(FINANCIAL, OTHER_COMPANIES)

        /** The stored numbers add up to far less than this. It only has to be above the noise of binary arithmetic. */
        val TOLERANCE = BigDecimal("0.01")

        fun String.clean() = replace(Regex("""\s+"""), " ").trim()
    }
}

/**
 * The table by month in the annex of the monthly report, in millions of reais at current prices.
 *
 * - The page of a year lists that year's annexes, newest first. It is asked first, and the newest annex is a follow-up.
 * - The page asked for is that of the year the need ends in. Early in a year it does not exist yet (status 404) or lists no
 *   annex, and nothing is read: an ERROR says so. December is missed meanwhile, as its annex comes out in January on the
 *   page of the year before. It comes with the annex of January, which restates the years before, or at once if the need
 *   ends in December.
 * - It is `Tabela III`, but `Tabela II` in January, when the annex has no table of the year so far. So it is found by its
 *   heading, and there must be exactly one.
 * - An empty cell is no value. It is never read as zero.
 */
internal class RfbMonthlyService(
    dataset: Dataset,
    private val distribution: Distribution,
    series: List<SeriesDescriptor>,
    private val columns: List<RfbMonthlyColumn>,
    private val reports: String,
) : SourceService {
    override val interpreter = Interpreter("rfb-collection-monthly", "1")
    override val datasets = listOf(DatasetDescriptor(dataset, listOf(DistributionDescriptor(distribution)), series))

    init {
        require(columns.map { it.seriesId }.toSet() == series.map { it.seriesId }.toSet()) { "Each series needs its column" }
    }

    /** One group whatever is asked: an annex cannot be had in parts. A page that does not exist yet is an answer too. */
    override fun plan(need: SyncNeed) = listOf(
        RequestGroup(columns.map { it.seriesId }, need.from, need.to, listOf(SourceRequest(distribution.id, URI("$reports/${need.to.year}"), answers = setOf(200, 404)))),
    )

    override fun followUps(artifact: Artifact): List<SourceRequest> {
        if (isWorkbook(artifact)) return emptyList()
        return newest(artifact).address?.let { listOf(SourceRequest(distribution.id, URI(it))) }.orEmpty()
    }

    override fun interpret(artifacts: List<Artifact>): Interpretation {
        val workbooks = artifacts.filter(::isWorkbook)
        val artifact = workbooks.singleOrNull() ?: return artifacts.first().let {
            val reason = if (workbooks.isEmpty()) newest(it).reason else "Expected one annex, found ${workbooks.size}"
            Interpretation(emptyList(), emptyList(), listOf(problem("rfb-collection-monthly.annex", it, reason)))
        }
        fun unusable(message: String) = Interpretation(emptyList(), emptyList(), listOf(problem("rfb-collection-monthly.layout", artifact, message)))
        val book = try {
            Xlsx.read(artifact.bytes)
        } catch (e: UnreadableWorkbook) {
            return unusable("Not a readable workbook: ${e.message}")
        }
        fun Sheet.label(row: Int) = (this[row, 1] as? Cell.Text)?.value.orEmpty().clean()
        val table = book.sheets.filter { sheet ->
            sheet.label(2) == sheet.name.uppercase() && sheet.label(3) == TITLE && sheet.label(5) == PRICES && sheet.label(6) == UNIT &&
                sheet.row(HEADER)?.cells.orEmpty().associate { it.column to (it as? Cell.Text)?.value?.clean() } == COLUMNS
        }.let { it.singleOrNull() ?: return unusable("Expected one table by month at current prices in millions of reais, found ${it.map(Sheet::name)}") }

        // The heading says which months to expect, so each row must be the next of them and no year is ever guessed.
        val (first, name, last) = PERIOD.matchEntire(table.label(4))?.destructured ?: return unusable("'${table.label(4)}' is not a run of months")
        val end = MONTH_NAMES.indexOf(name).takeIf { it >= 0 }?.let { YearMonth.of(last.toInt(), it + 1) } ?: return unusable("'$name' is not a month")
        val start = YearMonth.of(first.toInt(), 1)
        if (start > end) return unusable("'${table.label(4)}' ends before it starts")
        val months = sortedMapOf<Int, YearMonth>()
        var row = HEADER + 1
        for (month in generateSequence(start) { it.plusMonths(1) }.takeWhile { it <= end }) {
            val short = MONTHS[month.monthValue - 1]
            // A year with one month has no line for the year so far, and the month's own label names the year.
            val expected = if (month == end && month.monthValue == 1) "$short ${month.year}" else short
            if (table.label(row) != expected) return unusable("${table.name}!A$row says '${table.label(row)}' instead of '$expected'")
            months[row++] = month
            if (month.monthValue == 12 || month == end && month.monthValue > 1) {
                if (table.label(row) !in setOf("JAN-$short ${month.year}", "JAN-${short.take(3)} ${month.year}")) return unusable("${table.name}!A$row says '${table.label(row)}' instead of the total of ${month.year}")
                row++
            }
        }
        table.rows.find { it.index >= row && it.cells.any { cell -> cell.column > 1 } }?.let { return unusable("${table.name} goes on after $end, in row ${it.index}") }

        val problems = mutableListOf<Finding>()
        val candidates = mutableListOf<ObservationCandidate>()
        val covers = mutableListOf<StatedCoverage>()
        val read = mutableMapOf<String, Map<YearMonth, BigDecimal>>()
        for (column in columns) {
            val at = COLUMNS.entries.single { it.value == column.label }.key
            val values = sortedMapOf<YearMonth, BigDecimal>()
            for ((index, month) in months) {
                val cell = table[index, at] ?: continue
                val locator = "${table.name}!${cell.ref}"
                if (cell !is Cell.Number) {
                    problems += problem("rfb-collection-monthly.value", artifact, "Not a number: $cell", locator, column.seriesId, month.atDay(1))
                    continue
                }
                values[month] = cell.value
                candidates += ObservationCandidate(
                    column.seriesId, ReferencePeriod.month(month), cell.value, ValueKind.OBSERVED,
                    listOf(Evidence(artifact.retrieval.id, EvidenceClaim.OBSERVATION_VALUE, locator)),
                )
            }
            read[column.key] = values
            if (values.isNotEmpty()) covers += StatedCoverage(column.seriesId, values.firstKey().atDay(1), values.lastKey().atDay(1))
        }
        for ((month, stated) in read["total"].orEmpty()) {
            val sum = (read["administered-by-rfb"]?.get(month) ?: continue) + (read["administered-by-others"]?.get(month) ?: continue)
            if ((sum - stated).abs() > TOLERANCE) {
                problems += Finding(
                    "rfb-collection-monthly.identity", QualityDimension.CONSISTENCY, Severity.WARNING, artifact.retrieval.datasetId, "The two parts of the total add up to $sum, but the annex says $stated",
                    "rfb-collection-monthly-total", month.atDay(1), listOf(ArtifactPointer(artifact.retrieval.id, table.name)),
                )
            }
        }
        return Interpretation(candidates, covers, problems)
    }

    /** The annex to read, or the [reason] why none can be told to be the newest. */
    private class Choice(val address: String?, val reason: String)

    /**
     * The newest annex that [page] links, by the month in its file name.
     *
     * The names are typed by hand: `analise-mensal-out-2025`, `analise-mensal-nov2025` and `analisemensal-dez-2025` are all
     * real. One we cannot read could be the newest, so it leaves the choice open, as does any order but newest first: the
     * page shows only its first entries, and in another order newer ones could be on the next page.
     */
    private fun newest(page: Artifact): Choice {
        if (page.retrieval.httpStatus == 404) return Choice(null, "There is no page of reports for this year yet")
        val links = Regex("href=\"(${Regex.escape(reports)}/(\\d{4})/([^\"/]*(?:anexo|\\.xlsx)[^\"/]*))/view\"").findAll(page.text()).distinctBy { it.groupValues[1] }.toList()
        if (links.isEmpty()) return Choice(null, "The page lists no annex. Early in a year that is to be expected")
        val months = links.map { link ->
            val (_, _, folder, file) = link.groupValues
            val (month, year) = ANNEX.matchEntire(file)?.destructured ?: return Choice(null, "Cannot tell the newest annex: '$file' names no month we can read")
            if (year != folder || month !in FILE_MONTHS) return Choice(null, "Cannot tell the newest annex: '$file' is in the folder of $folder")
            YearMonth.of(year.toInt(), FILE_MONTHS.indexOf(month) + 1)
        }
        if (months.zipWithNext().any { (a, b) -> a <= b }) return Choice(null, "Cannot tell the newest annex: they are not listed newest first: $months")
        return Choice("${links.first().groupValues[1]}/@@download/file", "The annex of ${months.first()} is linked, but was not fetched")
    }

    private fun isWorkbook(artifact: Artifact) = artifact.bytes.size > 4 && artifact.bytes[0] == 'P'.code.toByte() && artifact.bytes[1] == 'K'.code.toByte()

    private companion object {
        const val HEADER = 7
        const val TITLE = "ARRECADAÇÃO DAS RECEITAS FEDERAIS"
        const val PRICES = "(A PREÇOS CORRENTES)"
        const val UNIT = "UNIDADE: R\$ MILHÕES"
        val COLUMNS: Map<Int, String?> = listOf(
            "MÊS", "I. Renda", "IPI (Exceto IPI-Vinculado)", "I. Importação e IPI-Vinculado", "Contribuições (*)", "Receita Previdenciária", "Outros",
            "Receitas Administradas pela RFB", "Receitas Administradas por Outros Órgãos", "Total Geral (**)",
        ).withIndex().associate { (i, name) -> i + 1 to name }
        val PERIOD = Regex("""PERÍODO: JANEIRO DE (\d{4}) A (\p{Lu}+) DE (\d{4})""")
        val MONTH_NAMES = listOf("JANEIRO", "FEVEREIRO", "MARÇO", "ABRIL", "MAIO", "JUNHO", "JULHO", "AGOSTO", "SETEMBRO", "OUTUBRO", "NOVEMBRO", "DEZEMBRO")

        /** May is the only one the table writes in full. */
        val MONTHS = listOf("JAN", "FEV", "MAR", "ABR", "MAIO", "JUN", "JUL", "AGO", "SET", "OUT", "NOV", "DEZ")
        val FILE_MONTHS = MONTHS.map { it.take(3).lowercase() }
        val ANNEX = Regex("""analise-?mensal-?([a-z]{3})-?(\d{4})-anexo\.xlsx""")
        val TOLERANCE = BigDecimal("0.01")

        fun String.clean() = replace(Regex("""\s+"""), " ").trim()
    }
}
