package observatorio.connectors

import java.time.Duration
import java.time.LocalDate
import observatorio.knowledge.Dataset
import observatorio.knowledge.Dimension
import observatorio.knowledge.Distribution
import observatorio.knowledge.Frequency
import observatorio.knowledge.GeographyScheme
import observatorio.knowledge.Indicator
import observatorio.knowledge.KNOWLEDGE_ZONE
import observatorio.knowledge.MeasurementUnit
import observatorio.knowledge.Series
import observatorio.knowledge.Transformation
import observatorio.source.AfterPeriodEnds
import observatorio.source.EveryDay
import observatorio.source.EveryMonths
import observatorio.source.HistoricalCoverage
import observatorio.source.RevisionPolicy
import observatorio.source.RevisionScope
import observatorio.source.SeriesDescriptor

/**
 * One series of the Banco Central's time series system. [from] is the first period its API serves with a value,
 * verified against it, unless a note where the series is listed says otherwise. [earliest] and [latest] are the
 * days after a period ends between which we expect it: our estimates, since the source documents no calendar.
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
    /** Where the series measures: the country, unless it is of one state. */
    val geography: List<Dimension> = BRAZIL,
    /** The source also lists days that have not come. See [SgsService]. */
    val scheduled: Boolean = false,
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

/** A monthly series of an [indicator] that other series may share, expected as [delay] says: the earliest and latest days. */
private fun of(
    code: Int, indicator: Indicator, title: String, unit: MeasurementUnit, from: String, delay: Pair<Long, Long>,
    vararg dimensions: Dimension, geography: List<Dimension> = BRAZIL,
) = SgsEntry(
    code, indicator, title, unit, LocalDate.parse(from), earliest = delay.first, latest = delay.second,
    dimensions = dimensions.toList(), geography = geography,
)

// Days after the month ends: our estimates.
private val MONEY_AND_CREDIT = 25L to 60L
private val FISCAL = 28L to 65L
private val EXTERNAL = 20L to 60L
private val HOUSEHOLDS = 50L to 95L
private val ACTIVITY = 40L to 80L
private val COLLATERAL = 50L to 100L
private val REAL_EXCHANGE = 30L to 120L
private val MONTHLY_GDP = 25L to 60L

private val INDIVIDUALS = Dimension("borrower", "observatorio-borrower", "individuals", "Pessoas físicas")
private val CORPORATIONS = Dimension("borrower", "observatorio-borrower", "legal-entities", "Pessoas jurídicas")
private val FREE = Dimension("funding", "observatorio-funding", "non-earmarked", "Recursos livres")
private val EARMARKED = Dimension("funding", "observatorio-funding", "earmarked", "Recursos direcionados")

private fun sector(code: String, label: String) = Dimension("institutional-sector", "observatorio-sector", code, label)

private val PUBLIC_SECTOR = sector("consolidated-public-sector", "Setor público consolidado")
private val FEDERAL_AND_CENTRAL_BANK = sector("federal-government-and-central-bank", "Governo Federal e Banco Central")
private val FEDERAL = sector("federal-government", "Governo Federal")
private val STATES_AND_MUNICIPALITIES = sector("state-and-municipal-governments", "Governos estaduais e municipais")
private val GENERAL_GOVERNMENT = sector("general-government", "Governo geral")
private val CENTRAL_BANK = sector("central-bank", "Banco Central")

private val CREDIT_BALANCE = indicator("credit-balance", "Saldo de crédito do SFN", "Outstanding credit of the financial system")
private val NEW_LENDING = indicator("credit-new-lending", "Concessões de crédito", "New credit granted in the month")
private val CREDIT_RATE = indicator("credit-interest-rate", "Taxa média de juros das operações de crédito", "Average interest rate on credit operations")
private val CREDIT_SPREAD = indicator("credit-spread", "Spread médio das operações de crédito", "Average spread on credit operations")
private val DELINQUENCY = indicator("credit-delinquency", "Inadimplência da carteira de crédito", "Delinquency rate of the credit portfolio")
private val REAL_ESTATE_DELINQUENCY = indicator(
    "credit-delinquency-real-estate-financing", "Inadimplência do financiamento imobiliário", "Delinquency rate of real estate financing",
)

private val DEBT_TO_INCOME_NO_HOUSING = indicator(
    "household-debt-to-income-excluding-housing", "Endividamento das famílias exceto crédito habitacional",
    "Household debt to the financial system, excluding housing loans, as a share of 12-month income",
)
private val DEBT_SERVICE = indicator("household-debt-service", "Comprometimento de renda das famílias", "Household debt service as a share of income")
private val DEBT_SERVICE_NO_HOUSING = indicator(
    "household-debt-service-excluding-housing", "Comprometimento de renda das famílias exceto crédito habitacional",
    "Household debt service, excluding housing loans, as a share of income",
)
private val DEBT_SERVICE_INTEREST = indicator(
    "household-debt-service-interest", "Comprometimento de renda das famílias com juros da dívida", "Household interest payments on debt as a share of income",
)
private val DEBT_SERVICE_AMORTISATION = indicator(
    "household-debt-service-amortisation", "Comprometimento de renda das famílias com amortização da dívida",
    "Household debt amortisation as a share of income",
)

private const val BELOW_THE_LINE =
    "Borrowing requirement of the public sector (NFSP), excluding exchange rate devaluation, measured below the line by the Banco Central. A positive value is a deficit"

private fun fiscal(id: String, name: String, what: String) = indicator(id, name, "$what. $BELOW_THE_LINE")

private val PRIMARY = fiscal("public-sector-primary-result", "NFSP - Resultado primário", "Primary result, monthly flow in reais")
private val INTEREST = fiscal("public-sector-nominal-interest", "NFSP - Juros nominais", "Nominal interest, monthly flow in reais")
private val NOMINAL = fiscal("public-sector-nominal-result", "NFSP - Resultado nominal", "Nominal result, monthly flow in reais")
private val PRIMARY_TO_GDP = fiscal("public-sector-primary-result-to-gdp", "NFSP - Resultado primário/PIB", "Primary result accumulated over 12 months, as a share of GDP")
private val INTEREST_TO_GDP = fiscal("public-sector-nominal-interest-to-gdp", "NFSP - Juros nominais/PIB", "Nominal interest accumulated over 12 months, as a share of GDP")
private val NOMINAL_TO_GDP = fiscal("public-sector-nominal-result-to-gdp", "NFSP - Resultado nominal/PIB", "Nominal result accumulated over 12 months, as a share of GDP")

// The two shares of GDP repeat the indicators of series 4513 and 13762 word for word, as one indicator must.
private val NET_DEBT_TO_GDP = indicator("public-net-debt", "Dívida líquida do setor público/PIB", "Public sector net debt as a share of GDP")
private val NET_DEBT = indicator("public-net-debt-balance", "Dívida líquida do setor público - Saldos em R$", "Public sector net debt, balance in reais")
private val NET_DEBT_USD = indicator("public-net-debt-balance-usd", "Dívida líquida do setor público - Saldos em US$", "Public sector net debt, balance in US dollars")
private val GENERAL_NET_DEBT = indicator("general-government-net-debt", "Dívida líquida do governo geral/PIB", "General government net debt as a share of GDP")
private val GROSS_DEBT = indicator(
    "gross-government-debt-balance", "Dívida bruta do governo geral - Saldos em R$", "General government gross debt, balance in reais (methodology used since 2008)",
)

private val IBC_BR = indicator("ibc-br", "IBC-Br", "Central Bank Economic Activity Index (IBC-Br)")
private val IBCR = indicator("ibcr", "Índice de Atividade Econômica Regional (IBCR)", "Central Bank Regional Economic Activity Index (IBCR)")

/** The regional activity index of the state with this two-digit IBGE code, not seasonally adjusted and, unless [adjusted] is null, adjusted. */
private fun activityOf(state: String, unadjusted: Int, adjusted: Int? = null, from: String = "2003-01-01"): List<SgsEntry> {
    val name = STATES.toMap().getValue(state)
    val place = listOf(Dimension.geography(GeographyScheme.STATE, state, name))
    fun one(code: Int, adjustment: Dimension, words: String) =
        of(code, IBCR, "Regional economic activity index (IBCR), $name, $words", Units.index, from, ACTIVITY, adjustment, geography = place)
    return listOfNotNull(one(unadjusted, UNADJUSTED, "not seasonally adjusted"), adjusted?.let { one(it, ADJUSTED, "seasonally adjusted") })
}

/**
 * The regional activity index of one of IBGE's five major regions. A region is not a place the geography schemes can
 * name, so it is a dimension of its own, with the codes the EPE's regions already use, and the series has no geography.
 */
private fun activityOfRegion(region: String, name: String, unadjusted: Int, adjusted: Int): List<SgsEntry> {
    val place = listOf(Dimension("region", "ibge-region", region, name))
    fun one(code: Int, adjustment: Dimension, words: String) =
        of(code, IBCR, "Regional economic activity index (IBCR), $name region, $words", Units.index, "2003-01-01", ACTIVITY, adjustment, geography = place)
    return listOf(one(unadjusted, UNADJUSTED, "not seasonally adjusted"), one(adjusted, ADJUSTED, "seasonally adjusted"))
}

private val REGION_ACTIVITY: List<SgsEntry> = listOf(
    activityOfRegion("1", "Norte", 25406, 25407),
    activityOfRegion("2", "Nordeste", 25388, 25389),
    activityOfRegion("3", "Sudeste", 25393, 25395),
    activityOfRegion("4", "Sul", 25400, 25403),
    activityOfRegion("5", "Centro-Oeste", 25381, 25382),
).flatten()

/** Regional activity of the states the source covers. */
private val STATE_ACTIVITY: List<SgsEntry> = listOf(
    activityOf("13", 25411, 25412),
    activityOf("15", 25409, 25410),
    activityOf("21", 29701, from = "2023-01-01"),
    activityOf("23", 25390, 25391),
    activityOf("24", 29702, from = "2023-01-01"),
    activityOf("26", 25417, 25418),
    activityOf("29", 25415, 25416),
    activityOf("31", 25379, 25380),
    activityOf("32", 25398, 25399),
    activityOf("33", 25396, 25397),
    activityOf("35", 25392, 25394),
    activityOf("41", 25408, 25413),
    activityOf("42", 25402, 25405),
    activityOf("43", 25401, 25404),
    activityOf("50", 29703, from = "2023-01-01"),
    activityOf("51", 29704, 29705, from = "2013-01-01"),
    activityOf("52", 25383, 25384),
).flatten()

internal val SGS_SERIES: List<SgsEntry> = listOf(
    daily(
        11, indicator("selic-effective", "Taxa Selic efetiva", "Effective overnight interest rate"), "Effective Selic", Units.percentPerDay, "1986-06-04",
        RevisionPolicy(RevisionScope.Latest(20), Duration.ofDays(7)),
    ),
    // The target holds every calendar day, and the source lists it up to the next Copom meeting. The last 60 days are read
    // again so that a day first seen as scheduled is seen again once it has come. Ids and names are those the sample uses.
    SgsEntry(
        432, Indicator("selic-target", "SELIC_TARGET", "Meta Selic", BCB.id, "Policy interest rate set by Copom"), "Selic target", Units.percentPerYear,
        LocalDate.parse("1999-03-05"), Frequency.DAILY, 0, 2, RevisionPolicy(RevisionScope.Latest(60), Duration.ofDays(1)), scheduled = true,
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
    // 20714 is the rate on all credit: the Banco Central names it "Taxa média de juros das operações de crédito - Total",
    // and the non-earmarked total is 20717. It was first registered as the non-earmarked rate. A series cannot change
    // its indicator, so the indicator keeps its misleading id and now describes what the series really is.
    monthly(
        20714, "credit-interest-nonearmarked", "Taxa média de juros das operações de crédito - Total", "Average interest rate on credit, total", Units.percentPerYear, "2011-03-01",
        description = "Average interest rate on all credit operations, earmarked and non-earmarked. The id of this indicator is a misnomer",
    ),
    monthly(13762, "gross-government-debt", "Dívida bruta do governo geral/PIB", "General government gross debt to GDP", Units.percent, "2006-12-01", description = "General government gross debt as a share of GDP"),
    monthly(4513, "public-net-debt", "Dívida líquida do setor público/PIB", "Public sector net debt to GDP", Units.percent, "2001-12-01", description = "Public sector net debt as a share of GDP"),

    // Money: end-of-month balances.
    of(27791, indicator("money-m1", "Meios de pagamento - M1", "Money supply M1, end-of-month balance"), "Money supply M1, end-of-month balance", Units.brlThousand, "2002-01-01", MONEY_AND_CREDIT),
    of(
        27810, indicator("money-m2", "Meios de pagamento amplos - M2", "Broad money M2, end-of-month balance"),
        "Broad money M2, end-of-month balance", Units.brlThousand, "2001-12-01", MONEY_AND_CREDIT,
    ),
    of(
        27813, indicator("money-m3", "Meios de pagamento amplos - M3", "Broad money M3, end-of-month balance"),
        "Broad money M3, end-of-month balance", Units.brlThousand, "2001-12-01", MONEY_AND_CREDIT,
    ),
    of(
        27815, indicator("money-m4", "Meios de pagamento amplos - M4", "Broad money M4, end-of-month balance"),
        "Broad money M4, end-of-month balance", Units.brlThousand, "2001-12-01", MONEY_AND_CREDIT,
    ),
    // The source starts in 1946, in the currencies of the time. We start with the real, in July 1994.
    of(
        1788, indicator("monetary-base", "Base monetária restrita", "Monetary base (restricted), end-of-month balance"),
        "Monetary base (restricted), end-of-month balance", Units.brlThousand, "1994-07-01", MONEY_AND_CREDIT,
    ),

    // Credit outstanding, by borrower and by source of funds. Series 20539 above is the total.
    of(20540, CREDIT_BALANCE, "Credit outstanding to legal entities", Units.brlMillion, "2007-03-01", MONEY_AND_CREDIT, CORPORATIONS),
    of(20541, CREDIT_BALANCE, "Credit outstanding to individuals", Units.brlMillion, "2007-03-01", MONEY_AND_CREDIT, INDIVIDUALS),
    of(20542, CREDIT_BALANCE, "Non-earmarked credit outstanding", Units.brlMillion, "2007-03-01", MONEY_AND_CREDIT, FREE),
    of(20593, CREDIT_BALANCE, "Earmarked credit outstanding", Units.brlMillion, "2007-03-01", MONEY_AND_CREDIT, EARMARKED),
    of(20543, CREDIT_BALANCE, "Non-earmarked credit outstanding to legal entities", Units.brlMillion, "2007-03-01", MONEY_AND_CREDIT, CORPORATIONS, FREE),
    of(20570, CREDIT_BALANCE, "Non-earmarked credit outstanding to individuals", Units.brlMillion, "2007-03-01", MONEY_AND_CREDIT, INDIVIDUALS, FREE),
    of(20594, CREDIT_BALANCE, "Earmarked credit outstanding to legal entities", Units.brlMillion, "2007-03-01", MONEY_AND_CREDIT, CORPORATIONS, EARMARKED),
    of(20606, CREDIT_BALANCE, "Earmarked credit outstanding to individuals", Units.brlMillion, "2007-03-01", MONEY_AND_CREDIT, INDIVIDUALS, EARMARKED),

    // New lending.
    of(20631, NEW_LENDING, "New lending, total", Units.brlMillion, "2011-03-01", MONEY_AND_CREDIT),
    of(20632, NEW_LENDING, "New lending to legal entities", Units.brlMillion, "2011-03-01", MONEY_AND_CREDIT, CORPORATIONS),
    of(20633, NEW_LENDING, "New lending to individuals", Units.brlMillion, "2011-03-01", MONEY_AND_CREDIT, INDIVIDUALS),
    of(20635, NEW_LENDING, "New non-earmarked lending to legal entities", Units.brlMillion, "2011-03-01", MONEY_AND_CREDIT, CORPORATIONS, FREE),
    of(20662, NEW_LENDING, "New non-earmarked lending to individuals", Units.brlMillion, "2011-03-01", MONEY_AND_CREDIT, INDIVIDUALS, FREE),
    of(20685, NEW_LENDING, "New earmarked lending", Units.brlMillion, "2011-03-01", MONEY_AND_CREDIT, EARMARKED),
    of(20698, NEW_LENDING, "New earmarked lending to individuals", Units.brlMillion, "2011-03-01", MONEY_AND_CREDIT, INDIVIDUALS, EARMARKED),

    // Average interest rates.
    of(20715, CREDIT_RATE, "Average interest rate on credit to legal entities", Units.percentPerYear, "2011-03-01", MONEY_AND_CREDIT, CORPORATIONS),
    of(20716, CREDIT_RATE, "Average interest rate on credit to individuals", Units.percentPerYear, "2011-03-01", MONEY_AND_CREDIT, INDIVIDUALS),
    of(20717, CREDIT_RATE, "Average interest rate on non-earmarked credit, total", Units.percentPerYear, "2011-03-01", MONEY_AND_CREDIT, FREE),
    of(20718, CREDIT_RATE, "Average interest rate on non-earmarked credit to legal entities", Units.percentPerYear, "2011-03-01", MONEY_AND_CREDIT, CORPORATIONS, FREE),
    of(20740, CREDIT_RATE, "Average interest rate on non-earmarked credit to individuals", Units.percentPerYear, "2011-03-01", MONEY_AND_CREDIT, INDIVIDUALS, FREE),
    of(20756, CREDIT_RATE, "Average interest rate on earmarked credit", Units.percentPerYear, "2011-03-01", MONEY_AND_CREDIT, EARMARKED),
    of(20757, CREDIT_RATE, "Average interest rate on earmarked credit to legal entities", Units.percentPerYear, "2011-03-01", MONEY_AND_CREDIT, CORPORATIONS, EARMARKED),
    of(20768, CREDIT_RATE, "Average interest rate on earmarked credit to individuals", Units.percentPerYear, "2011-03-01", MONEY_AND_CREDIT, INDIVIDUALS, EARMARKED),

    // Average spreads.
    of(20783, CREDIT_SPREAD, "Average credit spread, total", Units.percentagePoints, "2011-03-01", MONEY_AND_CREDIT),
    of(20784, CREDIT_SPREAD, "Average credit spread, legal entities", Units.percentagePoints, "2011-03-01", MONEY_AND_CREDIT, CORPORATIONS),
    of(20785, CREDIT_SPREAD, "Average credit spread, individuals", Units.percentagePoints, "2011-03-01", MONEY_AND_CREDIT, INDIVIDUALS),
    of(20786, CREDIT_SPREAD, "Average spread on non-earmarked credit", Units.percentagePoints, "2011-03-01", MONEY_AND_CREDIT, FREE),
    of(20787, CREDIT_SPREAD, "Average spread on non-earmarked credit to legal entities", Units.percentagePoints, "2011-03-01", MONEY_AND_CREDIT, CORPORATIONS, FREE),
    of(20809, CREDIT_SPREAD, "Average spread on non-earmarked credit to individuals", Units.percentagePoints, "2011-03-01", MONEY_AND_CREDIT, INDIVIDUALS, FREE),
    of(20825, CREDIT_SPREAD, "Average spread on earmarked credit", Units.percentagePoints, "2011-03-01", MONEY_AND_CREDIT, EARMARKED),

    // Delinquency.
    of(21082, DELINQUENCY, "Credit delinquency rate, total", Units.percent, "2011-03-01", MONEY_AND_CREDIT),
    of(21083, DELINQUENCY, "Credit delinquency rate, legal entities", Units.percent, "2011-03-01", MONEY_AND_CREDIT, CORPORATIONS),
    of(21084, DELINQUENCY, "Credit delinquency rate, individuals", Units.percent, "2011-03-01", MONEY_AND_CREDIT, INDIVIDUALS),
    of(21085, DELINQUENCY, "Delinquency rate of non-earmarked credit", Units.percent, "2011-03-01", MONEY_AND_CREDIT, FREE),
    of(21086, DELINQUENCY, "Delinquency rate of non-earmarked credit to legal entities", Units.percent, "2011-03-01", MONEY_AND_CREDIT, CORPORATIONS, FREE),
    of(21112, DELINQUENCY, "Delinquency rate of non-earmarked credit to individuals", Units.percent, "2011-03-01", MONEY_AND_CREDIT, INDIVIDUALS, FREE),
    of(21132, DELINQUENCY, "Delinquency rate of earmarked credit", Units.percent, "2011-03-01", MONEY_AND_CREDIT, EARMARKED),
    of(21145, DELINQUENCY, "Delinquency rate of earmarked credit to individuals", Units.percent, "2011-03-01", MONEY_AND_CREDIT, INDIVIDUALS, EARMARKED),
    of(21151, REAL_ESTATE_DELINQUENCY, "Delinquency rate of earmarked real estate financing to individuals", Units.percent, "2011-03-01", MONEY_AND_CREDIT, INDIVIDUALS, EARMARKED),

    // Household debt (RNDBF income measure). Series 29037 and 29034 above are the totals; 29034 is seasonally adjusted.
    of(29038, DEBT_TO_INCOME_NO_HOUSING, "Household debt excluding housing loans, as a share of 12-month income", Units.percent, "2005-01-01", HOUSEHOLDS),
    of(29265, DEBT_SERVICE, "Household debt service ratio (not seasonally adjusted)", Units.percent, "2005-03-01", HOUSEHOLDS, UNADJUSTED),
    of(29035, DEBT_SERVICE_NO_HOUSING, "Household debt service ratio excluding housing loans (seasonally adjusted)", Units.percent, "2005-03-01", HOUSEHOLDS, ADJUSTED),
    of(29266, DEBT_SERVICE_NO_HOUSING, "Household debt service ratio excluding housing loans (not seasonally adjusted)", Units.percent, "2005-03-01", HOUSEHOLDS, UNADJUSTED),
    of(29033, DEBT_SERVICE_INTEREST, "Household debt service, interest only, as a share of income (seasonally adjusted)", Units.percent, "2005-03-01", HOUSEHOLDS, ADJUSTED),
    of(29264, DEBT_SERVICE_INTEREST, "Household debt service, interest only, as a share of income (not seasonally adjusted)", Units.percent, "2005-03-01", HOUSEHOLDS, UNADJUSTED),
    of(29036, DEBT_SERVICE_AMORTISATION, "Household debt service, amortisation only, as a share of income (seasonally adjusted)", Units.percent, "2005-03-01", HOUSEHOLDS, ADJUSTED),
    of(29263, DEBT_SERVICE_AMORTISATION, "Household debt service, amortisation only, as a share of income (not seasonally adjusted)", Units.percent, "2005-03-01", HOUSEHOLDS, UNADJUSTED),

    // Fiscal flows, below the line: positive is a deficit. Monthly, in reais.
    of(4649, PRIMARY, "Primary result, consolidated public sector, monthly flow (positive = deficit)", Units.brlMillion, "2001-12-01", FISCAL, PUBLIC_SECTOR),
    of(4616, INTEREST, "Nominal interest, consolidated public sector, monthly flow (positive = deficit)", Units.brlMillion, "2001-12-01", FISCAL, PUBLIC_SECTOR),
    of(4583, NOMINAL, "Nominal result, consolidated public sector, monthly flow (positive = deficit)", Units.brlMillion, "2001-12-01", FISCAL, PUBLIC_SECTOR),
    of(4639, PRIMARY, "Primary result, Federal Government and Banco Central, monthly flow (positive = deficit)", Units.brlMillion, "1991-02-01", FISCAL, FEDERAL_AND_CENTRAL_BANK),
    of(4606, INTEREST, "Nominal interest, Federal Government and Banco Central, monthly flow (positive = deficit)", Units.brlMillion, "1991-02-01", FISCAL, FEDERAL_AND_CENTRAL_BANK),
    of(4573, NOMINAL, "Nominal result, Federal Government and Banco Central, monthly flow (positive = deficit)", Units.brlMillion, "1991-02-01", FISCAL, FEDERAL_AND_CENTRAL_BANK),
    of(4640, PRIMARY, "Primary result, Federal Government, monthly flow (positive = deficit)", Units.brlMillion, "1999-01-01", FISCAL, FEDERAL),
    of(4607, INTEREST, "Nominal interest, Federal Government, monthly flow (positive = deficit)", Units.brlMillion, "1999-01-01", FISCAL, FEDERAL),
    of(4574, NOMINAL, "Nominal result, Federal Government, monthly flow (positive = deficit)", Units.brlMillion, "1999-01-01", FISCAL, FEDERAL),
    of(4642, PRIMARY, "Primary result, state and municipal governments, monthly flow (positive = deficit)", Units.brlMillion, "1991-02-01", FISCAL, STATES_AND_MUNICIPALITIES),
    of(4609, INTEREST, "Nominal interest, state and municipal governments, monthly flow (positive = deficit)", Units.brlMillion, "1991-02-01", FISCAL, STATES_AND_MUNICIPALITIES),
    of(4576, NOMINAL, "Nominal result, state and municipal governments, monthly flow (positive = deficit)", Units.brlMillion, "1991-02-01", FISCAL, STATES_AND_MUNICIPALITIES),

    // The same, accumulated over 12 months, as a share of GDP.
    of(5793, PRIMARY_TO_GDP, "Primary result, consolidated public sector, 12 months to GDP (positive = deficit)", Units.percent, "2002-11-01", FISCAL, PUBLIC_SECTOR),
    of(5760, INTEREST_TO_GDP, "Nominal interest, consolidated public sector, 12 months to GDP (positive = deficit)", Units.percent, "2002-11-01", FISCAL, PUBLIC_SECTOR),
    of(5727, NOMINAL_TO_GDP, "Nominal result, consolidated public sector, 12 months to GDP (positive = deficit)", Units.percent, "2002-11-01", FISCAL, PUBLIC_SECTOR),
    of(5783, PRIMARY_TO_GDP, "Primary result, Federal Government and Banco Central, 12 months to GDP (positive = deficit)", Units.percent, "1991-12-01", FISCAL, FEDERAL_AND_CENTRAL_BANK),
    of(5750, INTEREST_TO_GDP, "Nominal interest, Federal Government and Banco Central, 12 months to GDP (positive = deficit)", Units.percent, "1991-12-01", FISCAL, FEDERAL_AND_CENTRAL_BANK),
    of(5717, NOMINAL_TO_GDP, "Nominal result, Federal Government and Banco Central, 12 months to GDP (positive = deficit)", Units.percent, "1991-12-01", FISCAL, FEDERAL_AND_CENTRAL_BANK),
    of(5784, PRIMARY_TO_GDP, "Primary result, Federal Government, 12 months to GDP (positive = deficit)", Units.percent, "1999-12-01", FISCAL, FEDERAL),
    of(5751, INTEREST_TO_GDP, "Nominal interest, Federal Government, 12 months to GDP (positive = deficit)", Units.percent, "1999-12-01", FISCAL, FEDERAL),
    of(5718, NOMINAL_TO_GDP, "Nominal result, Federal Government, 12 months to GDP (positive = deficit)", Units.percent, "1999-12-01", FISCAL, FEDERAL),
    of(5786, PRIMARY_TO_GDP, "Primary result, state and municipal governments, 12 months to GDP (positive = deficit)", Units.percent, "1991-12-01", FISCAL, STATES_AND_MUNICIPALITIES),
    of(5753, INTEREST_TO_GDP, "Nominal interest, state and municipal governments, 12 months to GDP (positive = deficit)", Units.percent, "1991-12-01", FISCAL, STATES_AND_MUNICIPALITIES),
    of(5720, NOMINAL_TO_GDP, "Nominal result, state and municipal governments, 12 months to GDP (positive = deficit)", Units.percent, "1991-12-01", FISCAL, STATES_AND_MUNICIPALITIES),

    // Government debt. Series 4513 and 13762 above are the headline shares of GDP.
    of(4478, NET_DEBT, "Net debt of the consolidated public sector, balance in reais", Units.brlMillion, "2001-12-01", FISCAL, PUBLIC_SECTOR),
    of(4503, NET_DEBT_TO_GDP, "Net debt of the Federal Government and Banco Central to GDP", Units.percent, "2002-01-01", FISCAL, FEDERAL_AND_CENTRAL_BANK),
    of(4505, NET_DEBT_TO_GDP, "Net debt of the Banco Central to GDP", Units.percent, "2002-01-01", FISCAL, CENTRAL_BANK),
    of(4538, NET_DEBT_USD, "Net debt of the Federal Government and Banco Central, balance in US dollars", Units.usdMillion, "1991-02-01", FISCAL, FEDERAL_AND_CENTRAL_BANK),
    of(4536, GENERAL_NET_DEBT, "General government net debt to GDP", Units.percent, "2002-01-01", FISCAL, GENERAL_GOVERNMENT),
    of(13761, GROSS_DEBT, "General government gross debt, balance in reais (methodology since 2008)", Units.brlMillion, "2006-12-01", FISCAL, GENERAL_GOVERNMENT),

    // External sector.
    of(22701, indicator("current-account-balance", "Transações correntes - saldo", "Current account balance, monthly"), "Current account balance, monthly", Units.usdMillion, "1995-01-01", EXTERNAL),
    of(
        23079, indicator("current-account-balance-to-gdp", "Transações correntes acumulado em 12 meses/PIB", "Current account balance, 12 months to GDP"),
        "Current account balance, 12 months to GDP", Units.percent, "1995-01-01", EXTERNAL,
    ),
    of(
        22707, indicator("goods-trade-balance-bop", "Balança comercial - Balanço de Pagamentos - saldo", "Goods trade balance, balance of payments basis, monthly"),
        "Goods trade balance, balance of payments basis, monthly", Units.usdMillion, "1995-01-01", EXTERNAL,
    ),
    of(
        22885, indicator("direct-investment-in-brazil", "Investimentos diretos no país - IDP - líquido", "Direct investment in Brazil, net, monthly"),
        "Direct investment in Brazil, net, monthly", Units.usdMillion, "1995-01-01", EXTERNAL,
    ),
    of(
        23080, indicator("direct-investment-in-brazil-to-gdp", "Investimento direto no país acumulado em 12 meses/PIB", "Direct investment in Brazil, 12 months to GDP"),
        "Direct investment in Brazil, 12 months to GDP", Units.percent, "1995-01-01", EXTERNAL,
    ),
    of(
        3546, indicator("international-reserves", "Reservas internacionais - Total - mensal", "International reserves, total, monthly"),
        "International reserves, total, monthly", Units.usdMillion, "1971-01-01", EXTERNAL,
    ),
    daily(
        13621, indicator("international-reserves-daily", "Reservas internacionais - Total - diária", "International reserves, total, daily"),
        "International reserves, total, daily", Units.usdMillion, "1998-09-01",
        RevisionPolicy(RevisionScope.Latest(20), Duration.ofDays(7)),
    ),
    daily(
        13982, indicator("international-reserves-liquidity", "Reservas internacionais - Conceito liquidez - Total - diária", "International reserves, liquidity concept, daily"),
        "International reserves, liquidity concept, daily", Units.usdMillion, "2008-01-02",
        RevisionPolicy(RevisionScope.Latest(20), Duration.ofDays(7)),
    ),

    // Real exchange rates.
    of(
        11752, indicator("real-effective-exchange-rate-ipca", "Taxa de câmbio real efetiva (IPCA)", "Real effective exchange rate index (IPCA deflated), June 1994 = 100"),
        "Real effective exchange rate index (IPCA deflated), June 1994 = 100", Units.index1994June, "1988-01-01", REAL_EXCHANGE,
    ),
    of(
        11753, indicator("real-exchange-rate-usd-ipca", "Taxa de câmbio real (IPCA) - Dólar americano", "Real exchange rate index against the US dollar (IPCA deflated), June 1994 = 100"),
        "Real exchange rate index against the US dollar (IPCA deflated), June 1994 = 100", Units.index1994June, "1988-02-01", REAL_EXCHANGE,
    ),

    // Housing collateral values, monthly GDP and economic activity.
    of(
        21340,
        indicator(
            "residential-collateral-value-index", "Índice de Valores de Garantia de Imóveis Residenciais Financiados (IVG-R)",
            "Index of collateral values of financed residential property (IVG-R), March 2001 = 100",
        ),
        "Index of collateral values of financed residential property (IVG-R), March 2001 = 100", Units.index2001March, "2001-03-01", COLLATERAL,
    ),
    of(
        4380, indicator("gdp-monthly-current-prices", "PIB mensal - Valores correntes", "Monthly GDP at current prices (Banco Central series)"),
        "Monthly GDP at current prices (Banco Central series)", Units.brlMillion, "1990-02-01", MONTHLY_GDP,
    ),
    of(
        4382, indicator("gdp-12-month-current-prices", "PIB acumulado dos últimos 12 meses - Valores correntes", "GDP accumulated over 12 months at current prices (Banco Central series)"),
        "GDP accumulated over 12 months at current prices (Banco Central series)", Units.brlMillion, "1990-02-01", MONTHLY_GDP,
    ),
    of(24363, IBC_BR, "Economic Activity Index (IBC-Br), not seasonally adjusted", Units.index, "2003-01-01", ACTIVITY, UNADJUSTED),
    of(24364, IBC_BR, "Economic Activity Index (IBC-Br), seasonally adjusted", Units.index, "2003-01-01", ACTIVITY, ADJUSTED),
) + STATE_ACTIVITY + REGION_ACTIVITY

/** The Banco Central's time series system: one dataset, one API, one line per series in [SGS_SERIES]. */
internal fun bcbSgs(url: String, entries: List<SgsEntry> = SGS_SERIES): PortfolioPart {
    val sgs = Dataset("bcb-sgs", "SGS", "Sistema Gerenciador de Séries Temporais", BCB.id)
    val api = Distribution("bcb-sgs-api", sgs.id, "SGS API", url)
    val descriptors = entries.map {
        SeriesDescriptor(
            it.id, api.id,
            when (it.frequency) {
                Frequency.MONTHLY -> EveryMonths.MONTHLY
                Frequency.DAILY -> EveryDay
                else -> BankHolidays.businessDays
            },
            AfterPeriodEnds(Duration.ofDays(it.earliest), Duration.ofDays(it.latest), KNOWLEDGE_ZONE), HistoricalCoverage(it.from), it.revisions, Duration.ofHours(6),
        )
    }
    return PortfolioPart(
        sources = listOf(BCB),
        datasets = listOf(sgs),
        distributions = listOf(api),
        indicators = entries.map { it.indicator }.distinct(),
        series = entries.map { Series(it.id, it.code.toString(), it.title, it.indicator.id, sgs.id, it.frequency, it.transformation, it.unit, it.geography + it.dimensions) },
        services = listOf(
            SgsService(
                sgs, api, descriptors, entries.associate { it.id to it.code }, entries.filter { it.frequency == Frequency.MONTHLY }.mapTo(mutableSetOf()) { it.id },
                entries.filter { it.scheduled }.mapTo(mutableSetOf()) { it.id },
            ),
        ),
    )
}
