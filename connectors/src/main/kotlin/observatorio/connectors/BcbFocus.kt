package observatorio.connectors

import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.JsonNode
import java.net.URI
import java.net.URLEncoder
import java.time.Duration
import java.time.LocalDate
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
import observatorio.knowledge.Severity
import observatorio.knowledge.Transformation
import observatorio.knowledge.ValueKind
import observatorio.source.AfterPeriodEnds
import observatorio.source.Artifact
import observatorio.source.DatasetDescriptor
import observatorio.source.DistributionDescriptor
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

/*
 * The Banco Central's survey of market expectations (Focus), from its Olinda service. An observation is what the
 * survey said on one day (`Data`), so its period is that day and its kind is OBSERVED: the year the expectation is
 * about is a dimension of the series, not its period.
 *
 * The fields are those of the service's documentation, which states no unit:
 * https://olinda.bcb.gov.br/olinda/servico/Expectativas/versao/v1/documentacao
 * Units, horizons and the two 12-month measures are from the Banco Central's "Sistema Expectativas de Mercado"
 * questions and answers (information up to June 2016) and from the column labels of the weekly Focus report:
 * https://www.bcb.gov.br/content/controleinflacao/Documents/Expectativas_mercado/FAQ13-Expectativas-de-Mercado.pdf
 * https://www.bcb.gov.br/content/focus/focus/R20261224.pdf
 *
 * The exchange rate changed definition on 2021-01-19, as the Banco Central announced then (as reported by
 * https://agenciabrasil.ebc.com.br/economia/noticia/2021-01/banco-central-anuncia-mudancas-no-boletim-focus):
 * before, the PTAX of the year's last business day; since, the average PTAX of December. The feed gives both
 * under one name, and so does the series.
 *
 * For the Selic and, before 2021, the exchange rate the system also collected the year's average. The open data do
 * not say which of the two their one annual figure is. We infer it is the end of the year.
 */

private val DATASET = Dataset(
    "bcb-focus", "EXPECTATIVAS_MERCADO", "Expectativas de Mercado (Focus)", BCB.id,
    "https://dadosabertos.bcb.gov.br/dataset/expectativas-mercado", "ODbL",
)

private val USD_BILLION = MeasurementUnit("usd-billion", "Billions of US dollars", "US$ bi")

private const val SURVEY = "median of the expectations of market institutions collected by the Banco Central (Focus), by survey date"

private fun expectation(slug: String, what: String, description: String) = Indicator(
    "focus-$slug", "FOCUS_" + slug.uppercase().replace('-', '_'), "Focus: expectativa de mercado, $what", BCB.id, description,
)

/** One `Indicador` of the annual feed: the series of its target years come in one request. */
internal class FocusVariable(
    val slug: String,
    /** `Indicador` and `IndicadorDetalhe` as the feed writes them. */
    val name: String,
    val title: String,
    val unit: MeasurementUnit,
    val indicator: Indicator,
    /** The target years we declare. Years before the first are left out without a word. */
    val years: IntRange,
    /** A day about when the survey of [years] began, no earlier, so that no day before it is called missing. */
    val began: (Int) -> LocalDate,
    /** A day about when it stopped or will stop, no later. */
    val ended: (Int) -> LocalDate,
    val detail: String? = null,
    /** Also a series of the standard deviation. */
    val disagreement: Indicator? = null,
)

private fun median(slug: String, what: String, about: String) = expectation(slug, what, "The $SURVEY, of $about in the target year")

/** The first target year that runs without a series naming it: those before it are on request. */
internal const val FOCUS_FIRST_LIVE_YEAR = 2026

private const val FIRST_YEAR = 2010

// Five years ahead for most variables, ten for the fiscal ones from 2018 on.
private const val LAST_YEAR = 2031
private const val LAST_FISCAL_YEAR = 2036

private fun fiscalBegan(year: Int) = if (year < 2022) LocalDate.of(year - 4, 2, 5) else maxOf(LocalDate.parse("2018-02-05"), LocalDate.of(year - 9, 2, 5))

private fun fiscalEnded(year: Int) = LocalDate.of(year + 1, 1, 25)

private fun fiscal(
    slug: String,
    name: String,
    about: String,
    description: String,
    years: IntRange = FIRST_YEAR..LAST_FISCAL_YEAR,
    began: (Int) -> LocalDate = ::fiscalBegan,
) = FocusVariable(slug, name, about, Units.percent, median(slug, name, description), years, began, ::fiscalEnded)

internal val FOCUS_VARIABLES: List<FocusVariable> = listOf(
    FocusVariable(
        "ipca", "IPCA", "IPCA inflation, % change in the year", Units.percent,
        median("ipca", "IPCA no ano", "IPCA inflation, percent change"), FIRST_YEAR..LAST_YEAR,
        { LocalDate.of(it - 4, 1, 20) }, { LocalDate.of(it, 12, 31) },
        disagreement = expectation(
            "ipca-stddev", "desvio padrão do IPCA no ano",
            "Standard deviation across the market institutions of the Focus survey of their expectations of IPCA inflation in the " +
                "target year, by survey date: a measure of disagreement, not of the uncertainty of any one of them",
        ),
    ),
    FocusVariable(
        "gdp", "PIB Total", "real GDP growth, % on the year before", Units.percent,
        median("gdp", "crescimento do PIB", "real GDP growth over the year before, percent"), FIRST_YEAR..LAST_YEAR,
        { LocalDate.of(it - 4, 3, 10) }, { LocalDate.of(it + 1, 2, 25) },
    ),
    FocusVariable(
        "selic", "Selic", "Selic target, % a year, taken to be at the end of the year", Units.percentPerYear,
        median(
            "selic", "meta Selic",
            "the Selic target, percent a year. The open data do not say whether this is the end of the year or its average; " +
                "we infer the end of the year",
        ),
        FIRST_YEAR..LAST_YEAR, { LocalDate.of(it - 5, 12, 20) }, { LocalDate.of(it, 11, 20) },
    ),
    FocusVariable(
        "fx", "Câmbio", "exchange rate, R$/US$ (December average since 2021-01-19, end of year before)", Units.brlPerUsd,
        median(
            "fx", "taxa de câmbio",
            "the exchange rate, reais per US dollar. Surveys from 2021-01-19 ask the average PTAX of December; earlier ones, " +
                "we infer, the PTAX of the last business day of the year. The two are not comparable",
        ),
        FIRST_YEAR..LAST_YEAR, { LocalDate.of(it - 4, 1, 5) }, { LocalDate.of(it, 12, 27) },
    ),
    fiscal("primary", "Resultado primário", "public sector primary result, % of GDP", "the consolidated public sector's primary result, percent of GDP; a surplus is positive"),
    fiscal("nominal", "Resultado nominal", "public sector nominal result, % of GDP", "the consolidated public sector's nominal result, percent of GDP; a deficit is negative"),
    fiscal("net-debt", "Dívida líquida do setor público", "public sector net debt, % of GDP", "public sector net debt, percent of GDP"),
    fiscal(
        "gross-debt", "Dívida bruta do governo geral", "general government gross debt, % of GDP",
        "general government gross debt, percent of GDP (the unit is inferred: the documents read do not list this variable)",
        2017..LAST_FISCAL_YEAR, { maxOf(LocalDate.parse("2018-01-22"), fiscalBegan(it)) },
    ),
    FocusVariable(
        "current-account", "Conta corrente", "current account balance, US$ billion", USD_BILLION,
        median("current-account", "conta corrente", "the balance of payments current account, US$ billion"), FIRST_YEAR..LAST_YEAR,
        { LocalDate.of(it - 4, 2, 1) }, { LocalDate.of(it + 1, 1, 20) },
    ),
    FocusVariable(
        "trade-balance", "Balança comercial", "trade balance, US$ billion", USD_BILLION,
        median("trade-balance", "saldo da balança comercial", "the trade balance, US$ billion"), FIRST_YEAR..LAST_YEAR,
        { LocalDate.of(it - 4, 1, 15) }, { LocalDate.of(it, 12, 29) }, detail = "Saldo",
    ),
    FocusVariable(
        "unemployment", "Taxa de desocupação", "unemployment rate, %", Units.percent,
        median("unemployment", "taxa de desocupação", "the unemployment rate, percent (the documents read do not say which average or month of it)"),
        2021..LAST_YEAR, { if (it < 2026) LocalDate.parse("2021-09-20") else LocalDate.of(it - 4, 3, 10) }, { LocalDate.of(it + 1, 1, 25) },
    ),
    FocusVariable(
        "ipca-administered", "IPCA Administrados", "IPCA inflation of administered prices, % change in the year", Units.percent,
        median("ipca-administered", "IPCA de preços administrados", "IPCA inflation of administered prices, percent change"), FIRST_YEAR..LAST_YEAR,
        { LocalDate.of(it - 4, 1, 20) }, { LocalDate.of(it, 12, 31) },
    ),
)

private val IPCA_12M = expectation(
    "ipca-12m", "IPCA nos próximos 12 meses",
    "The $SURVEY, of IPCA inflation accumulated over the next twelve months, the first being the next month whose IPCA " +
        "is not yet published. The smoothed measure spreads the step that each IPCA release causes over the days up to the next one",
)

/** One series of one feed: [key] is what tells its rows apart, a target year or `Suavizada`, and [field] its column. */
internal class FocusEntry(
    val id: String,
    val key: String,
    val field: String,
    val title: String,
    val indicator: Indicator,
    val unit: MeasurementUnit,
    val dimension: Dimension,
    val coverage: HistoricalCoverage,
    val code: String,
)

/** One request: a resource of the service and the filter that narrows it. */
internal class FocusFeed(
    val distribution: Distribution,
    val resource: String,
    val name: String,
    val detail: String?,
    val keyField: String,
    val select: List<String>,
    val entries: List<FocusEntry>,
    /** Where a run that asks only for series of target years still surveyed begins. Null: there is no such shortcut. */
    val liveFrom: LocalDate? = null,
    /** The target years declared, to tell a new one apart from one left out on purpose. */
    val years: IntRange? = null,
)

/**
 * No coverage begins later, as a run cannot ask for days from after today. A target year the survey had not opened on
 * 2026-12-31 is so declared from just before, and a few of its first days may be reported as absent.
 */
private val NOT_AFTER = LocalDate.parse("2026-12-28")

private fun annual(variable: FocusVariable, url: String): FocusFeed {
    fun entries(suffix: String, field: String, statistic: String, indicator: Indicator, unit: MeasurementUnit) = variable.years.map { year ->
        FocusEntry(
            "bcb-focus-${variable.slug}$suffix-$year", "$year", field,
            "Focus: $statistic of market expectations collected by BCB, ${variable.title}, for $year",
            indicator, unit, Dimension("target-year", "observatorio-target-year", "$year", "$year"),
            HistoricalCoverage(minOf(variable.began(year), NOT_AFTER), variable.ended(year)), "ExpectativasMercadoAnuais/${variable.name}/$year/$field",
        )
    }
    val disagreement = variable.disagreement
    val all = entries("", "Mediana", "median", variable.indicator, variable.unit) +
        if (disagreement == null) emptyList() else entries("-stddev", "DesvioPadrao", "standard deviation", disagreement, Units.percentagePoints)
    val live = variable.years.filter { it >= FOCUS_FIRST_LIVE_YEAR }.minOf(variable.began)
    return FocusFeed(
        Distribution("bcb-focus-${variable.slug}", DATASET.id, "Olinda OData service, annual expectations: ${variable.name}", url),
        "ExpectativasMercadoAnuais", variable.name, variable.detail, "DataReferencia",
        listOfNotNull("Indicador", "IndicadorDetalhe", "Data", "DataReferencia", "Mediana", "DesvioPadrao".takeIf { disagreement != null }, "baseCalculo"),
        all, live.minusMonths(2).withDayOfMonth(1), variable.years,
    )
}

private fun nextTwelveMonths(url: String): FocusFeed {
    fun entry(id: String, suavizada: String, what: String, code: String, label: String) = FocusEntry(
        id, suavizada, "Mediana", "Focus: median of market expectations collected by BCB, IPCA inflation over the next 12 months, $what",
        IPCA_12M, Units.percent, Dimension("smoothing", "observatorio-smoothing", code, label),
        HistoricalCoverage(LocalDate.parse("2001-12-03")), "ExpectativasMercadoInflacao12Meses/IPCA/$suavizada/Mediana",
    )
    return FocusFeed(
        Distribution("bcb-focus-ipca-12m", DATASET.id, "Olinda OData service, IPCA over the next 12 months", url),
        "ExpectativasMercadoInflacao12Meses", "IPCA", null, "Suavizada", listOf("Indicador", "Data", "Suavizada", "Mediana", "baseCalculo"),
        listOf(
            entry("bcb-focus-ipca-12m", "N", "not smoothed", "unsmoothed", "Não suavizada"),
            entry("bcb-focus-ipca-12m-smoothed", "S", "smoothed", "smoothed", "Suavizada"),
        ),
    )
}

internal fun bcbFocus(url: String = "https://olinda.bcb.gov.br/olinda/servico/Expectativas/versao/v1/odata"): PortfolioPart {
    val feeds = FOCUS_VARIABLES.map { annual(it, url) } + nextTwelveMonths(url)
    val entries = feeds.flatMap { it.entries }
    return PortfolioPart(
        sources = listOf(BCB),
        datasets = listOf(DATASET),
        distributions = feeds.map { it.distribution },
        indicators = entries.map { it.indicator }.distinct(),
        series = entries.map {
            Series(it.id, it.code, it.title, it.indicator.id, DATASET.id, Frequency.DAILY, Transformation.NONE, it.unit, BRAZIL + it.dimension)
        },
        services = feeds.map { BcbFocusService(DATASET, it) },
        seriesOnRequest = feeds.filter { it.years != null }.flatMap { it.entries }.filter { it.key.toInt() < FOCUS_FIRST_LIVE_YEAR }.map { it.id }.toSet(),
    )
}

/**
 * One variable's whole survey in one request: under 8 MB and 44,000 rows on 2026-12-31. The service returns every row
 * without paging when no `$top` is given.
 *
 * - Only `baseCalculo` 0 is read: the expectations informed in the 30 days up to the survey date.
 * - A day and key given twice alike is read once; given differently, it has no value.
 * - A null `Mediana` or `DesvioPadrao` is no value.
 * - The survey is published on the first business day of the following week.
 */
internal class BcbFocusService(dataset: Dataset, private val feed: FocusFeed) : SourceService {
    override val interpreter = Interpreter(feed.distribution.id, "1")

    override val datasets = listOf(
        DatasetDescriptor(
            dataset, listOf(DistributionDescriptor(feed.distribution)),
            feed.entries.map {
                SeriesDescriptor(
                    it.id, feed.distribution.id, BankHolidays.businessDays, AfterPeriodEnds(Duration.ZERO, Duration.ofDays(10), KNOWLEDGE_ZONE),
                    it.coverage, RevisionPolicy(RevisionScope.Everything, Duration.ofDays(30)), Duration.ofHours(12),
                )
            },
        ),
    )

    /**
     * Two addresses at most, whatever the windows: from where the live target years begin, or from the start of the
     * survey. Series that start on different days are then asked for once.
     */
    override fun plan(need: SyncNeed): List<RequestGroup> {
        val from = feed.liveFrom?.takeIf { need.from >= it } ?: SURVEY_START
        val to = maxOf(need.to, from)
        val filter = buildString {
            append("Indicador eq '${feed.name}' and baseCalculo eq 0")
            feed.detail?.let { append(" and IndicadorDetalhe eq '$it'") }
            append(" and Data ge '$from' and Data le '$to'")
        }
        // The service takes a space as %20, and reads + as a plus sign.
        val encoded = URLEncoder.encode(filter, Charsets.UTF_8).replace("+", "%20").replace("%27", "'")
        val uri = URI("${feed.distribution.url}/${feed.resource}?\$format=json&\$filter=$encoded&\$select=${feed.select.joinToString(",")}")
        return listOf(RequestGroup(need.seriesIds, from, to, listOf(SourceRequest(feed.distribution.id, uri))))
    }

    override fun interpret(artifacts: List<Artifact>): Interpretation {
        val artifact = artifacts.single()
        val root = try {
            exactJson.readTree(artifact.bytes)
        } catch (_: JsonProcessingException) {
            null
        }
        val rows = root?.path("value")
        if (rows == null || !rows.isArray) return unusable("bcb-focus.layout", artifact, "Not a list of rows")
        if (root.has("@odata.nextLink")) return unusable("bcb-focus.layout", artifact, "Only a first page of rows")
        val fields = feed.select.toSet()
        rows.forEachIndexed { i, row ->
            val basis = row.path("baseCalculo")
            if (row.fieldNames().asSequence().toSet() != fields || row.path("Indicador").asText() != feed.name ||
                !basis.isInt || basis.asInt() != 0 || !row.path(feed.keyField).isTextual
            ) {
                return unusable("bcb-focus.layout", artifact, "Row $i is not what was asked for")
            }
        }

        val problems = mutableListOf<Finding>()
        val today = LocalDate.ofInstant(artifact.retrieval.retrievedAt, KNOWLEDGE_ZONE)
        val byKey = feed.entries.groupBy { it.key }
        val days = mutableMapOf<Pair<String, LocalDate>, MutableList<IndexedValue<JsonNode>>>()
        val newYears = sortedSetOf<String>()
        for (row in rows.withIndex()) {
            val key = row.value[feed.keyField].asText()
            val year = feed.years?.let { key.toIntOrNull() }
            if (key !in byKey) {
                when {
                    feed.years == null || year == null -> problems += problem("bcb-focus.key", artifact, "An unknown ${feed.keyField}: ${key.take(50)}", "/value/${row.index}")
                    year > feed.years.last -> newYears += key
                }
                continue
            }
            val date = runCatching { LocalDate.parse(row.value["Data"].textValue()) }.getOrNull()
            if (date == null) {
                problems += problem("bcb-focus.date", artifact, "Not a date: ${row.value.toString().take(200)}", "/value/${row.index}/Data")
            } else if (date < today) {
                days.getOrPut(key to date) { mutableListOf() } += row
            }
        }
        if (newYears.isNotEmpty()) {
            problems += problem("bcb-focus.new-year", artifact, "${feed.name}: target years we do not declare: ${newYears.joinToString()}").copy(severity = Severity.WARNING)
        }

        val candidates = mutableListOf<ObservationCandidate>()
        val held = mutableMapOf<String, MutableList<LocalDate>>()
        for ((at, found) in days) {
            val (key, date) = at
            val (i, row) = found.first()
            for (entry in byKey.getValue(key)) {
                val value = row[entry.field]
                val detail = found.firstOrNull { "IndicadorDetalhe" in fields && it.value["IndicadorDetalhe"].textValue() != feed.detail }
                when {
                    detail != null -> problems += problem(
                        "bcb-focus.detail", artifact, "Another detail of ${feed.name}: ${detail.value.toString().take(200)}",
                        "/value/${detail.index}/IndicadorDetalhe", entry.id, date,
                    )
                    found.any { it.value != row } -> problems += problem(
                        "bcb-focus.duplicate", artifact, "${found.size} different rows for $key on $date", "/value/${found[1].index}", entry.id, date,
                    )
                    value.isNull -> Unit
                    !value.isNumber -> problems += problem(
                        "bcb-focus.value", artifact, "Not a number: ${value.toString().take(100)}", "/value/$i/${entry.field}", entry.id, date,
                    )
                    else -> {
                        candidates += ObservationCandidate(
                            entry.id, ReferencePeriod.day(date), value.decimalValue(), ValueKind.OBSERVED,
                            listOf(Evidence(artifact.retrieval.id, EvidenceClaim.OBSERVATION_VALUE, "/value/$i/${entry.field}")),
                        )
                    }
                }
                held.getOrPut(entry.id) { mutableListOf() } += date
            }
        }
        // Only between the first and the last day the answer has of a series: it says nothing of days outside them.
        val covers = held.map { (series, dates) -> StatedCoverage(series, dates.min(), dates.max()) }
        return Interpretation(candidates, covers, problems)
    }

    private companion object {
        /** No survey date is earlier: BCB began the survey in May 1999. */
        val SURVEY_START: LocalDate = LocalDate.parse("1999-01-01")
    }
}
