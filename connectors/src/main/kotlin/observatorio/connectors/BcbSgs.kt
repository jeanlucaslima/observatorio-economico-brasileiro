package observatorio.connectors

import java.time.Duration
import java.time.LocalDate
import observatorio.knowledge.Dataset
import observatorio.knowledge.Dimension
import observatorio.knowledge.Distribution
import observatorio.knowledge.Frequency
import observatorio.knowledge.Indicator
import observatorio.knowledge.KNOWLEDGE_ZONE
import observatorio.knowledge.MeasurementUnit
import observatorio.knowledge.Series
import observatorio.knowledge.Transformation
import observatorio.source.AfterPeriodEnds
import observatorio.source.EveryMonths
import observatorio.source.HistoricalCoverage
import observatorio.source.RevisionPolicy
import observatorio.source.RevisionScope
import observatorio.source.SeriesDescriptor

/**
 * One series of the Banco Central's time series system. [from] is the first period the source has, verified
 * against it. [earliest] and [latest] are the days after a period ends between which we expect it: our
 * estimates, since the source documents no calendar.
 */
internal class SgsEntry(
    val code: Int,
    val indicator: Indicator,
    val title: String,
    val unit: MeasurementUnit,
    val from: LocalDate,
    val frequency: Frequency = Frequency.MONTHLY,
    val earliest: Long = 25,
    val latest: Long = 60,
    val revisions: RevisionPolicy = RevisionPolicy(RevisionScope.Latest(6), Duration.ofDays(30)),
    val transformation: Transformation = Transformation.NONE,
    /** What narrows the series besides the country, such as the part of the public sector it measures. */
    val dimensions: List<Dimension> = emptyList(),
) {
    val id = "bcb-sgs-$code"
}

private fun indicator(id: String, name: String, description: String) = Indicator(id, id.uppercase().replace('-', '_'), name, BCB.id, description)

/** A monthly series whose English [title] also describes its indicator. */
private fun monthly(
    code: Int, indicator: String, name: String, title: String, unit: MeasurementUnit, from: String, earliest: Long = 25, latest: Long = 60,
    description: String = title, transformation: Transformation = Transformation.NONE, dimensions: List<Dimension> = emptyList(),
) = SgsEntry(code, indicator(indicator, name, description), title, unit, LocalDate.parse(from), earliest = earliest, latest = latest, transformation = transformation, dimensions = dimensions)

/** A series with a value each business day, expected within two days and looked at again as [revisions] says. */
private fun daily(code: Int, indicator: Indicator, title: String, unit: MeasurementUnit, from: String, revisions: RevisionPolicy) =
    SgsEntry(code, indicator, title, unit, LocalDate.parse(from), Frequency.BUSINESS_DAILY, 0, 2, revisions)

internal val SGS_SERIES: List<SgsEntry> = listOf(
    daily(
        11, indicator("selic-effective", "Taxa Selic efetiva", "Effective overnight interest rate"), "Effective Selic", Units.percentPerDay, "1986-06-04",
        RevisionPolicy(RevisionScope.Latest(20), Duration.ofDays(7)),
    ),
    // The selling US-dollar rate is published each business day and, like Selic, is not revised afterwards.
    daily(
        1, indicator("exchange-rate-brl-usd", "Taxa de câmbio R$/US$ (venda)", "Exchange rate, reais per US dollar (PTAX selling)"),
        "BRL/USD exchange rate (selling)", Units.brlPerUsd, "1994-07-01", RevisionPolicy(RevisionScope.None, Duration.ofDays(7)),
    ),
    // Household series lag by about two months; credit and debt statistics by about one.
    monthly(29037, "household-debt-to-income", "Endividamento das famílias", "Household debt to income", Units.percent, "2005-01-01", 50, 95, "Household debt as a share of 12-month income"),
    monthly(29034, "household-debt-service", "Comprometimento de renda das famílias", "Household debt service ratio", Units.percent, "2005-03-01", 50, 95, "Household debt service as a share of income"),
    monthly(20539, "credit-balance", "Saldo de crédito do SFN", "Credit balance of the financial system", Units.brlMillion, "2007-03-01", description = "Outstanding credit of the financial system"),
    monthly(20622, "credit-to-gdp", "Crédito/PIB", "Credit to GDP", Units.percent, "2007-03-01", description = "Outstanding credit as a share of GDP"),
    monthly(20714, "credit-interest-nonearmarked", "Taxa média de juros do crédito livre", "Average interest rate on non-earmarked credit", Units.percentPerYear, "2011-03-01"),
    monthly(13762, "gross-government-debt", "Dívida bruta do governo geral/PIB", "General government gross debt to GDP", Units.percent, "2006-12-01", description = "General government gross debt as a share of GDP"),
    monthly(4513, "public-net-debt", "Dívida líquida do setor público/PIB", "Public sector net debt to GDP", Units.percent, "2001-12-01", description = "Public sector net debt as a share of GDP"),
)

/** The Banco Central's time series system: one dataset, one API, one line per series in [SGS_SERIES]. */
internal fun bcbSgs(url: String, entries: List<SgsEntry> = SGS_SERIES): PortfolioPart {
    val sgs = Dataset("bcb-sgs", "SGS", "Sistema Gerenciador de Séries Temporais", BCB.id)
    val api = Distribution("bcb-sgs-api", sgs.id, "SGS API", url)
    val descriptors = entries.map {
        SeriesDescriptor(
            it.id, api.id, if (it.frequency == Frequency.MONTHLY) EveryMonths.MONTHLY else BankHolidays.businessDays,
            AfterPeriodEnds(Duration.ofDays(it.earliest), Duration.ofDays(it.latest), KNOWLEDGE_ZONE), HistoricalCoverage(it.from), it.revisions, Duration.ofHours(6),
        )
    }
    return PortfolioPart(
        sources = listOf(BCB),
        datasets = listOf(sgs),
        distributions = listOf(api),
        indicators = entries.map { it.indicator }.distinct(),
        series = entries.map { Series(it.id, it.code.toString(), it.title, it.indicator.id, sgs.id, it.frequency, it.transformation, it.unit, BRAZIL + it.dimensions) },
        services = listOf(
            SgsService(sgs, api, descriptors, entries.associate { it.id to it.code }, entries.filter { it.frequency == Frequency.MONTHLY }.mapTo(mutableSetOf()) { it.id }),
        ),
    )
}
