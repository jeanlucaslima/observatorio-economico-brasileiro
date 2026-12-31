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
import observatorio.knowledge.ReferencePeriod
import observatorio.knowledge.Series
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

internal val ANAC = Source("anac", "ANAC", "Agência Nacional de Aviação Civil", "https://www.gov.br/anac")

private const val ANAC_PAGE = "https://www.gov.br/anac/pt-br/assuntos/dados-e-estatisticas/dados-estatisticos"

/**
 * The footer of that page states Creative Commons Atribuição-SemDerivações 3.0 for all content of the site. We publish
 * sums of the file's rows, so NoDerivatives needs a human decision before these values are republished.
 */
private val ANAC_STATISTICS = Dataset(
    "anac-air-transport-statistics", "ANAC_DADOS_ESTATISTICOS", "Dados Estatísticos do Transporte Aéreo: resumo anual", ANAC.id,
    ANAC_PAGE, "CC BY-ND 3.0",
)

internal val PASSENGERS = MeasurementUnit("passengers", "Passengers", "passengers")
internal val PASSENGER_KILOMETRES = MeasurementUnit("passenger-km", "Passenger-kilometres", "pax-km")
internal val SEAT_KILOMETRES = MeasurementUnit("seat-km", "Seat-kilometres", "seat-km")
internal val DEPARTURES = MeasurementUnit("departures", "Departures", "departures")

/** [column] is the file's. */
internal class AnacMeasure(val column: String, val slug: String, val unit: MeasurementUnit, val title: String, val description: String)

internal val ANAC_MEASURES = listOf(
    AnacMeasure(
        "PASSAGEIROS PAGOS", "passengers-paid", PASSENGERS, "Paying air passengers",
        "Passengers who occupy a seat and generate revenue, loyalty awards included, counted from where each boarded a flight to where " +
            "they left it, whatever the stops in between",
    ),
    AnacMeasure(
        "RPK", "rpk", PASSENGER_KILOMETRES, "Revenue passenger-kilometres (RPK)",
        "Paying passengers times the distance, summed over the flight stages",
    ),
    AnacMeasure("ASK", "ask", SEAT_KILOMETRES, "Available seat-kilometres (ASK)", "Seats offered times the distance, summed over the flight stages"),
    AnacMeasure(
        "CARGA PAGA (KG)", "cargo-paid", KILOGRAMS, "Paid air cargo",
        "Goods carried that earned the airline revenue, without mail and baggage, counted from where they were loaded to where they were unloaded",
    ),
    AnacMeasure(
        "DECOLAGENS", "departures", DEPARTURES, "Aircraft departures",
        "Take-offs of flight stages of every group, the non-revenue ones (training, maintenance and the like) included",
    ),
)

/** The values of the column `NATUREZA`. */
internal val ANAC_MARKETS = listOf("domestic" to "DOMÉSTICA", "international" to "INTERNACIONAL")

internal val ANAC_HEADER = listOf(
    "EMPRESA (SIGLA)", "EMPRESA (NOME)", "EMPRESA (NACIONALIDADE)", "ANO", "MÊS", "AEROPORTO DE ORIGEM (SIGLA)",
    "AEROPORTO DE ORIGEM (NOME)", "AEROPORTO DE ORIGEM (UF)", "AEROPORTO DE ORIGEM (REGIÃO)", "AEROPORTO DE ORIGEM (PAÍS)",
    "AEROPORTO DE ORIGEM (CONTINENTE)", "AEROPORTO DE DESTINO (SIGLA)", "AEROPORTO DE DESTINO (NOME)", "AEROPORTO DE DESTINO (UF)",
    "AEROPORTO DE DESTINO (REGIÃO)", "AEROPORTO DE DESTINO (PAÍS)", "AEROPORTO DE DESTINO (CONTINENTE)", "NATUREZA", "GRUPO DE VOO",
    "PASSAGEIROS PAGOS", "PASSAGEIROS GRÁTIS", "CARGA PAGA (KG)", "CARGA GRÁTIS (KG)", "CORREIO (KG)", "ASK", "RPK", "ATK", "RTK",
    "COMBUSTÍVEL (LITROS)", "DISTÂNCIA VOADA (KM)", "DECOLAGENS", "CARGA PAGA KM", "CARGA GRATIS KM", "CORREIO KM", "ASSENTOS",
    "PAYLOAD", "HORAS VOADAS", "BAGAGEM (KG)",
)

private const val ANAC_FIRST_YEAR = 2000

internal fun anacSeriesId(measure: AnacMeasure, market: String) = "anac-${measure.slug}-$market"

/** Where the page linked each year's file on 2026-12-30. A later year is expected where the last ones are. */
internal fun anacFile(year: Int): String {
    val path = when (year) {
        2012, 2014, in 2019..2022 -> "resumo_anual_$year.csv"
        in ANAC_FIRST_YEAR..2018 -> "arquivos/base-de-dados-divididas-por-ano/resumo_anual_$year.csv"
        else -> "$year.csv"
    }
    return "$ANAC_PAGE/$path/@@download/file"
}

/**
 * Monthly totals of air transport in Brazil, domestic and international, from the ANAC's statistical database.
 *
 * The ANAC publishes one file for each year since 2000, with a line for each airline, month, pair of airports and group
 * of flight, and no total. Each value here is our sum of those lines. It is on request: a full history is 27 files of
 * 7 to 12 MB.
 */
internal fun anac(address: (Int) -> String = ::anacFile): PortfolioPart {
    val distribution = Distribution("anac-resumo-anual-csv", ANAC_STATISTICS.id, "One CSV file for each year, linked from the page", ANAC_PAGE)
    val series = ANAC_MEASURES.flatMap { measure ->
        ANAC_MARKETS.map { (market, name) ->
            Series(
                anacSeriesId(measure, market), "${measure.column}/$name", "${measure.title}, $market, Brazil",
                "anac-${measure.slug}", ANAC_STATISTICS.id, Frequency.MONTHLY, Transformation.NONE, measure.unit,
                BRAZIL + Dimension("market", "anac-natureza", market, name),
            )
        }
    }
    // The delay is our estimate: on 30 December 2026 the file of the year ran to November.
    val descriptors = series.map {
        SeriesDescriptor(
            it.id, distribution.id, EveryMonths.MONTHLY, AfterPeriodEnds(Duration.ofDays(15), Duration.ofDays(60), KNOWLEDGE_ZONE),
            HistoricalCoverage(LocalDate.of(ANAC_FIRST_YEAR, 1, 1)), RevisionPolicy(RevisionScope.Everything, Duration.ofDays(30)),
            Duration.ofHours(12),
        )
    }
    return PortfolioPart(
        sources = listOf(ANAC),
        datasets = listOf(ANAC_STATISTICS),
        distributions = listOf(distribution),
        indicators = ANAC_MEASURES.map {
            Indicator(
                "anac-${it.slug}", "ANAC_${it.slug.uppercase().replace('-', '_')}", it.title, ANAC.id,
                "${it.description}. The month's value is the sum of the column \"${it.column}\" over the rows of the ANAC's annual " +
                    "file for that month and market; the ANAC states no total in it. Domestic is a flight by a Brazilian airline that " +
                    "takes off and lands in Brazil; every other flight, a foreign airline's included, is international",
            )
        },
        series = series,
        services = listOf(AnacStatisticsService(distribution, descriptors, address)),
        onRequest = true,
    )
}

/**
 * The ANAC's annual file: one line per airline, month, origin, destination, nature and group of flight.
 *
 * - Latin-1, `;` between columns and no quoting (a quotation mark is part of a name), CRLF after every line. The header
 *   must be the one we know, and every line must be of the year asked for.
 * - A line says what was boarded and disembarked between two airports, what flew between them, or both. The other cells
 *   are empty. An empty cell says nothing: it is not added, and a sum with no stated cell is no value.
 * - Numbers are whole and have no separator. Anything else leaves that one sum without a value.
 * - A line that cannot be placed in a month and market could belong to any sum, so then nothing in the file is used.
 * - A month that had not ended when the file was fetched is left out.
 *
 * A sum cites the column, how many lines state a value for it and the first and last of them.
 */
internal class AnacStatisticsService(
    private val distribution: Distribution, series: List<SeriesDescriptor>, private val address: (Int) -> String,
) : SourceService {
    override val interpreter = Interpreter("anac-air-transport", "1")
    override val datasets = listOf(DatasetDescriptor(ANAC_STATISTICS, listOf(DistributionDescriptor(distribution)), series))
    private val seriesIds = series.map { it.seriesId }

    override fun plan(need: SyncNeed): List<RequestGroup> {
        val years = maxOf(need.from.year, ANAC_FIRST_YEAR)..maxOf(need.to.year, ANAC_FIRST_YEAR)
        return years.map { year ->
            RequestGroup(
                seriesIds,
                if (year == years.first) minOf(need.from, LocalDate.of(year, 1, 1)) else LocalDate.of(year, 1, 1),
                if (year == years.last) need.to else LocalDate.of(year, 12, 31),
                listOf(SourceRequest(distribution.id, URI(address(year)))),
            )
        }
    }

    private class Sum {
        var total: BigDecimal = BigDecimal.ZERO
        var rows = 0
        var first = 0
        var last = 0
        var refused = false

        fun add(value: BigDecimal, line: Int) {
            total += value
            if (rows++ == 0) first = line
            last = line
        }
    }

    override fun interpret(artifacts: List<Artifact>): Interpretation {
        val artifact = artifacts.single()
        val year = FILE_YEAR.find(artifact.retrieval.requestUrl)?.groupValues?.get(1)?.toInt()
            ?: return unusable("anac.address", artifact, "No year in ${artifact.retrieval.requestUrl}")
        val text = artifact.bytes.toString(Charsets.ISO_8859_1)
        val lines = text.removeSuffix("\r\n").split("\r\n")
        if (lines.first().split(";") != ANAC_HEADER) return unusable("anac.layout", artifact, "Not the known columns")
        // The file ends its last line. Without that, the last number may have been cut short.
        if (!text.endsWith("\r\n") || lines.size == 1) return unusable("anac.layout", artifact, "The file is cut short")

        val markets = ANAC_MARKETS.associate { (market, name) -> name to market }
        val columns = ANAC_MEASURES.map { it to ANAC_HEADER.indexOf(it.column) }
        val months = sortedSetOf<YearMonth>()
        val sums = linkedMapOf<Pair<String, YearMonth>, Sum>()
        val problems = mutableListOf<Finding>()
        for (index in 1 until lines.size) {
            val line = index + 1
            val cells = lines[index].split(";")
            fun broken(message: String) = Interpretation(
                emptyList(), emptyList(), listOf(problem("anac.row", artifact, "$message: ${lines[index].take(200)}", "line=$line")),
            )
            if (cells.size != ANAC_HEADER.size) return broken("Not ${ANAC_HEADER.size} columns")
            val number = cells[MONTH].takeIf { MONTH_NUMBER.matches(it) }?.toInt()
            if (cells[YEAR] != "$year" || number == null) return broken("No readable month of $year")
            val market = markets[cells[NATURE]] ?: return broken("Unknown nature of flight")
            val month = YearMonth.of(year, number)
            months += month
            for ((measure, column) in columns) {
                val cell = cells[column]
                if (cell.isEmpty()) continue
                val series = anacSeriesId(measure, market)
                val sum = sums.getOrPut(series to month) { Sum() }
                if (WHOLE.matches(cell)) {
                    sum.add(BigDecimal(cell), line)
                } else if (!sum.refused) {
                    sum.refused = true
                    problems += problem(
                        "anac.value", artifact, "No readable value: ${cell.take(200)}", "line=$line&column=${measure.column}", series, month.atDay(1),
                    )
                }
            }
        }

        val retrieved = LocalDate.ofInstant(artifact.retrieval.retrievedAt, KNOWLEDGE_ZONE)
        val ended = months.filter { it.atEndOfMonth() < retrieved }
        val candidates = mutableListOf<ObservationCandidate>()
        for (measure in ANAC_MEASURES) {
            for ((market, name) in ANAC_MARKETS) {
                val series = anacSeriesId(measure, market)
                for (month in ended) {
                    val sum = sums[series to month]?.takeUnless { it.refused } ?: continue
                    val locator = "ANO=$year&MÊS=${month.monthValue}&NATUREZA=$name&column=${measure.column}" +
                        "&rows=${sum.rows}&lines=${sum.first}-${sum.last}"
                    candidates += ObservationCandidate(
                        series, ReferencePeriod.month(month), sum.total, ValueKind.OBSERVED,
                        listOf(Evidence(artifact.retrieval.id, EvidenceClaim.OBSERVATION_VALUE, locator)),
                    )
                }
            }
        }
        val covers = if (ended.isEmpty()) emptyList() else seriesIds.map { StatedCoverage(it, ended.first().atDay(1), ended.last().atDay(1)) }
        return Interpretation(candidates, covers, problems)
    }

    private companion object {
        val YEAR = ANAC_HEADER.indexOf("ANO")
        val MONTH = ANAC_HEADER.indexOf("MÊS")
        val NATURE = ANAC_HEADER.indexOf("NATUREZA")
        val FILE_YEAR = Regex("""(\d{4})\.csv""")
        val MONTH_NUMBER = Regex("""[1-9]|1[0-2]""")
        val WHOLE = Regex("""\d+""")
    }
}
