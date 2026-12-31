package observatorio.connectors

import observatorio.knowledge.Dataset
import observatorio.knowledge.Dimension
import observatorio.knowledge.Distribution
import observatorio.knowledge.GeographyScheme
import observatorio.knowledge.Indicator
import observatorio.knowledge.MeasurementUnit
import observatorio.knowledge.Methodology
import observatorio.knowledge.Series
import observatorio.knowledge.Source
import observatorio.source.Allowance
import observatorio.source.SourceService

/**
 * One publisher's share of the portfolio: its catalog entries and the services that read them.
 *
 * A distribution without a service is an archive: its files are kept by `capture` and wait for a parser.
 *
 * A part [onRequest] is left out of a run that names no series, such as the nightly one. It is for a source that
 * costs too many requests to ask for whole each night: its series are ingested by name, a span of years at a time.
 */
class PortfolioPart(
    val sources: List<Source> = emptyList(),
    val datasets: List<Dataset> = emptyList(),
    val distributions: List<Distribution> = emptyList(),
    val indicators: List<Indicator> = emptyList(),
    val methodologies: List<Methodology> = emptyList(),
    val series: List<Series> = emptyList(),
    val services: List<SourceService> = emptyList(),
    val onRequest: Boolean = false,
    /** Series of a part that is otherwise in every run, left out of a run that names no series. */
    val seriesOnRequest: Set<String> = emptySet(),
    /** By distribution, for files over the ordinary limit. Each one is the owner's decision: see `docs/ingestion.md`. */
    val allowances: Map<String, Allowance> = emptyMap(),
)

/**
 * The series this system ingests: what they are, how they behave and who serves them.
 *
 * Each publisher has a file of its own, listed in [parts]. To add a series that an existing service can read,
 * add a line there. Economy refers to series by these IDs.
 */
class Portfolio(
    sgsUrl: String = "https://api.bcb.gov.br/dados/serie",
    sidraUrl: String = "https://apisidra.ibge.gov.br",
    /** Where the MDIC's trade workbooks are read from. A `file:` address of a directory in the inbox when they are acquired by hand. */
    comexUrl: String = COMEX_PUBLISHED,
) {
    private val parts = listOf(
        bcbSgs(sgsUrl), ibgeSidra(sidraUrl), treasury(), treasuryDebt(), treasuryDebtReport(), treasuryTaxBurden(), receitaFederal(), epe(), ons(), worldBank(),
        bcbRealEstate(), comexStat(readFrom = comexUrl), anp(), anpProduction(), mapaDeEmpresas(), archives(), siconfi(), siconfiCapitals(), siconfiUnion(), bcbPayments(), aneel(), mds(), seade(),
        conab(), senatran(), bndes(), treasuryGeneralGovernment(), previdencia(),
        ipeadata(), ifData(), bcbFocus(), confaz(),
        // Last, so a run that brings new inputs also calculates from them.
        segmentSums(),
    )

    val sources = parts.flatMap { it.sources }.distinct()
    val datasets = parts.flatMap { it.datasets }
    val distributions = parts.flatMap { it.distributions }
    val indicators = parts.flatMap { it.indicators }
    val methodologies = parts.flatMap { it.methodologies }
    val series = parts.flatMap { it.series }
    val services = parts.flatMap { it.services }

    /** Series that only a run naming them ingests. See [PortfolioPart.onRequest]. */
    val onRequest = parts.flatMap { part -> if (part.onRequest) part.series.map { it.id } else part.seriesOnRequest }.toSet()

    /** By distribution. Any other distribution has the ordinary limit. */
    val allowances = parts.flatMap { it.allowances.entries }.associate { it.key to it.value }

    init {
        require(distributions.map { it.id }.containsAll(allowances.keys)) { "An allowance for an unknown distribution: ${allowances.keys}" }
        listOf(sources.map { it.id }, datasets.map { it.id }, distributions.map { it.id }, indicators.map { it.id }, methodologies.map { it.id }, series.map { it.id }).forEach { ids ->
            require(ids.distinct().size == ids.size) { "Listed twice: ${ids.groupingBy { it }.eachCount().filterValues { it > 1 }.keys}" }
        }
    }
}

internal val BCB = Source("bcb", "BCB", "Banco Central do Brasil", "https://www.bcb.gov.br")
internal val IBGE = Source("ibge", "IBGE", "Instituto Brasileiro de Geografia e Estatística", "https://www.ibge.gov.br")

internal val BRAZIL = listOf(Dimension.geography(GeographyScheme.COUNTRY, "BR", "Brasil"))

internal object Units {
    val percent = MeasurementUnit("percent", "Percent", "%")
    val percentPerDay = MeasurementUnit("percent-per-day", "Percent per business day", "% a.d.")
    val percentPerYear = MeasurementUnit("percent-per-year", "Percent per year", "% a.a.")
    val brlPerUsd = MeasurementUnit("brl-per-usd", "Brazilian reais per US dollar", "R$/US$")
    val brlMillion = MeasurementUnit("brl-million", "Millions of reais", "R$ mi")
    val brlThousand = MeasurementUnit("brl-thousand", "Thousands of reais", "R$ mil")
    val usdMillion = MeasurementUnit("usd-million", "Millions of US dollars", "US$ mi")
    val count = MeasurementUnit("count", "Count", "units")
    val percentPerMonth = MeasurementUnit("percent-per-month", "Percent per month", "% a.m.")
    val percentagePoints = MeasurementUnit("percentage-points", "Percentage points", "p.p.")
    val index = MeasurementUnit("index", "Index, base as defined by the source", "index")
    val index1994June = MeasurementUnit("index-1994-06", "Index, June 1994 = 100", "index")
    val months = MeasurementUnit("months", "Months", "months")
    val brlPerEur = MeasurementUnit("brl-per-eur", "Brazilian reais per euro", "R$/€")
    val brlPerJpy = MeasurementUnit("brl-per-jpy", "Brazilian reais per Japanese yen", "R$/¥")
    val brlPerGbp = MeasurementUnit("brl-per-gbp", "Brazilian reais per pound sterling", "R$/£")
    val brlPerChf = MeasurementUnit("brl-per-chf", "Brazilian reais per Swiss franc", "R$/CHF")
    val brlPerAud = MeasurementUnit("brl-per-aud", "Brazilian reais per Australian dollar", "R$/A$")
    val brlPerCad = MeasurementUnit("brl-per-cad", "Brazilian reais per Canadian dollar", "R$/C$")
    val index2001March = MeasurementUnit("index-2001-03", "Index, March 2001 = 100", "index")
}
