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

/** What one sheet counts. [total] is the label of its national row. */
internal class EpeSheet(val name: String, val slug: String, val total: String, val title: String, val consumers: Boolean = false)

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

private const val REGIONS = "REGIÃO GEOGRÁFICA"
private const val SUBSYSTEMS = "SUBSISTEMA ELÉTRICO"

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

internal fun epeSeriesId(sheet: EpeSheet, place: EpePlace) = "epe-consumption-${sheet.slug}${place.slug}"

/** The Energy Research Office's monthly electricity consumption. */
internal fun epe(
    workbook: String = "https://www.epe.gov.br/sites-pt/publicacoes-dados-abertos/publicacoes/Documents/CONSUMO%20MENSAL%20DE%20ENERGIA%20EL%c3%89TRICA%20POR%20CLASSE.xlsx",
): PortfolioPart {
    val series = EPE_SHEETS.flatMap { sheet ->
        EPE_PLACES.map { place ->
            Series(
                epeSeriesId(sheet, place), "${sheet.slug}${place.slug}", "${sheet.title}, ${place.title}", "electricity-${sheet.slug}",
                EPE_CONSUMPTION.id, Frequency.MONTHLY, Transformation.NONE, if (sheet.consumers) CONSUMERS else MEGAWATT_HOUR, place.dimensions,
            )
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
        indicators = EPE_SHEETS.map {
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
 * - A sheet holds one block per year, the latest first: a row with the year, a row with the months, then the national
 *   row, five regions and five electrical subsystems. A year marked `*` is preliminary.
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
    override val interpreter = Interpreter("epe-consumption", "1")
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
        for (wanted in EPE_SHEETS) {
            try {
                val sheet = book.sheet(wanted.name) ?: throw Unexpected("No sheet '${wanted.name}'")
                read(sheet, wanted).forEach { (place, found) -> values[epeSeriesId(wanted, place)] = found.sortedBy { it.month } }
            } catch (e: Unexpected) {
                problems += problem("epe.layout", artifact, e.message!!, e.locator)
            }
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
        fun refuse(message: String, ref: String? = null): Nothing =
            throw Unexpected("Sheet '${sheet.name}': $message", ref?.let { "${sheet.name}!$it" })

        fun Cell?.text() = (this as? Cell.Text)?.value?.trim().orEmpty()
        fun Cell.isBlank() = this is Cell.Text && value.isBlank()

        val title = if (wanted.consumers) CONSUMERS_TITLE else ENERGY_TITLE
        if (sheet[1, 1].text() != PUBLISHER || sheet[2, 1].text() != title) refuse("not '$title'", "A2")
        // Consumption has a column for the year after December. The number of consumers has none.
        val last = if (wanted.consumers) 13 else 14

        val headers = sheet.rows.filter { it[2].text() == MONTHS.first() }.map { it.index }
        if (headers.isEmpty()) refuse("no row of months")
        val years = headers.map { header ->
            val row = sheet.row(header)!!
            val months = (2..13).map { row[it].text() }
            if (months != MONTHS || row[1].text() != "" || row[14].text() != (if (wanted.consumers) "" else "ANO")) refuse("row $header is not the twelve months", "B$header")
            val year = YEAR.matchEntire(sheet[header - 1, 2].text()) ?: refuse("no year above the months of row $header", "B${header - 1}")
            val number = year.groupValues[1].toInt()
            // Merged or repeated, the rest of the row must not name another year.
            sheet.row(header - 1)!!.cells.filter { it.column > 2 && !it.isBlank() }.forEach {
                if (YEAR.matchEntire(it.text())?.groupValues?.get(1)?.toInt() != number) refuse("two years in one row", it.ref)
            }
            number to (year.groupValues[2] == "*")
        }
        if (years.map { it.first } != (years.first().first downTo FIRST_YEAR).toList()) refuse("the years do not run down to $FIRST_YEAR without a gap: ${years.map { it.first }}")

        val found = EPE_PLACES.associateWith { mutableListOf<Value>() }
        sheet.rows.firstOrNull { it.index > 3 && it.index < headers.first() - 1 }?.let { refuse("row ${it.index} is above the first year", it.cells.first().ref) }
        headers.forEachIndexed { block, header ->
            val (year, preliminary) = years[block]
            val end = headers.getOrNull(block + 1)?.minus(1) ?: (Position.MAX_ROW + 1)
            val seen = mutableSetOf<EpePlace>()
            var section: String? = null
            for (row in sheet.rows.filter { it.index in header + 1 until end }) {
                val label = row[1].text()
                val values = row.cells.filter { it.column > 1 && !it.isBlank() }
                if (values.isEmpty()) {
                    if (label == REGIONS || label == SUBSYSTEMS) section = label
                    if (label == REGIONS || label == SUBSYSTEMS || label == "" || label.startsWith(FOOTNOTE)) continue
                }
                // The national row is the only one above the headings, and the only one known by its own label.
                val place = EPE_PLACES.singleOrNull { it.section == section && label == (it.label ?: wanted.total) }
                    ?: refuse("row ${row.index} is not a line we know: '$label'", "A${row.index}")
                if (!seen.add(place)) refuse("'$label' appears twice in $year", "A${row.index}")
                for (cell in values) {
                    if (cell.column > last) refuse("a value outside the columns of row $header", cell.ref)
                    if (cell !is Cell.Number) refuse("not a number: ${cell.text()}", cell.ref)
                    if (cell.column <= 13) found.getValue(place) += Value(YearMonth.of(year, cell.column - 1), cell.value, "${sheet.name}!${cell.ref}", preliminary)
                }
            }
            if (seen.size != EPE_PLACES.size) refuse("$year lacks ${EPE_PLACES.filter { it !in seen }.joinToString { it.label ?: wanted.total }}", "B${header - 1}")
        }
        return found
    }

    /** The four classes add up to the total in the workbook we have seen, for Brazil and for each part of it. */
    private fun sums(artifact: Artifact, values: Map<String, List<Value>>): List<Finding> = EPE_PLACES.flatMap { place ->
        val (total, classes) = EPE_SHEETS.filterNot { it.consumers }.map { sheet -> values[epeSeriesId(sheet, place)].orEmpty().associateBy { it.month } }
            .let { it.first() to it.drop(1) }
        total.mapNotNull { (month, stated) ->
            val parts = classes.map { it[month] ?: return@mapNotNull null }
            val sum = parts.sumOf { it.value }
            if ((sum - stated.value).abs() <= TOLERANCE) return@mapNotNull null
            problem("epe.identity", artifact, "The classes add to $sum, but the total says ${stated.value}", stated.locator, epeSeriesId(EPE_SHEETS.first(), place), month.atDay(1))
                .copy(dimension = QualityDimension.CONSISTENCY, severity = Severity.WARNING)
        }
    }

    private companion object {
        const val PUBLISHER = "Empresa de Pesquisa Energética - EPE"
        const val ENERGY_TITLE = "Consumo de energia elétrica na rede (MWh)"
        const val CONSUMERS_TITLE = "Número de consumidores de energia elétrica atendidos pela rede"
        const val FOOTNOTE = "*Dados preliminares"
        const val FIRST_YEAR = 2004
        val YEAR = Regex("""(\d{4})(\*?)""")
        val MONTHS = listOf("JAN", "FEV", "MAR", "ABR", "MAI", "JUN", "JUL", "AGO", "SET", "OUT", "NOV", "DEZ")

        /** One MWh: far above the rounding seen in the file, far below any consumption. */
        val TOLERANCE: BigDecimal = BigDecimal.ONE
    }
}
