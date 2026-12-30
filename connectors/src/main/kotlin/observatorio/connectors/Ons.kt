package observatorio.connectors

import java.net.URI
import java.time.Duration
import java.time.LocalDate
import java.time.format.DateTimeFormatter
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
import observatorio.knowledge.Source
import observatorio.knowledge.Transformation
import observatorio.knowledge.ValueKind
import observatorio.source.AfterPeriodEnds
import observatorio.source.Artifact
import observatorio.source.DatasetDescriptor
import observatorio.source.DistributionDescriptor
import observatorio.source.EveryDay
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

private val ONS = Source("ons", "ONS", "Operador Nacional do Sistema Elétrico", "https://www.ons.org.br")

/** The portal says "Creative Commons Atribuição" (cc-by) without a version. */
private const val ONS_LICENSE = "CC BY"

/** How far into a year its file may still not exist. Our allowance: the ONS states no date. */
private const val NEW_YEAR_DAYS = 31

private val ONS_LOAD = Dataset(
    "ons-daily-load", "ONS_CARGA_DIARIA", "Carga de Energia Diária", ONS.id, "https://dados.ons.org.br/dataset/carga-energia", ONS_LICENSE,
)
private val ONS_STORED_ENERGY = Dataset(
    "ons-daily-stored-energy", "ONS_EAR_DIARIO", "EAR Diário por Subsistema", ONS.id, "https://dados.ons.org.br/dataset/ear-diario-por-subsistema", ONS_LICENSE,
)

internal val AVERAGE_MEGAWATT = MeasurementUnit("mw-average", "Average megawatts", "MWmed")
internal val MEGAWATT_MONTH = MeasurementUnit("mw-month", "Megawatt-months", "MWmês")

/** One column that is read. [code] names it in the IDs of its series, and [description] quotes the ONS's data dictionary. */
internal class OnsMeasure(val column: String, val code: String, val unit: MeasurementUnit, val title: String, val description: String)

/** One dataset: a file per year, named [prefix] and the year. [header] is the whole first line and [day] the column of the date. */
internal class OnsFiles(
    val dataset: Dataset,
    val interpreter: String,
    val folder: String,
    val prefix: String,
    val header: List<String>,
    val day: String,
    val measures: List<OnsMeasure>,
)

// The headers are the only ones seen: load in 2000, 2001, 2008, 2012 to 2015, 2018, 2021, 2023, 2025 and 2026, stored energy
// in 2000, 2008, 2013, 2021 and 2026. The other years were not looked at. A different header is refused.
internal val ONS_FILES = listOf(
    OnsFiles(
        ONS_LOAD, "ons-daily-load", "carga_energia_di", "CARGA_ENERGIA_",
        listOf("id_subsistema", "nom_subsistema", "din_instante", "val_cargaenergiamwmed"), "din_instante",
        listOf(
            OnsMeasure(
                "val_cargaenergiamwmed", "load", AVERAGE_MEGAWATT, "Electricity load",
                "\"Valor da Carga de Energia, em MWmed\": the average power over the day, so 24 times it is the day's energy in MWh. " +
                    "Not comparable over its whole length: until February 2021 it is the load served by plants the ONS dispatches or schedules, " +
                    "from March 2021 it adds forecast generation of other plants, and from 29 April 2023 estimated distributed generation",
            ),
        ),
    ),
    OnsFiles(
        ONS_STORED_ENERGY, "ons-daily-stored-energy", "ear_subsistema_di", "EAR_DIARIO_SUBSISTEMA_",
        listOf("id_subsistema", "nom_subsistema", "ear_data", "ear_max_subsistema", "ear_verif_subsistema_mwmes", "ear_verif_subsistema_percentual"), "ear_data",
        listOf(
            OnsMeasure(
                "ear_verif_subsistema_percentual", "ear-percent", Units.percent, "Stored energy in reservoirs, share of capacity",
                "\"Valor de EAR verificada no dia por subsistema na unidade de medida %\": stored energy as a percentage of the maximum. It can exceed 100",
            ),
            OnsMeasure(
                "ear_verif_subsistema_mwmes", "ear-mwmonth", MEGAWATT_MONTH, "Stored energy in reservoirs",
                "\"Valor de EAR verificada no dia por subsistema na unidade de medida MWmês\": the energy that the water in the reservoirs could generate, " +
                    "there and in every plant downstream. One MWmês is one megawatt sustained for a month",
            ),
            OnsMeasure(
                "ear_max_subsistema", "ear-capacity", MEGAWATT_MONTH, "Maximum stored energy in reservoirs",
                "\"Valor de EAR máxima por subsistema na unidade de medida MWmês\": the stored energy if every reservoir were full. " +
                    "One MWmês is one megawatt sustained for a month",
            ),
        ),
    ),
)

/** The electrical subsystems by the ONS's code, with the labels the EPE's series already use. */
internal val ONS_SUBSYSTEMS = listOf("N" to "Norte", "NE" to "Nordeste", "SE" to "Sudeste/C. Oeste", "S" to "Sul")
    .associate { (code, label) -> code to Dimension("subsystem", "ons-subsystem", code, label) }

internal fun onsSeriesId(measure: OnsMeasure, subsystem: String) = "ons-${measure.code}-${subsystem.lowercase()}"

/** Daily load and stored energy by subsystem, from the national grid operator's open data. */
internal fun ons(url: String = "https://ons-aws-prod-opendata.s3.amazonaws.com/dataset"): PortfolioPart {
    val distributions = ONS_FILES.associateWith { Distribution("${it.dataset.id}-files", it.dataset.id, "One CSV file per year", "$url/${it.folder}") }
    val series = ONS_FILES.associateWith { files ->
        files.measures.flatMap { measure ->
            ONS_SUBSYSTEMS.map { (code, dimension) ->
                Series(
                    onsSeriesId(measure, code), "$code/${measure.column}", "${measure.title}, ${dimension.label} subsystem", "ons-${measure.code}",
                    files.dataset.id, Frequency.DAILY, Transformation.NONE, measure.unit, listOf(dimension),
                )
            }
        }
    }
    // The delay is our estimate. The ONS says only that files are updated daily and that values may change after they are
    // published. How far back they change is our assumption: files of long past years have been rewritten too.
    fun descriptor(series: Series, distribution: Distribution) = SeriesDescriptor(
        series.id, distribution.id, EveryDay, AfterPeriodEnds(Duration.ofDays(1), Duration.ofDays(3), KNOWLEDGE_ZONE),
        HistoricalCoverage(LocalDate.of(2000, 1, 1)), RevisionPolicy(RevisionScope.Latest(45), Duration.ofDays(7)), Duration.ofHours(12),
    )
    return PortfolioPart(
        sources = listOf(ONS),
        datasets = ONS_FILES.map { it.dataset },
        distributions = distributions.values.toList(),
        indicators = ONS_FILES.flatMap { it.measures }.map {
            Indicator("ons-${it.code}", "ONS_${it.code.uppercase().replace('-', '_')}", it.title, ONS.id, it.description)
        },
        series = series.values.flatten(),
        services = ONS_FILES.map { files ->
            val distribution = distributions.getValue(files)
            OnsService(files, distribution, series.getValue(files).map { descriptor(it, distribution) })
        },
    )
}

/**
 * Daily files of the ONS: one per year, with a line per day and subsystem.
 *
 * - A file cannot be had in part, so the window is kept in the fragment of its address, which is never sent. Lines of
 *   other days of the year are not read.
 * - A line without a value says nothing. The dictionary allows none, but there are some, and one of them repeats a day
 *   that has a value (load, 2013-02-02).
 * - The file of the current year ends at the latest day published. Nothing is claimed about the days after it.
 */
internal class OnsService(private val files: OnsFiles, private val distribution: Distribution, series: List<SeriesDescriptor>) : SourceService {
    override val interpreter = Interpreter(files.interpreter, "1")
    override val datasets = listOf(DatasetDescriptor(files.dataset, listOf(DistributionDescriptor(distribution)), series))
    private val seriesIds = series.map { it.seriesId }
    private val address = Regex("""/${files.prefix}(\d{4})\.csv#from=([\d-]+)&to=([\d-]+)$""")
    private val dayIndex = files.header.indexOf(files.day)

    override fun plan(need: SyncNeed): List<RequestGroup> = (need.from.year..need.to.year).map { year ->
        val from = maxOf(need.from, LocalDate.of(year, 1, 1))
        val to = minOf(need.to, LocalDate.of(year, 12, 31))
        RequestGroup(seriesIds, from, to, listOf(SourceRequest(distribution.id, URI("${distribution.url}/${files.prefix}$year.csv#from=$from&to=$to"), answers = setOf(200, 404))))
    }

    private class Row(val line: Int, val day: LocalDate, val subsystem: String, val cells: Map<OnsMeasure, String>)

    override fun interpret(artifacts: List<Artifact>): Interpretation {
        val artifact = artifacts.single()
        val (year, from, to) = checkNotNull(address.find(artifact.retrieval.requestUrl)) { "Not a request for a yearly file" }.destructured
        val window = LocalDate.parse(from)..LocalDate.parse(to)
        val text = artifact.text()
        // The file of a year appears some days into it: on 2026-12-30 there was none for 2027. Until then there is
        // nothing to read and nothing is claimed. A missing file for any other window is a fault.
        if (artifact.retrieval.httpStatus == 404) {
            val notYet = "NoSuchKey" in text && window.endInclusive.dayOfYear <= NEW_YEAR_DAYS
            return if (notYet) Interpretation(emptyList(), emptyList()) else unusable("ons.not-found", artifact, "There is no file for $year")
        }
        val lines = text.removeSuffix("\n").split("\n")
        if (lines.first().split(";") != files.header) return unusable("ons.layout", artifact, "Not the known columns")
        // Every file seen ends its last line. Without that, the last number may have been cut short.
        if (!text.endsWith("\n") || lines.size == 1) return Interpretation(emptyList(), emptyList(), listOf(problem("ons.layout", artifact, "The file is cut short")))

        val problems = mutableListOf<Finding>()
        val rows = lines.withIndex().drop(1).mapNotNull { (index, content) ->
            val line = index + 1
            val cells = content.split(";")
            val day = cells.getOrNull(dayIndex)?.let(::day)
            fun refuse(rule: String, message: String): Row? {
                problems += problem("ons.$rule", artifact, "$message: ${content.take(200)}", "line=$line", period = day)
                return null
            }
            val subsystem = cells.first().trim()
            when {
                day == null -> refuse("date", "No readable date")
                day.year != year.toInt() -> refuse("year", "A day of another year than $year")
                day !in window -> null
                cells.size != files.header.size -> refuse("columns", "Not ${files.header.size} columns")
                subsystem !in ONS_SUBSYSTEMS -> refuse("subsystem", "Unknown subsystem '$subsystem'")
                else -> Row(line, day, subsystem, files.measures.associateWith { cells[files.header.indexOf(it.column)] })
            }
        }

        val candidates = files.measures.flatMap { measure ->
            rows.filter { it.cells.getValue(measure).isNotEmpty() }.groupBy { it.subsystem to it.day }.mapNotNull { (key, stated) ->
                val series = onsSeriesId(measure, key.first)
                val row = stated.first()
                val locator = "line=${row.line}&column=${measure.column}"
                val value = number(row.cells.getValue(measure))
                fun refuse(rule: String, message: String): ObservationCandidate? {
                    problems += problem("ons.$rule", artifact, message, locator, series, key.second)
                    return null
                }
                when {
                    stated.size > 1 -> refuse("duplicate", "${key.second} is stated on lines ${stated.joinToString { "${it.line}" }}")
                    value == null -> refuse("value", "No readable value: ${row.cells.getValue(measure).take(200)}")
                    // The dictionary says that no column can be zero or negative.
                    value.signum() <= 0 -> refuse("value", "Not a positive value: $value")
                    else -> ObservationCandidate(
                        series, ReferencePeriod.day(key.second), value, ValueKind.OBSERVED,
                        listOf(Evidence(artifact.retrieval.id, EvidenceClaim.OBSERVATION_VALUE, locator)),
                    )
                }
            }
        }
        val covers = files.measures.flatMap { measure ->
            rows.groupBy({ it.subsystem }, { it.day }).map { (subsystem, days) -> StatedCoverage(onsSeriesId(measure, subsystem), days.min(), days.max()) }
        }
        return Interpretation(candidates, covers, problems)
    }

    private companion object {
        /**
         * Dates as seen. Load has a time in 2013: midnight, and one second past it on one line without a value. It has none
         * in any other year we looked at, and neither does stored energy.
         */
        val DAY = Regex("""(\d{4}-\d{2}-\d{2})(?: 00:00:0[01])?""")

        fun day(text: String): LocalDate? =
            DAY.matchEntire(text)?.let { runCatching { LocalDate.parse(it.groupValues[1], DateTimeFormatter.ISO_LOCAL_DATE) }.getOrNull() }
    }
}
