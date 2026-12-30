package observatorio.connectors

import java.math.BigDecimal
import java.net.URI
import java.text.Normalizer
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
import observatorio.knowledge.QualityDimension
import observatorio.knowledge.ReferencePeriod
import observatorio.knowledge.ReleaseStage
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

private val EPE = Source("epe", "EPE", "Empresa de Pesquisa Energética", "https://www.epe.gov.br")

/** The footer of the EPE's pages states CC BY 4.0. */
private val EPE_CONSUMPTION = Dataset(
    "epe-electricity-consumption", "EPE_CONSUMO", "Consumo mensal de energia elétrica por classe", EPE.id,
    "https://www.epe.gov.br/pt/publicacoes-dados-abertos/publicacoes/consumo-de-energia-eletrica", "CC BY 4.0",
)

private val EPE_FILES = Distribution("epe-electricity-consumption-files", EPE_CONSUMPTION.id, "Workbooks overwritten each month", EPE_CONSUMPTION.url)

internal val MEGAWATT_HOUR = MeasurementUnit("mwh", "Megawatt-hours", "MWh")
internal val CONSUMERS = MeasurementUnit("consumers", "Consumers", "consumers")

/** What one sheet counts. [total] is the label of its national row. A line in [optional] may be missing from a year. */
internal class EpeSheet(
    val name: String,
    val slug: String,
    val total: String,
    val title: String,
    val consumers: Boolean = false,
    val lines: List<EpePlace> = EPE_PLACES,
    val optional: Set<EpePlace> = emptySet(),
)

private const val REGIONS = "REGIÃO GEOGRÁFICA"
private const val SUBSYSTEMS = "SUBSISTEMA ELÉTRICO"
private const val CLASSES = "CLASSE"

/** One row of each year's block: the [label] under the heading [section], or above both headings if that is null. */
internal class EpePlace(val section: String?, val label: String?, val slug: String, val title: String, val dimensions: List<Dimension>)

private fun region(code: String, label: String, slug: String) =
    EpePlace(REGIONS, label, "-region-$slug", "$label region", listOf(Dimension("region", "ibge-region", code, label)))

/** Isolated systems are not one of the ONS subsystems, but the EPE lists them beside those, and the five add up to Brazil. */
private fun subsystem(code: String, label: String, slug: String, title: String = "$label subsystem") =
    EpePlace(SUBSYSTEMS, label, "-subsystem-$slug", title, listOf(Dimension("subsystem", "ons-subsystem", code, label)))

internal val EPE_PLACES = listOf(
    EpePlace(null, null, "", "Brazil", BRAZIL),
    region("1", "Norte", "north"),
    region("2", "Nordeste", "northeast"),
    region("3", "Sudeste", "southeast"),
    region("4", "Sul", "south"),
    region("5", "Centro-Oeste", "center-west"),
    subsystem("isolated", "Sistemas isolados", "isolated", "isolated systems"),
    subsystem("N", "Norte", "north"),
    subsystem("NE", "Nordeste", "northeast"),
    subsystem("SE", "Sudeste/C. Oeste", "southeast-center-west"),
    subsystem("S", "Sul", "south"),
)

/**
 * The sheets that are read. The sheets of consumers by class are left out: their national row has no label.
 * The first is the sum of the four that follow it.
 */
internal val EPE_SHEETS = listOf(
    EpeSheet("TOTAL", "total", "TOTAL BRASIL", "Electricity consumption from the grid"),
    EpeSheet("RESIDENCIAL", "residential", "TOTAL RESIDENCIAL", "Residential electricity consumption from the grid"),
    EpeSheet("INDUSTRIAL", "industrial", "TOTAL INDUSTRIAL", "Industrial electricity consumption from the grid"),
    EpeSheet("COMERCIAL", "commercial", "TOTAL COMERCIAL", "Commercial electricity consumption from the grid"),
    EpeSheet("OUTROS", "other", "TOTAL OUTROS", "Electricity consumption from the grid by other classes"),
    EpeSheet("CONSUMIDORES TOTAIS", "consumers", "NC TOTAIS", "Electricity consumers served by the grid", consumers = true),
)

internal fun epeSeriesId(sheet: EpeSheet, place: EpePlace) = "epe-consumption-${sheet.slug}${place.slug}"

/** The sheets of the captive and free markets also break Brazil down by class. */
private fun consumerClass(code: String, label: String) =
    EpePlace(CLASSES, label, "-$code", "Brazil, $code class", BRAZIL + Dimension("class", "epe-class", code, label))

private val RESIDENTIAL_CLASS = consumerClass("residential", "Residencial")
private val MARKET_LINES =
    EPE_PLACES + RESIDENTIAL_CLASS + consumerClass("industrial", "Industrial") + consumerClass("commercial", "Comercial") + consumerClass("other", "Outros")

/** The free market has no residential consumers, and no isolated systems, in many years: those rows are blank. */
internal val EPE_MARKET_SHEETS = listOf(
    EpeSheet("CATIVO", "captive", "TOTAL CATIVO", "Electricity consumption from the grid in the captive market", lines = MARKET_LINES),
    EpeSheet(
        "LIVRE", "free", "TOTAL LIVRE", "Electricity consumption from the grid in the free market", lines = MARKET_LINES,
        optional = setOf(RESIDENTIAL_CLASS, EPE_PLACES.single { it.slug == "-subsystem-isolated" }),
    ),
)

/** A sheet with a line for each state. [of] is the sheet by region that counts the same thing. */
internal class EpeStateSheet(val name: String, val of: EpeSheet)

/** The first is the sum of the four that follow it. The consumers sheets by state are not read. */
internal val EPE_STATE_SHEETS = listOf("CONSUMO", "CONSUMO RESIDENCIAL", "CONSUMO INDUSTRIAL", "CONSUMO COMERCIAL", "CONSUMO OUTROS")
    .mapIndexed { i, name -> EpeStateSheet("$name POR UF", EPE_SHEETS[i]) }

/**
 * The captive and free markets by state. A state has empty cells in the free market's sheet for months, in Roraima's case
 * for all but the last three.
 */
internal val EPE_MARKET_STATE_SHEETS = listOf("CONSUMO CATIVO POR UF", "CONSUMO LIVRE POR UF")
    .mapIndexed { i, name -> EpeStateSheet(name, EPE_MARKET_SHEETS[i]) }

internal fun epeStateSeriesId(sheet: EpeStateSheet, state: String) = "epe-consumption-${sheet.of.slug}-uf$state"

private fun unaccented(name: String) = Normalizer.normalize(name, Normalizer.Form.NFD).replace(Regex("""\p{Mn}"""), "")

/** These sheets write the states without their accents. */
private val EPE_STATES = STATES.associate { (code, name) -> unaccented(name) to code }

/** The Energy Research Office's monthly electricity consumption. */
internal fun epe(
    workbook: String = "https://www.epe.gov.br/sites-pt/publicacoes-dados-abertos/publicacoes/Documents/CONSUMO%20MENSAL%20DE%20ENERGIA%20EL%c3%89TRICA%20POR%20CLASSE.xlsx",
): PortfolioPart {
    fun series(id: String, externalCode: String, title: String, sheet: EpeSheet, dimensions: List<Dimension>) = Series(
        id, externalCode, title, "electricity-${sheet.slug}", EPE_CONSUMPTION.id, Frequency.MONTHLY, Transformation.NONE,
        if (sheet.consumers) CONSUMERS else MEGAWATT_HOUR, dimensions,
    )
    val names = STATES.toMap()
    val series = (EPE_SHEETS + EPE_MARKET_SHEETS).flatMap { sheet ->
        sheet.lines.map { place ->
            series(epeSeriesId(sheet, place), "${sheet.slug}${place.slug}", "${sheet.title}, ${place.title}", sheet, place.dimensions)
        }
    } + (EPE_STATE_SHEETS + EPE_MARKET_STATE_SHEETS).flatMap { states ->
        EPE_STATES.values.map { code ->
            val name = names.getValue(code)
            val geography = listOf(Dimension.geography(GeographyScheme.STATE, code, name))
            series(epeStateSeriesId(states, code), "${states.of.slug}-uf$code", "${states.of.title}, $name", states.of, geography)
        }
    }
    // The delay is our estimate from the workbook's own dates, not a calendar the EPE announces.
    val descriptors = series.map {
        SeriesDescriptor(
            it.id, EPE_FILES.id, EveryMonths.MONTHLY, AfterPeriodEnds(Duration.ofDays(30), Duration.ofDays(75), KNOWLEDGE_ZONE),
            HistoricalCoverage(LocalDate.of(2004, 1, 1)), RevisionPolicy(RevisionScope.Everything, Duration.ofDays(30)), Duration.ofHours(12),
        )
    }
    return PortfolioPart(
        sources = listOf(EPE),
        datasets = listOf(EPE_CONSUMPTION),
        distributions = listOf(EPE_FILES),
        indicators = (EPE_SHEETS + EPE_MARKET_SHEETS).map {
            Indicator(
                "electricity-${it.slug}", "ELECTRICITY_${it.slug.uppercase()}", it.title, EPE.id,
                if (it.consumers) "Number of consumers in the month (sheet ${it.name})" else "Energy consumed from the grid in the month, in MWh (sheet ${it.name})",
            )
        },
        series = series,
        services = listOf(EpeConsumptionService(EPE_CONSUMPTION, EPE_FILES, descriptors, URI(workbook))),
    )
}

/**
 * The EPE's workbook of monthly consumption by class: one address, overwritten each month, with the history from 2004.
 *
 * - A sheet by region holds one block per year, the latest first: a row with the year, a row with the months, then the
 *   national row, five regions and five electrical subsystems. A year marked `*` is preliminary. The sheets of the
 *   captive and free markets add four classes.
 * - A sheet by state holds one table: a column per month from January 2004, under its year, with the sum of the states
 *   and then one row per state. It may end a month before the sheets by region. The sum is not read as a series.
 * - A sheet that differs from this anywhere gives nothing, and says so. The other sheets are still read.
 * - An empty cell, or one with empty text, is no value.
 * - The yearly column is not read.
 */
internal class EpeConsumptionService(
    dataset: Dataset,
    private val distribution: Distribution,
    series: List<SeriesDescriptor>,
    private val workbook: URI,
) : SourceService {
    override val interpreter = Interpreter("epe-consumption", "3")
    override val datasets = listOf(DatasetDescriptor(dataset, listOf(DistributionDescriptor(distribution)), series))
    private val seriesIds = series.map { it.seriesId }

    override fun plan(need: SyncNeed) = listOf(RequestGroup(seriesIds, need.from, need.to, listOf(SourceRequest(distribution.id, workbook))))

    override fun interpret(artifacts: List<Artifact>): Interpretation {
        val artifact = artifacts.single()
        val book = try {
            Xlsx.read(artifact.bytes)
        } catch (e: UnreadableWorkbook) {
            return Interpretation(emptyList(), emptyList(), listOf(problem("epe.layout", artifact, "Not a readable workbook: ${e.message}")))
        }
        val problems = mutableListOf<Finding>()
        val values = mutableMapOf<String, List<Value>>()
        fun sheet(name: String, parse: (Sheet) -> Map<String, List<Value>>) {
            try {
                val sheet = book.sheet(name) ?: throw Unexpected("No sheet '$name'")
                parse(sheet).forEach { (series, found) -> values[series] = found.sortedBy { it.month } }
            } catch (e: Unexpected) {
                problems += problem("epe.layout", artifact, e.message!!, e.locator)
            }
        }
        for (wanted in EPE_SHEETS + EPE_MARKET_SHEETS) {
            sheet(wanted.name) { read(it, wanted).mapKeys { (place, _) -> epeSeriesId(wanted, place) } }
        }
        for (wanted in EPE_STATE_SHEETS + EPE_MARKET_STATE_SHEETS) {
            sheet(wanted.name) { readStates(it).mapKeys { (state, _) -> epeStateSeriesId(wanted, state) } }
        }
        problems += sums(artifact, values)
        val candidates = values.flatMap { (series, found) ->
            found.map {
                ObservationCandidate(
                    series, ReferencePeriod.month(it.month), it.value, ValueKind.OBSERVED,
                    listOf(Evidence(artifact.retrieval.id, EvidenceClaim.OBSERVATION_VALUE, it.locator)),
                    if (it.preliminary) ReleaseStage.PROVISIONAL else ReleaseStage.UNSPECIFIED,
                )
            }
        }
        val covers = values.filterValues { it.isNotEmpty() }.map { (series, found) -> StatedCoverage(series, found.first().month.atDay(1), found.last().month.atDay(1)) }
        return Interpretation(candidates, covers, problems)
    }

    private class Value(val month: YearMonth, val value: BigDecimal, val locator: String, val preliminary: Boolean)

    private class Unexpected(message: String, val locator: String? = null) : Exception(message)

    /** The whole sheet, or [Unexpected]. */
    private fun read(sheet: Sheet, wanted: EpeSheet): Map<EpePlace, List<Value>> {
        val title = if (wanted.consumers) CONSUMERS_TITLE else ENERGY_TITLE
        if (sheet[1, 1].text() != PUBLISHER || sheet[2, 1].text() != title) sheet.refuse("not '$title'", "A2")
        // Consumption has a column for the year after December. The number of consumers has none.
        val last = if (wanted.consumers) 13 else 14

        val headers = sheet.rows.filter { it[2].text() == MONTHS.first() }.map { it.index }
        if (headers.isEmpty()) sheet.refuse("no row of months")
        val years = headers.map { header ->
            val row = sheet.row(header)!!
            val months = (2..13).map { row[it].text() }
            if (months != MONTHS || row[1].text() != "" || row[14].text() != (if (wanted.consumers) "" else "ANO")) sheet.refuse("row $header is not the twelve months", "B$header")
            val year = YEAR.matchEntire(sheet[header - 1, 2].text()) ?: sheet.refuse("no year above the months of row $header", "B${header - 1}")
            val number = year.groupValues[1].toInt()
            // Merged or repeated, the rest of the row must not name another year.
            sheet.row(header - 1)!!.cells.filter { it.column > 2 && !it.isBlank() }.forEach {
                if (YEAR.matchEntire(it.text())?.groupValues?.get(1)?.toInt() != number) sheet.refuse("two years in one row", it.ref)
            }
            number to (year.groupValues[2] == "*")
        }
        if (years.map { it.first } != (years.first().first downTo FIRST_YEAR).toList()) sheet.refuse("the years do not run down to $FIRST_YEAR without a gap: ${years.map { it.first }}")

        val found = wanted.lines.associateWith { mutableListOf<Value>() }
        sheet.rows.firstOrNull { it.index > 3 && it.index < headers.first() - 1 }?.let { sheet.refuse("row ${it.index} is above the first year", it.cells.first().ref) }
        headers.forEachIndexed { block, header ->
            val (year, preliminary) = years[block]
            val end = headers.getOrNull(block + 1)?.minus(1) ?: (Position.MAX_ROW + 1)
            val seen = mutableSetOf<EpePlace>()
            var section: String? = null
            for (row in sheet.rows.filter { it.index in header + 1 until end }) {
                val label = row[1].text()
                val values = row.cells.filter { it.column > 1 && !it.isBlank() }
                if (values.isEmpty()) {
                    val heading = wanted.lines.any { it.section == label }
                    if (heading) section = label
                    if (heading || label == "" || label.startsWith(FOOTNOTE)) continue
                }
                // The national row is the only one above the headings, and the only one known by its own label.
                val place = wanted.lines.singleOrNull { it.section == section && label == (it.label ?: wanted.total) }
                    ?: sheet.refuse("row ${row.index} is not a line we know: '$label'", "A${row.index}")
                if (!seen.add(place)) sheet.refuse("'$label' appears twice in $year", "A${row.index}")
                for (cell in values) {
                    if (cell.column > last) sheet.refuse("a value outside the columns of row $header", cell.ref)
                    if (cell !is Cell.Number) sheet.refuse("not a number: ${cell.text()}", cell.ref)
                    if (cell.column <= 13) found.getValue(place) += Value(YearMonth.of(year, cell.column - 1), cell.value, "${sheet.name}!${cell.ref}", preliminary)
                }
            }
            val lacking = wanted.lines.filter { it !in seen && it !in wanted.optional }
            if (lacking.isNotEmpty()) sheet.refuse("$year lacks ${lacking.joinToString { it.label ?: wanted.total }}", "B${header - 1}")
        }
        return found
    }

    /** A sheet by state: the whole sheet by IBGE code, or [Unexpected]. */
    private fun readStates(sheet: Sheet): Map<String, List<Value>> {
        if (sheet[1, 1].text() != PUBLISHER || sheet[2, 1].text() != ENERGY_TITLE) sheet.refuse("not '$ENERGY_TITLE'", "A2")
        val header = sheet.rows.singleOrNull { it[2].text() == MONTHS.first() }?.index ?: sheet.refuse("not one row of months")
        sheet.rows.firstOrNull { it.index > 3 && it.index < header - 1 }?.let { sheet.refuse("row ${it.index} is above the years", it.cells.first().ref) }

        val months = sheet.row(header)!!.cells.filter { !it.isBlank() }
        val preliminary = mutableMapOf<Int, Boolean>()
        months.forEachIndexed { i, cell ->
            val column = i + 2
            if (cell.column != column || cell.text() != MONTHS[i % 12]) sheet.refuse("the months do not follow one another", cell.ref)
            val year = YEAR.matchEntire(sheet[header - 1, column].text())
            if (year == null || year.groupValues[1].toInt() != FIRST_YEAR + i / 12) sheet.refuse("not the year ${FIRST_YEAR + i / 12}", Position(header - 1, column).toString())
            val starred = year.groupValues[2] == "*"
            if (preliminary.getOrPut(FIRST_YEAR + i / 12) { starred } != starred) sheet.refuse("a year both preliminary and not", Position(header - 1, column).toString())
        }
        sheet.row(header - 1)!!.cells.firstOrNull { !it.isBlank() && it.column !in 2..months.size + 1 }?.let { sheet.refuse("a year without a month", it.ref) }

        val found = mutableMapOf<String, List<Value>>()
        var summed = false
        for (row in sheet.rows.filter { it.index > header }) {
            val label = row[1].text()
            val values = row.cells.filter { it.column > 1 && !it.isBlank() }
            if (values.isEmpty() && (label == "" || label.startsWith(NOTE))) continue
            val state = EPE_STATES[label]
            when {
                label == STATES_TOTAL && !summed -> summed = true
                state == null || state in found -> sheet.refuse("row ${row.index} is not a line we know, or is there twice: '$label'", "A${row.index}")
            }
            val read = values.map { cell ->
                if (cell.column > months.size + 1) sheet.refuse("a value outside the columns of row $header", cell.ref)
                if (cell !is Cell.Number) sheet.refuse("not a number: ${cell.text()}", cell.ref)
                val month = YearMonth.of(FIRST_YEAR, 1).plusMonths(cell.column - 2L)
                Value(month, cell.value, "${sheet.name}!${cell.ref}", preliminary.getValue(month.year))
            }
            if (state != null) found[state] = read
        }
        if (!summed) sheet.refuse("no row '$STATES_TOTAL'")
        val lacking = EPE_STATES.filterValues { it !in found }.keys
        if (lacking.isNotEmpty()) sheet.refuse("lacks ${lacking.joinToString()}")
        return found
    }

    private fun Sheet.refuse(message: String, ref: String? = null): Nothing =
        throw Unexpected("Sheet '$name': $message", ref?.let { "$name!$it" })

    private fun Cell?.text() = (this as? Cell.Text)?.value?.trim().orEmpty()

    private fun Cell.isBlank() = this is Cell.Text && value.isBlank()

    /**
     * In the workbook we have seen, the four classes add up to the total, for Brazil, each part of it and each state,
     * and the captive and free markets add up to it too, for Brazil, each part of it and each state.
     */
    private fun sums(artifact: Artifact, values: Map<String, List<Value>>): List<Finding> {
        fun check(total: String, parts: List<String>, what: String): List<Finding> {
            val others = parts.map { series -> values[series].orEmpty().associateBy { it.month } }
            return values[total].orEmpty().mapNotNull { stated ->
                val sum = others.map { it[stated.month] ?: return@mapNotNull null }.sumOf { it.value }
                if ((sum - stated.value).abs() <= TOLERANCE) return@mapNotNull null
                problem("epe.identity", artifact, "The $what add to $sum, but the total says ${stated.value}", stated.locator, total, stated.month.atDay(1))
                    .copy(dimension = QualityDimension.CONSISTENCY, severity = Severity.WARNING)
            }
        }
        val energy = EPE_SHEETS.filterNot { it.consumers }
        val total = energy.first()
        return EPE_PLACES.flatMap { place ->
            check(epeSeriesId(total, place), energy.drop(1).map { epeSeriesId(it, place) }, "classes") +
                check(epeSeriesId(total, place), EPE_MARKET_SHEETS.map { epeSeriesId(it, place) }, "captive and free markets")
        } + EPE_STATES.values.flatMap { state ->
            val stated = epeStateSeriesId(EPE_STATE_SHEETS.first(), state)
            check(stated, EPE_STATE_SHEETS.drop(1).map { epeStateSeriesId(it, state) }, "classes") +
                check(stated, EPE_MARKET_STATE_SHEETS.map { epeStateSeriesId(it, state) }, "captive and free markets")
        }
    }

    private companion object {
        const val PUBLISHER = "Empresa de Pesquisa Energética - EPE"
        const val ENERGY_TITLE = "Consumo de energia elétrica na rede (MWh)"
        const val CONSUMERS_TITLE = "Número de consumidores de energia elétrica atendidos pela rede"
        const val FOOTNOTE = "*Dados preliminares"
        const val NOTE = "Nota:"
        const val STATES_TOTAL = "TOTAL POR UF"
        const val FIRST_YEAR = 2004
        val YEAR = Regex("""(\d{4})(\*?)""")
        val MONTHS = listOf("JAN", "FEV", "MAR", "ABR", "MAI", "JUN", "JUL", "AGO", "SET", "OUT", "NOV", "DEZ")

        /** One MWh: far above the rounding seen in the file, far below any consumption. */
        val TOLERANCE: BigDecimal = BigDecimal.ONE
    }
}
