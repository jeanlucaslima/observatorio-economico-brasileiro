package observatorio.connectors

import java.math.BigDecimal
import java.math.MathContext
import java.net.URI
import java.net.URISyntaxException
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

private val SEADE = Source("seade", "SEADE", "Fundação Seade", "https://www.seade.gov.br")

private const val SEADE_REPOSITORY = "https://repositorio.seade.gov.br"

/**
 * No licence is stated: the catalogue's `license_id` and `license_title` are empty and `isopen` is false, and we found no
 * terms of use on the repository or on the foundation's site. Republishing needs a human decision.
 */
private fun seadeDataset(id: String, code: String, title: String, name: String) =
    Dataset(id, code, title, SEADE.id, "$SEADE_REPOSITORY/dataset/$name", null)

internal val SEADE_INDEX = MeasurementUnit("index-2010-100", "Index, 2010 average = 100", "index")

/** A column that is read. [dimension] is null for GDP itself; the others are value added, not GDP. */
internal class SeadeSector(val suffix: String, val title: String, val monthlyColumn: String, val quarterlyColumn: String, val dimension: Dimension?)

private fun activity(code: String, label: String) = Dimension("economic-activity", "observatorio-gdp-sector", code, label)

internal val SEADE_SECTORS = listOf(
    SeadeSector("", "GDP", "G", "O", null),
    SeadeSector("-agriculture", "Value added of agriculture", "C", "C", activity("agriculture", "Agropecuária")),
    SeadeSector("-industry", "Value added of industry", "D", "D", activity("industry", "Indústria")),
    SeadeSector("-services", "Value added of services", "E", "I", activity("services", "Serviços")),
)

private const val VOLUME = "seade-gdp-volume"
private const val GROWTH = "seade-gdp-growth"

/** There is no [Transformation] for twelve months over the twelve before, so the indicator says it. */
private const val GROWTH_12_MONTHS = "seade-gdp-growth-12-months"
private const val CURRENT = "seade-gdp-current-prices"

/** What one table of a workbook holds. [measure] names it in series IDs, and [title] is its second line, as the SEADE writes it. */
internal class SeadeTable(
    val sheet: String,
    val number: Int,
    val measure: String,
    val indicator: String,
    val transformation: Transformation,
    val adjustment: Dimension?,
    val from: YearMonth,
    val unitLine: String,
    val title: String,
    val description: String,
    /** The first period that the line under the title states. */
    val statedFrom: YearMonth = from,
)

private const val BASE = "Base: média de 2010=100"
private const val PERCENT = "Em porcentagem"
private const val OF = "do Valor Adicionado, por setores e subsetores de atividade econômica, dos Impostos Líquidos de Subsídios e do Produto Interno Bruto"

private fun table(
    sheet: String, number: Int, measure: String, indicator: String, transformation: Transformation, adjustment: Dimension?,
    from: String, unitLine: String, title: String, description: String,
) = SeadeTable(sheet, number, measure, indicator, transformation, adjustment, YearMonth.parse(from), unitLine, title, description)

private val SEADE_MONTHLY_TABLES = listOf(
    table("Mensal 01", 1, "index", VOLUME, Transformation.NONE, UNADJUSTED, "2002-01", BASE, "Índices mensais $OF", "volume index"),
    table(
        "Mensal 02", 2, "index-adjusted", VOLUME, Transformation.NONE, ADJUSTED, "2002-01", BASE,
        "Índices mensais $OF, com ajuste sazonal", "volume index, seasonally adjusted",
    ),
    table(
        "Mensal 03", 3, "change-previous", GROWTH, Transformation.CHANGE_ON_PREVIOUS_PERIOD, ADJUSTED, "2002-02", PERCENT,
        "Taxas de crescimento $OF, no mês em relação ao mês imediatamente anterior, com ajuste sazonal",
        "change on the previous month, seasonally adjusted",
    ),
    table(
        "Mensal 04", 4, "change-year", GROWTH, Transformation.CHANGE_OVER_12_MONTHS, UNADJUSTED, "2003-01", PERCENT,
        "Taxas de crescimento $OF, no mês em relação ao mesmo mês do ano anterior", "change on the same month a year before",
    ),
    table(
        "Mensal 05", 5, "change-year-to-date", GROWTH, Transformation.CHANGE_YEAR_TO_DATE, UNADJUSTED, "2003-01", PERCENT,
        "Taxas de crescimento $OF, acumuladas no ano em relação a igual período do ano anterior",
        "change of the year to date on the same months a year before",
    ),
    table(
        "Mensal 06", 6, "change-12-months", GROWTH_12_MONTHS, Transformation.NONE, UNADJUSTED, "2003-12", PERCENT,
        "Taxas de crescimento $OF, acumuladas nos últimos 12 meses em relação aos 12 meses imediatamente anteriores",
        "change of the last 12 months on the 12 months before",
    ),
)

// The second line of each quarterly table, which differs from the monthly ones in capitals here and there.
private val SEADE_QUARTERLY_TABLES = listOf(
    table(
        "Tabela 1", 1, "index", VOLUME, Transformation.NONE, UNADJUSTED, "2002-01", BASE,
        "Índices trimestrais $OF", "volume index",
    ),
    table(
        "Tabela 2", 2, "index-adjusted", VOLUME, Transformation.NONE, ADJUSTED, "2002-01", BASE,
        "Índices trimestrais $OF, com ajuste sazonal", "volume index, seasonally adjusted",
    ),
    table(
        "Tabela 3", 3, "change-previous", GROWTH, Transformation.CHANGE_ON_PREVIOUS_PERIOD, ADJUSTED, "2002-04", PERCENT,
        "Taxas de crescimento $OF, no trimestre em relação ao trimestre imediatamente anterior, com ajuste sazonal",
        "change on the previous quarter, seasonally adjusted",
        // The table says it starts in the first quarter of 2002, and its first line is the second.
    ).let { SeadeTable(it.sheet, it.number, it.measure, it.indicator, it.transformation, it.adjustment, it.from, it.unitLine, it.title, it.description, YearMonth.of(2002, 1)) },
    table(
        "Tabela 4", 4, "change-year", GROWTH, Transformation.CHANGE_OVER_12_MONTHS, UNADJUSTED, "2003-01", PERCENT,
        "Taxas de crescimento $OF, no trimestre em relação ao mesmo trimestre do ano anterior", "change on the same quarter a year before",
    ),
    table(
        "Tabela 5", 5, "change-year-to-date", GROWTH, Transformation.CHANGE_YEAR_TO_DATE, UNADJUSTED, "2003-01", PERCENT,
        "Taxas de crescimento $OF, acumuladas no ano em relação a igual período do ano anterior",
        "change of the year to date on the same quarters a year before",
    ),
    table(
        "Tabela 6", 6, "change-12-months", GROWTH_12_MONTHS, Transformation.NONE, UNADJUSTED, "2003-10", PERCENT,
        "Taxas de crescimento $OF, acumuladas nos últimos quatro trimestres em relação aos quatro trimestres imediatamente anteriores",
        "change of the last four quarters on the four before",
    ),
    table(
        "Tabela 7", 7, "current-value", CURRENT, Transformation.NONE, null, "2002-01", "Em R$ milhões",
        "Valor Adicionado, por setores e subsetores de atividade econômica, Impostos Líquidos de Subsídios e Produto Interno Bruto",
        "value at current prices",
    ),
)

/** One dataset of the repository: a workbook whose address changes with every release. */
internal class SeadeWorkbook(
    val name: String,
    val frequency: Frequency,
    val slug: String,
    val dataset: Dataset,
    val interpreter: String,
    val tables: List<SeadeTable>,
) {
    fun seriesId(table: SeadeTable, sector: SeadeSector) = "seade-gdp-$slug-${table.measure}${sector.suffix}"
}

internal val SEADE_WORKBOOKS = listOf(
    SeadeWorkbook(
        "pib-mensal", Frequency.MONTHLY, "monthly", seadeDataset("seade-gdp-monthly", "SEADE_PIB_MENSAL", "PIB mensal", "pib-mensal"),
        "seade-gdp-monthly", SEADE_MONTHLY_TABLES,
    ),
    SeadeWorkbook(
        "pib-trimestral", Frequency.QUARTERLY, "quarterly",
        seadeDataset("seade-gdp-quarterly", "SEADE_PIB_TRIMESTRAL", "PIB trimestral", "pib-trimestral"), "seade-gdp-quarterly",
        SEADE_QUARTERLY_TABLES,
    ),
)

/** Monthly and quarterly GDP of the state of São Paulo, from the SEADE's open data repository. */
internal fun seade(url: String = SEADE_REPOSITORY): PortfolioPart {
    val state = Dimension.geography(GeographyScheme.STATE, "35", "São Paulo")
    val distributions = SEADE_WORKBOOKS.associateWith {
        Distribution("${it.dataset.id}-ckan", it.dataset.id, "Workbook of the SEADE repository, replaced each release", "$url/api/3/action/package_show?id=${it.name}")
    }
    val series = SEADE_WORKBOOKS.associateWith { book ->
        book.tables.flatMap { table ->
            SEADE_SECTORS.map { sector ->
                val unit = when (table.indicator) {
                    VOLUME -> SEADE_INDEX
                    CURRENT -> Units.brlMillion
                    else -> Units.percent
                }
                Series(
                    book.seriesId(table, sector), "${book.name}/${table.sheet}/${sector.suffix.removePrefix("-").ifEmpty { "gdp" }}",
                    "${sector.title}, state of São Paulo, ${book.slug}: ${table.description}", table.indicator, book.dataset.id,
                    book.frequency, table.transformation, unit, listOfNotNull(state, table.adjustment, sector.dimension),
                )
            }
        }
    }
    // Seen on 2026-12-30: September was out on 7 December and the second quarter on 31 August. The bounds are our estimate.
    // Each release restates the whole history: weights, benchmarks and the seasonal adjustment change.
    fun descriptor(book: SeadeWorkbook, series: Series, from: YearMonth, distribution: Distribution) = SeriesDescriptor(
        series.id, distribution.id, if (book.frequency == Frequency.MONTHLY) EveryMonths.MONTHLY else EveryMonths(3),
        AfterPeriodEnds(Duration.ofDays(40), Duration.ofDays(100), KNOWLEDGE_ZONE), HistoricalCoverage(from.atDay(1)),
        RevisionPolicy(RevisionScope.Everything, Duration.ofDays(30)), Duration.ofHours(12),
    )
    return PortfolioPart(
        sources = listOf(SEADE),
        datasets = SEADE_WORKBOOKS.map { it.dataset },
        distributions = distributions.values.toList(),
        indicators = listOf(
            VOLUME to "Volume index of GDP and of value added by sector, state of São Paulo, 2010 average = 100",
            GROWTH to "Real growth of GDP and of value added by sector, state of São Paulo",
            GROWTH_12_MONTHS to "Real growth of GDP and of value added by sector accumulated over 12 months on the 12 before, state of São Paulo",
            CURRENT to "GDP and value added by sector at current prices, state of São Paulo",
        ).map { (id, title) ->
            Indicator(id, id.uppercase().replace('-', '_'), title, SEADE.id, "$title. The SEADE's own short-term estimate, preliminary and subject to revision")
        },
        series = series.values.flatten(),
        services = SEADE_WORKBOOKS.map { book ->
            val distribution = distributions.getValue(book)
            val descriptors = series.getValue(book).zip(book.tables.flatMap { table -> SEADE_SECTORS.map { table.from } })
                .map { (series, from) -> descriptor(book, series, from, distribution) }
            SeadeService(book, distribution, descriptors, url)
        },
    )
}

/** A table that is not laid out as expected. */
private class UnknownTable(message: String) : IllegalArgumentException(message)

private fun refuse(message: String): Nothing = throw UnknownTable(message)

/**
 * One workbook of the SEADE's GDP, found through the CKAN API.
 *
 * - The workbook's address names its release, so the package is asked first and its one XLSX is a follow-up.
 * - A table is read only if its title, unit, place, column headings and first period are the known ones, its periods are
 *   an unbroken run and the last is the one the table states. Otherwise it is left out whole and the others are read.
 * - The first monthly table states no base (its cell holds 0). An unadjusted index is therefore also required to average
 *   100 in 2010.
 * - A change of the year to date that the unadjusted index of the same file does not give is a warning, and is kept as
 *   stated. On 2026-12-30 the second quarter of 2026 held the change on the same quarter a year before instead.
 * - Values are kept as stored. A period that had not ended when the file was fetched is left out.
 */
internal class SeadeService(
    private val book: SeadeWorkbook,
    private val distribution: Distribution,
    series: List<SeriesDescriptor>,
    private val url: String,
) : SourceService {
    override val interpreter = Interpreter(book.interpreter, "1")
    override val datasets = listOf(DatasetDescriptor(book.dataset, listOf(DistributionDescriptor(distribution)), series))
    private val ids = series.map { it.seriesId }
    private val monthsPerPeriod = if (book.frequency == Frequency.MONTHLY) 1 else 3

    /** One group whatever is asked: the workbook cannot be had in parts. */
    override fun plan(need: SyncNeed) =
        listOf(RequestGroup(ids, need.from, need.to, listOf(SourceRequest(distribution.id, URI(distribution.url!!)))))

    override fun followUps(artifact: Artifact) =
        if (isWorkbook(artifact)) emptyList() else listOfNotNull(workbook(artifact)?.let { SourceRequest(distribution.id, it) })

    private fun isWorkbook(artifact: Artifact) = artifact.bytes.size > 1 && artifact.bytes[0] == 'P'.code.toByte() && artifact.bytes[1] == 'K'.code.toByte()

    /** The one XLSX of the package, if it is this package and the file is in the repository itself. */
    private fun workbook(artifact: Artifact): URI? {
        val result = artifact.json()?.takeIf { it.path("success").asBoolean() }?.path("result") ?: return null
        if (result.path("name").asText() != book.name) return null
        val address = result.path("resources").filter { it.path("format").asText().equals("XLSX", ignoreCase = true) }
            .singleOrNull()?.path("url")?.asText() ?: return null
        if (!address.startsWith("$url/dataset/")) return null
        return try {
            URI(address)
        } catch (_: URISyntaxException) {
            null
        }
    }

    override fun interpret(artifacts: List<Artifact>): Interpretation {
        val artifact = artifacts.singleOrNull(::isWorkbook)
            ?: return unusable("seade.discovery", artifacts.first(), "The package ${book.name} does not name one XLSX file of the repository")
        val workbook = try {
            Xlsx.read(artifact.bytes)
        } catch (e: UnreadableWorkbook) {
            return Interpretation(emptyList(), emptyList(), listOf(problem("seade.layout", artifact, "Not a readable workbook: ${e.message}")))
        }
        val parts = book.tables.map { table ->
            try {
                read(table, workbook, artifact)
            } catch (e: UnknownTable) {
                val problems = SEADE_SECTORS.map {
                    problem("seade.layout", artifact, "Sheet '${table.sheet}': ${e.message}", table.sheet, book.seriesId(table, it))
                }
                Interpretation(emptyList(), emptyList(), problems)
            }
        }
        val candidates = parts.flatMap { it.candidates }
        return Interpretation(candidates, parts.flatMap { it.covers }, parts.flatMap { it.problems } + yearToDateDisagreements(candidates, artifact))
    }

    /** Where a stated change of the year to date is not what the sums of the unadjusted index give. Nothing computed is kept. */
    private fun yearToDateDisagreements(candidates: List<ObservationCandidate>, artifact: Artifact): List<Finding> {
        val values = candidates.associate { (it.seriesId to it.period.start) to it.value }
        val index = book.tables.single { it.indicator == VOLUME && it.adjustment == UNADJUSTED }
        val toDate = book.tables.single { it.transformation == Transformation.CHANGE_YEAR_TO_DATE }
        return SEADE_SECTORS.flatMap { sector ->
            val series = book.seriesId(toDate, sector)
            candidates.filter { it.seriesId == series }.mapNotNull { stated ->
                val last = stated.period.start
                val months = generateSequence(LocalDate.of(last.year, 1, 1)) { it.plusMonths(monthsPerPeriod.toLong()) }.takeWhile { it <= last }.toList()
                fun sum(yearsBefore: Long): BigDecimal? {
                    val found = months.map { values[book.seriesId(index, sector) to it.minusYears(yearsBefore)] }
                    return if (found.any { it == null }) null else found.fold(BigDecimal.ZERO) { a, b -> a + b!! }
                }
                val now = sum(0) ?: return@mapNotNull null
                val before = sum(1)?.takeIf { it.signum() != 0 } ?: return@mapNotNull null
                val given = (now.divide(before, MathContext.DECIMAL64) - BigDecimal.ONE) * BigDecimal(100)
                if ((given - stated.value!!).abs() <= TOLERANCE) return@mapNotNull null
                Finding(
                    "seade.year-to-date", QualityDimension.CONSISTENCY, Severity.WARNING, artifact.retrieval.datasetId,
                    "Sheet '${toDate.sheet}' states ${stated.value!!.toPlainString()} for the year to $last, which the index of sheet '${index.sheet}' does not give",
                    series, last, listOf(ArtifactPointer(artifact.retrieval.id, stated.evidence.single().locator)),
                )
            }
        }
    }

    private fun read(table: SeadeTable, workbook: Workbook, artifact: Artifact): Interpretation {
        val sheet = workbook.sheet(table.sheet) ?: refuse("no such sheet")
        fun text(row: Int, column: String) = (sheet["$column$row"] as? Cell.Text)?.value?.replace(SPACES, " ")?.trim()
        fun expect(row: Int, column: String, wanted: String) {
            if (!text(row, column).equals(wanted, ignoreCase = true)) refuse("$column$row is not '$wanted' but '${text(row, column)}'")
        }
        expect(1, "A", "Tabela ${table.number}")
        expect(2, "A", table.title)
        expect(3, "A", "Estado de São Paulo")
        val noBaseStated = table.unitLine == BASE && table.adjustment == UNADJUSTED && (sheet["A5"] as? Cell.Number)?.value?.signum() == 0
        if (!noBaseStated) expect(5, "A", table.unitLine)
        if (book.frequency == Frequency.MONTHLY) {
            expect(6, "G", "PIB")
            expect(7, "C", "Agropecuária")
            expect(7, "D", "Indústria")
            expect(7, "E", "Serviços")
        } else {
            expect(6, "O", "PIB")
            expect(7, "C", "Agropecuária")
            expect(7, "D", "Indústria")
            expect(8, "D", "Total")
            expect(7, "I", "Serviços")
            expect(8, "I", "Total")
        }

        val rows = mutableListOf<Pair<YearMonth, Row>>()
        for (row in sheet.rows.filter { it.index > HEADER_ROWS }) {
            val label = (row[1] as? Cell.Text)?.value?.trim()
            val month = label?.let { periodMonth(it) }
            if (month == null) {
                // Only the notes under the table may follow.
                if (SEADE_SECTORS.any { row[column(it)] is Cell.Number }) refuse("row ${row.index} has values, but no period")
                continue
            }
            val year = (row[2] as? Cell.Number)?.value?.toPlainString()?.takeIf { YEAR.matches(it) } ?: refuse("row ${row.index} has no year")
            rows += YearMonth.of(year.toInt(), month) to row
        }
        val periods = rows.map { it.first }
        if (periods.firstOrNull() != table.from) refuse("the periods do not start in ${table.from}")
        if (periods.zipWithNext().any { (a, b) -> a.plusMonths(monthsPerPeriod.toLong()) != b }) refuse("the periods are not an unbroken run")
        val stated = "${name(table.statedFrom)} - ${name(periods.last())}"
        expect(4, "A", stated)
        if (table.indicator == VOLUME && table.adjustment == UNADJUSTED) {
            for (sector in SEADE_SECTORS) {
                val year = rows.filter { it.first.year == BASE_YEAR }.mapNotNull { (it.second[column(sector)] as? Cell.Number)?.value }
                val off = year.fold(BigDecimal.ZERO, BigDecimal::add) - BigDecimal(100 * year.size)
                if (year.size != 12 / monthsPerPeriod || off.abs() > TOLERANCE) refuse("column ${column(sector)} does not average 100 in $BASE_YEAR")
            }
        }

        val today = LocalDate.ofInstant(artifact.retrieval.retrievedAt, KNOWLEDGE_ZONE)
        val problems = mutableListOf<Finding>()
        val candidates = mutableListOf<ObservationCandidate>()
        val covers = mutableListOf<StatedCoverage>()
        for (sector in SEADE_SECTORS) {
            val series = book.seriesId(table, sector)
            val read = mutableListOf<LocalDate>()
            for ((start, row) in rows) {
                val end = start.plusMonths(monthsPerPeriod - 1L).atEndOfMonth()
                if (end >= today) continue
                val cell = row[column(sector)] ?: continue
                val locator = "${table.sheet}!${cell.ref}"
                if (cell !is Cell.Number) {
                    problems += problem("seade.value", artifact, "Not a number: $cell", locator, series, start.atDay(1))
                    continue
                }
                read += start.atDay(1)
                candidates += ObservationCandidate(
                    series, ReferencePeriod(start.atDay(1), end), cell.value, ValueKind.OBSERVED,
                    listOf(Evidence(artifact.retrieval.id, EvidenceClaim.OBSERVATION_VALUE, locator)),
                )
            }
            if (read.isNotEmpty()) covers += StatedCoverage(series, read.first(), read.last())
        }
        return Interpretation(candidates, covers, problems)
    }

    private fun column(sector: SeadeSector) = Xlsx.columnIndex(if (book.frequency == Frequency.MONTHLY) sector.monthlyColumn else sector.quarterlyColumn)

    /** The first month of the period that [label] in column A names. */
    private fun periodMonth(label: String): Int? = if (book.frequency == Frequency.MONTHLY) {
        MONTHS.indexOf(label).takeIf { it >= 0 }?.plus(1)
    } else {
        QUARTERS.indexOf(label).takeIf { it >= 0 }?.let { it * 3 + 1 }
    }

    private fun name(period: YearMonth) = if (book.frequency == Frequency.MONTHLY) {
        "${MONTHS[period.monthValue - 1]} de ${period.year}"
    } else {
        "${QUARTERS[(period.monthValue - 1) / 3]} Trimestre de ${period.year}"
    }

    private companion object {
        const val HEADER_ROWS = 8
        const val BASE_YEAR = 2010
        val TOLERANCE = BigDecimal("0.000001")
        val SPACES = Regex("""\s+""")
        val YEAR = Regex("""\d{4}""")
        val QUARTERS = listOf("1º", "2º", "3º", "4º")
        val MONTHS = listOf(
            "Janeiro", "Fevereiro", "Março", "Abril", "Maio", "Junho", "Julho", "Agosto", "Setembro", "Outubro", "Novembro", "Dezembro",
        )
    }
}
