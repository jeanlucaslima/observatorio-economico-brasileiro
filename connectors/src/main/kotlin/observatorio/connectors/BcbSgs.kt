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
private val NEW_LENDING = indicator("credit-new-lending", "Concessões de crédito", "New credit granted in the month: a flow, not a balance. The non-earmarked totals and their borrower totals leave out revolving and instalment credit on cards, while the card totals include them, so modalities do not add to the totals. Seasonally adjusted series are adjusted one by one and do not add either")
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

private val STATE_GOVERNMENTS = sector("state-governments", "Governos estaduais")
private val MUNICIPAL_GOVERNMENTS = sector("municipal-governments", "Governos municipais")
private val STATE_OWNED_COMPANIES = sector("state-owned-companies", "Empresas estatais")

private val REGIONAL_CREDIT = 45L to 100L
private val PRICES = 8L to 45L
private val COMMODITY_PRICES = 1L to 45L
private val MONTH_RATE = 0L to 10L
private val SAVINGS = 4L to 40L
private val FORMAL_JOBS = 25L to 65L
private val FORMAL_JOBS_ADJUSTED = 50L to 100L

private fun modality(code: String, label: String) = Dimension("credit-modality", "observatorio-credit-modality", code, label)

private val PAYROLL_DEDUCTED = modality("payroll-deducted-personal", "Crédito pessoal consignado")
private val NON_PAYROLL = modality("non-payroll-personal", "Crédito pessoal não consignado")
private val VEHICLES = modality("vehicle-purchase", "Aquisição de veículos")
private val CARD_REVOLVING = modality("credit-card-revolving", "Cartão de crédito rotativo")
private val CARD_INSTALMENT = modality("credit-card-instalment", "Cartão de crédito parcelado")
private val CARD_TOTAL = modality("credit-card-total", "Cartão de crédito total")
private val OVERDRAFT = modality("overdraft", "Cheque especial")
private val REAL_ESTATE = modality("real-estate-financing", "Financiamento imobiliário")
private val RURAL = modality("rural", "Crédito rural")
private val WORKING_CAPITAL = modality("working-capital", "Capital de giro")
private val RECEIVABLES = modality("receivables-discount", "Desconto de duplicatas e recebíveis")
private val BNDES = modality("bndes", "Financiamento com recursos do BNDES")

private val IPCA_CORE = indicator(
    "ipca-core-inflation", "IPCA - Núcleos", "Core measures of IPCA inflation, computed by the Banco Central from IBGE's index: change on the previous month",
)
private val IPCA_AGGREGATE = indicator(
    "ipca-aggregate-inflation", "IPCA - Classificações analíticas",
    "IPCA inflation of the Banco Central's analytical groupings of its items: change on the previous month",
)
private val IPCA_DIFFUSION = indicator("ipca-diffusion", "IPCA - Índice de difusão", "Diffusion index of the IPCA, computed by the Banco Central")
private val COMMODITIES = indicator("commodity-index-brazil", "Índice de Commodities - Brasil (IC-Br)", "Central Bank Commodity Index for Brazil (IC-Br)")

private fun core(code: String, label: String) = Dimension("core-measure", "observatorio-ipca-core", code, label)

private fun aggregate(code: String, label: String) = Dimension("price-group", "observatorio-ipca-group", code, label)

private fun commodity(code: String, label: String) = Dimension("commodity-group", "observatorio-commodity-group", code, label)

private fun currency(code: String, label: String) = Dimension("price-currency", "observatorio-currency", code, label)

/** A change on the previous month, in percent. */
private fun change(code: Int, indicator: Indicator, title: String, from: String, vararg dimensions: Dimension) = SgsEntry(
    code, indicator, title, Units.percent, LocalDate.parse(from), earliest = PRICES.first, latest = PRICES.second,
    transformation = Transformation.CHANGE_ON_PREVIOUS_PERIOD, dimensions = dimensions.toList(),
)

private val CDI_MONTH = indicator("cdi-accumulated-month", "Taxa CDI acumulada no mês", "CDI rate accumulated in the month, computed by the Banco Central")
private val SELIC_MONTH = indicator("selic-accumulated-month", "Taxa Selic acumulada no mês", "Selic rate accumulated in the month")
private val SELIC_MONTH_ANNUALISED = indicator(
    "selic-accumulated-month-annualised", "Taxa Selic acumulada no mês anualizada", "Selic rate accumulated in the month, annualised on 252 business days",
)
private val TJLP = indicator("long-term-interest-rate-tjlp", "Taxa de juros de longo prazo - TJLP", "Long-term interest rate (TJLP), set by the National Monetary Council")
private val TLP_JM = indicator("long-term-rate-tlp-jm", "Jm - Taxa mensal para cálculo da TLP", "Jm, the monthly rate used to calculate the long-term rate (TLP)")
private val SAVINGS_BALANCE = indicator("savings-deposits-balance", "Saldo de depósitos de poupança - SBPE e rural", "Balance of savings deposits (SBPE and rural)")

private val FORMAL_JOB_STOCK = indicator(
    "formal-jobs-stock", "Estoque de empregos formais (Novo Caged)",
    "Formal jobs at the end of the month. Produced by the Ministério do Trabalho e Emprego (Novo Caged) and republished by the Banco Central, " +
        "including declarations received late (com ajustes). The Banco Central chains months before 2020 from the old Caged",
)

/** The stock of formal jobs, which late declarations go on revising. */
private fun formalJobs(code: Int, activity: String, label: String, words: String, from: String, delay: Pair<Long, Long>, adjustment: Dimension) = SgsEntry(
    code, FORMAL_JOB_STOCK, "Formal jobs (Novo Caged, Ministry of Labour), $words", Units.count, LocalDate.parse(from),
    earliest = delay.first, latest = delay.second, revisions = RevisionPolicy(RevisionScope.Latest(24), Duration.ofDays(30)),
    dimensions = listOf(Dimension("economic-activity", "observatorio-caged-activity", activity, label), adjustment),
)

/** IBGE codes of the states in the order of the source's codes, which is that of their names. */
private val STATES_BY_NAME = listOf(
    "12", "27", "16", "13", "29", "23", "53", "32", "52", "21", "51", "50", "31", "15",
    "25", "41", "26", "22", "33", "24", "43", "11", "14", "42", "35", "28", "17",
)

/**
 * Credit by state, from the Banco Central's credit information system (SCR): by the debtor's tax address. The balance
 * of individuals is 14002 onwards, of legal entities 14029 onwards, and the delinquency of all debtors 15925 onwards.
 */
private val STATE_CREDIT: List<SgsEntry> = STATES_BY_NAME.flatMapIndexed { i, state ->
    val name = STATES.toMap().getValue(state)
    val place = listOf(Dimension.geography(GeographyScheme.STATE, state, name))
    listOf(
        of(14002 + i, CREDIT_BALANCE, "Credit outstanding to individuals, $name", Units.brlMillion, "2004-01-01", REGIONAL_CREDIT, INDIVIDUALS, geography = place),
        of(14029 + i, CREDIT_BALANCE, "Credit outstanding to legal entities, $name", Units.brlMillion, "2004-01-01", REGIONAL_CREDIT, CORPORATIONS, geography = place),
        of(15925 + i, DELINQUENCY, "Credit delinquency rate (over 90 days), $name", Units.percent, "2004-01-01", REGIONAL_CREDIT, geography = place),
    )
}

/** Credit of the main modalities: balance, average rate, delinquency and new lending. */
private val CREDIT_MODALITIES: List<SgsEntry> = listOf(
    of(20579, CREDIT_BALANCE, "Credit outstanding, payroll-deducted personal credit, individuals (non-earmarked)", Units.brlMillion, "2007-03-01", MONEY_AND_CREDIT, INDIVIDUALS, FREE, PAYROLL_DEDUCTED),
    of(20747, CREDIT_RATE, "Average interest rate, payroll-deducted personal credit, individuals (non-earmarked)", Units.percentPerYear, "2004-01-01", MONEY_AND_CREDIT, INDIVIDUALS, FREE, PAYROLL_DEDUCTED),
    of(21119, DELINQUENCY, "Delinquency rate, payroll-deducted personal credit, individuals (non-earmarked)", Units.percent, "2011-03-01", MONEY_AND_CREDIT, INDIVIDUALS, FREE, PAYROLL_DEDUCTED),
    of(20671, NEW_LENDING, "New lending, payroll-deducted personal credit, individuals (non-earmarked)", Units.brlMillion, "2011-03-01", MONEY_AND_CREDIT, INDIVIDUALS, FREE, PAYROLL_DEDUCTED),
    of(20574, CREDIT_BALANCE, "Credit outstanding, personal credit not deducted from payroll, individuals (non-earmarked)", Units.brlMillion, "2007-03-01", MONEY_AND_CREDIT, INDIVIDUALS, FREE, NON_PAYROLL),
    of(20742, CREDIT_RATE, "Average interest rate, personal credit not deducted from payroll, individuals (non-earmarked)", Units.percentPerYear, "2011-03-01", MONEY_AND_CREDIT, INDIVIDUALS, FREE, NON_PAYROLL),
    of(21114, DELINQUENCY, "Delinquency rate, personal credit not deducted from payroll, individuals (non-earmarked)", Units.percent, "2011-03-01", MONEY_AND_CREDIT, INDIVIDUALS, FREE, NON_PAYROLL),
    of(20666, NEW_LENDING, "New lending, personal credit not deducted from payroll, individuals (non-earmarked)", Units.brlMillion, "2011-03-01", MONEY_AND_CREDIT, INDIVIDUALS, FREE, NON_PAYROLL),
    of(20581, CREDIT_BALANCE, "Credit outstanding, vehicle financing, individuals (non-earmarked)", Units.brlMillion, "2007-03-01", MONEY_AND_CREDIT, INDIVIDUALS, FREE, VEHICLES),
    of(20749, CREDIT_RATE, "Average interest rate, vehicle financing, individuals (non-earmarked)", Units.percentPerYear, "2000-06-01", MONEY_AND_CREDIT, INDIVIDUALS, FREE, VEHICLES),
    of(21121, DELINQUENCY, "Delinquency rate, vehicle financing, individuals (non-earmarked)", Units.percent, "2011-03-01", MONEY_AND_CREDIT, INDIVIDUALS, FREE, VEHICLES),
    of(20673, NEW_LENDING, "New lending, vehicle financing, individuals (non-earmarked)", Units.brlMillion, "2011-03-01", MONEY_AND_CREDIT, INDIVIDUALS, FREE, VEHICLES),
    of(20587, CREDIT_BALANCE, "Credit outstanding, revolving credit card credit, individuals (non-earmarked)", Units.brlMillion, "2007-03-01", MONEY_AND_CREDIT, INDIVIDUALS, FREE, CARD_REVOLVING),
    of(22022, CREDIT_RATE, "Average interest rate, revolving credit card credit, individuals (non-earmarked)", Units.percentPerYear, "2011-03-01", MONEY_AND_CREDIT, INDIVIDUALS, FREE, CARD_REVOLVING),
    of(21127, DELINQUENCY, "Delinquency rate, revolving credit card credit, individuals (non-earmarked)", Units.percent, "2011-03-01", MONEY_AND_CREDIT, INDIVIDUALS, FREE, CARD_REVOLVING),
    of(20679, NEW_LENDING, "New lending, revolving credit card credit, individuals (non-earmarked)", Units.brlMillion, "2011-03-01", MONEY_AND_CREDIT, INDIVIDUALS, FREE, CARD_REVOLVING),
    of(20588, CREDIT_BALANCE, "Credit outstanding, instalment credit card credit, individuals (non-earmarked)", Units.brlMillion, "2007-03-01", MONEY_AND_CREDIT, INDIVIDUALS, FREE, CARD_INSTALMENT),
    of(22023, CREDIT_RATE, "Average interest rate, instalment credit card credit, individuals (non-earmarked)", Units.percentPerYear, "2011-03-01", MONEY_AND_CREDIT, INDIVIDUALS, FREE, CARD_INSTALMENT),
    of(21128, DELINQUENCY, "Delinquency rate, instalment credit card credit, individuals (non-earmarked)", Units.percent, "2011-03-01", MONEY_AND_CREDIT, INDIVIDUALS, FREE, CARD_INSTALMENT),
    of(20680, NEW_LENDING, "New lending, instalment credit card credit, individuals (non-earmarked)", Units.brlMillion, "2011-03-01", MONEY_AND_CREDIT, INDIVIDUALS, FREE, CARD_INSTALMENT),
    of(20590, CREDIT_BALANCE, "Credit outstanding, all credit card credit, individuals (non-earmarked)", Units.brlMillion, "2007-03-01", MONEY_AND_CREDIT, INDIVIDUALS, FREE, CARD_TOTAL),
    of(22024, CREDIT_RATE, "Average interest rate, all credit card credit, individuals (non-earmarked)", Units.percentPerYear, "2011-03-01", MONEY_AND_CREDIT, INDIVIDUALS, FREE, CARD_TOTAL),
    of(21129, DELINQUENCY, "Delinquency rate, all credit card credit, individuals (non-earmarked)", Units.percent, "2011-03-01", MONEY_AND_CREDIT, INDIVIDUALS, FREE, CARD_TOTAL),
    of(20682, NEW_LENDING, "New lending, all credit card credit, individuals (non-earmarked)", Units.brlMillion, "2011-03-01", MONEY_AND_CREDIT, INDIVIDUALS, FREE, CARD_TOTAL),
    of(20573, CREDIT_BALANCE, "Credit outstanding, overdraft (cheque especial), individuals (non-earmarked)", Units.brlMillion, "2007-03-01", MONEY_AND_CREDIT, INDIVIDUALS, FREE, OVERDRAFT),
    of(20741, CREDIT_RATE, "Average interest rate, overdraft (cheque especial), individuals (non-earmarked)", Units.percentPerYear, "1994-07-01", MONEY_AND_CREDIT, INDIVIDUALS, FREE, OVERDRAFT),
    of(21113, DELINQUENCY, "Delinquency rate, overdraft (cheque especial), individuals (non-earmarked)", Units.percent, "2011-03-01", MONEY_AND_CREDIT, INDIVIDUALS, FREE, OVERDRAFT),
    of(20665, NEW_LENDING, "New lending, overdraft (cheque especial), individuals (non-earmarked)", Units.brlMillion, "2011-03-01", MONEY_AND_CREDIT, INDIVIDUALS, FREE, OVERDRAFT),
    of(20612, CREDIT_BALANCE, "Credit outstanding, real estate financing, individuals (earmarked)", Units.brlMillion, "2007-03-01", MONEY_AND_CREDIT, INDIVIDUALS, EARMARKED, REAL_ESTATE),
    of(20774, CREDIT_RATE, "Average interest rate, real estate financing, individuals (earmarked)", Units.percentPerYear, "2011-03-01", MONEY_AND_CREDIT, INDIVIDUALS, EARMARKED, REAL_ESTATE),
    of(20704, NEW_LENDING, "New lending, real estate financing, individuals (earmarked)", Units.brlMillion, "2011-03-01", MONEY_AND_CREDIT, INDIVIDUALS, EARMARKED, REAL_ESTATE),
    of(20609, CREDIT_BALANCE, "Credit outstanding, rural credit, individuals (earmarked)", Units.brlMillion, "2007-03-01", MONEY_AND_CREDIT, INDIVIDUALS, EARMARKED, RURAL),
    of(20771, CREDIT_RATE, "Average interest rate, rural credit, individuals (earmarked)", Units.percentPerYear, "2011-03-01", MONEY_AND_CREDIT, INDIVIDUALS, EARMARKED, RURAL),
    of(21148, DELINQUENCY, "Delinquency rate, rural credit, individuals (earmarked)", Units.percent, "2011-03-01", MONEY_AND_CREDIT, INDIVIDUALS, EARMARKED, RURAL),
    of(20701, NEW_LENDING, "New lending, rural credit, individuals (earmarked)", Units.brlMillion, "2011-03-01", MONEY_AND_CREDIT, INDIVIDUALS, EARMARKED, RURAL),
    of(20550, CREDIT_BALANCE, "Credit outstanding, working capital loans, legal entities (non-earmarked)", Units.brlMillion, "2007-03-01", MONEY_AND_CREDIT, CORPORATIONS, FREE, WORKING_CAPITAL),
    of(20725, CREDIT_RATE, "Average interest rate, working capital loans, legal entities (non-earmarked)", Units.percentPerYear, "2000-06-01", MONEY_AND_CREDIT, CORPORATIONS, FREE, WORKING_CAPITAL),
    of(21093, DELINQUENCY, "Delinquency rate, working capital loans, legal entities (non-earmarked)", Units.percent, "2011-03-01", MONEY_AND_CREDIT, CORPORATIONS, FREE, WORKING_CAPITAL),
    of(20642, NEW_LENDING, "New lending, working capital loans, legal entities (non-earmarked)", Units.brlMillion, "2011-03-01", MONEY_AND_CREDIT, CORPORATIONS, FREE, WORKING_CAPITAL),
    of(20544, CREDIT_BALANCE, "Credit outstanding, discount of trade bills and receivables, legal entities (non-earmarked)", Units.brlMillion, "2007-03-01", MONEY_AND_CREDIT, CORPORATIONS, FREE, RECEIVABLES),
    of(20719, CREDIT_RATE, "Average interest rate, discount of trade bills and receivables, legal entities (non-earmarked)", Units.percentPerYear, "1994-07-01", MONEY_AND_CREDIT, CORPORATIONS, FREE, RECEIVABLES),
    of(21087, DELINQUENCY, "Delinquency rate, discount of trade bills and receivables, legal entities (non-earmarked)", Units.percent, "2011-03-01", MONEY_AND_CREDIT, CORPORATIONS, FREE, RECEIVABLES),
    of(20636, NEW_LENDING, "New lending, discount of trade bills and receivables, legal entities (non-earmarked)", Units.brlMillion, "2011-03-01", MONEY_AND_CREDIT, CORPORATIONS, FREE, RECEIVABLES),
    of(20604, CREDIT_BALANCE, "Credit outstanding, financing with BNDES funds, legal entities (earmarked)", Units.brlMillion, "2007-03-01", MONEY_AND_CREDIT, CORPORATIONS, EARMARKED, BNDES),
    of(20767, CREDIT_RATE, "Average interest rate, financing with BNDES funds, legal entities (earmarked)", Units.percentPerYear, "2011-03-01", MONEY_AND_CREDIT, CORPORATIONS, EARMARKED, BNDES),
    of(21143, DELINQUENCY, "Delinquency rate, financing with BNDES funds, legal entities (earmarked)", Units.percent, "2011-03-01", MONEY_AND_CREDIT, CORPORATIONS, EARMARKED, BNDES),
    of(20696, NEW_LENDING, "New lending, financing with BNDES funds, legal entities (earmarked)", Units.brlMillion, "2011-03-01", MONEY_AND_CREDIT, CORPORATIONS, EARMARKED, BNDES),
)

// New credit granted (concessões): what was contracted in the month, not a daily average. The headline totals and the
// modalities held before are above and in [CREDIT_MODALITIES] and [PAYROLL_CREDIT]. A modality with a balance has the
// same dimensions as its balance. The totals leave out revolving and instalment card credit (20653, 20654, 20679,
// 20680), which the card totals include: the parts add to the total only without them.
private val REVOLVING = modality("revolving-total", "Crédito rotativo")
private val NON_REVOLVING = modality("non-revolving-total", "Crédito não rotativo")
private val WORKING_CAPITAL_UP_TO_A_YEAR = modality("working-capital-up-to-365-days", "Capital de giro com prazo de até 365 dias")
private val WORKING_CAPITAL_OVER_A_YEAR = modality("working-capital-over-365-days", "Capital de giro com prazo superior a 365 dias")
private val WORKING_CAPITAL_REVOLVING = modality("working-capital-revolving", "Capital de giro rotativo")
private val GUARANTEED_ACCOUNT = modality("guaranteed-account", "Conta garantida")
private val CHEQUE_DISCOUNT = modality("cheque-discount", "Desconto de cheques")
private val CARD_RECEIVABLES_ADVANCE = modality("credit-card-receivables-advance", "Antecipação de faturas de cartão de crédito")
private val OTHER_GOODS = modality("other-goods-purchase", "Aquisição de outros bens")
private val GOODS_TOTAL = modality("goods-purchase-total", "Aquisição de bens total")
private val LEASING = modality("leasing-total", "Arrendamento mercantil total")
private val VENDOR = modality("vendor", "Vendor")
private val COMPROR = modality("compror", "Compror")
private val CARD_CASH = modality("credit-card-cash", "Cartão de crédito à vista")
private val ACC = modality("advance-on-exchange-contracts", "Adiantamento sobre contratos de câmbio (ACC)")
private val IMPORT_FINANCING = modality("import-financing", "Financiamento a importações")
private val EXPORT_FINANCING = modality("export-financing", "Financiamento a exportações")
private val EXTERNAL_ONLENDING = modality("external-onlending", "Repasse externo")
private val OTHER_FREE = modality("other-non-earmarked", "Outros créditos livres")
private val PERSONAL_TOTAL = modality("personal-total", "Crédito pessoal total")
private val DEBT_COMPOSITION = modality("non-payroll-personal-debt-composition", "Crédito pessoal não consignado vinculado à composição de dívidas")
private val RURAL_MARKET = modality("rural-market-rates", "Crédito rural com taxas de mercado")
private val RURAL_REGULATED = modality("rural-regulated-rates", "Crédito rural com taxas reguladas")
private val REAL_ESTATE_MARKET = modality("real-estate-financing-market-rates", "Financiamento imobiliário com taxas de mercado")
private val REAL_ESTATE_REGULATED = modality("real-estate-financing-regulated-rates", "Financiamento imobiliário com taxas reguladas")
private val BNDES_WORKING_CAPITAL = modality("bndes-working-capital", "Capital de giro com recursos do BNDES")
private val BNDES_INVESTMENT = modality("bndes-investment", "Financiamento de investimentos com recursos do BNDES")
private val BNDES_AGROINDUSTRY = modality("bndes-agroindustrial", "Financiamento agroindustrial com recursos do BNDES")
private val MICROCREDIT = modality("microcredit-total", "Microcrédito total")
private val OTHER_EARMARKED = modality("other-earmarked", "Outros créditos direcionados")
private val SMALL_COMPANY_PROGRAMMES = modality("small-company-programmes", "Crédito de programas destinados ao fomento de micro, pequenas e médias empresas")

private fun granted(code: Int, title: String, vararg dimensions: Dimension, from: String = "2011-03-01") =
    of(code, NEW_LENDING, title, Units.brlMillion, from, MONEY_AND_CREDIT, *dimensions)

private fun grantedToCompanies(code: Int, words: String, modality: Dimension) =
    granted(code, "New lending, $words, legal entities (non-earmarked)", CORPORATIONS, FREE, modality)

private fun grantedToIndividuals(code: Int, words: String, modality: Dimension) =
    granted(code, "New lending, $words, individuals (non-earmarked)", INDIVIDUALS, FREE, modality)

private fun earmarkedToCompanies(code: Int, words: String, modality: Dimension) =
    granted(code, "New lending, $words, legal entities (earmarked)", CORPORATIONS, EARMARKED, modality)

private fun earmarkedToIndividuals(code: Int, words: String, modality: Dimension) =
    granted(code, "New lending, $words, individuals (earmarked)", INDIVIDUALS, EARMARKED, modality)

private val NEW_LENDING_DETAIL: List<SgsEntry> = listOf(
    granted(20634, "New non-earmarked lending", FREE),
    granted(20686, "New earmarked lending to legal entities", CORPORATIONS, EARMARKED),
    grantedToCompanies(28163, "non-revolving credit", NON_REVOLVING),
    grantedToCompanies(28164, "revolving credit (overdraft, guaranteed account and card purchases paid in full; not card revolving credit)", REVOLVING),
    grantedToCompanies(20637, "cheque discount", CHEQUE_DISCOUNT),
    grantedToCompanies(20638, "advance on credit card receivables", CARD_RECEIVABLES_ADVANCE),
    grantedToCompanies(20639, "working capital up to 365 days", WORKING_CAPITAL_UP_TO_A_YEAR),
    grantedToCompanies(20640, "working capital over 365 days", WORKING_CAPITAL_OVER_A_YEAR),
    grantedToCompanies(20641, "revolving working capital", WORKING_CAPITAL_REVOLVING),
    grantedToCompanies(20643, "guaranteed account (conta garantida)", GUARANTEED_ACCOUNT),
    grantedToCompanies(20644, "overdraft (cheque especial)", OVERDRAFT),
    grantedToCompanies(20645, "vehicle purchase", VEHICLES),
    grantedToCompanies(20646, "purchase of other goods", OTHER_GOODS),
    grantedToCompanies(20647, "purchase of goods, total", GOODS_TOTAL),
    grantedToCompanies(20650, "leasing, total", LEASING),
    grantedToCompanies(20651, "vendor", VENDOR),
    grantedToCompanies(20652, "compror", COMPROR),
    grantedToCompanies(20653, "revolving credit card credit", CARD_REVOLVING),
    grantedToCompanies(20654, "instalment credit card credit", CARD_INSTALMENT),
    grantedToCompanies(20655, "credit card purchases paid in full", CARD_CASH),
    grantedToCompanies(20656, "all credit card credit", CARD_TOTAL),
    grantedToCompanies(20657, "advances on exchange contracts (ACC)", ACC),
    grantedToCompanies(20658, "import financing", IMPORT_FINANCING),
    grantedToCompanies(20659, "export financing", EXPORT_FINANCING),
    grantedToCompanies(20660, "external onlending", EXTERNAL_ONLENDING),
    grantedToCompanies(20661, "other non-earmarked credit", OTHER_FREE),
    grantedToIndividuals(20663, "non-revolving credit", NON_REVOLVING),
    grantedToIndividuals(20664, "revolving credit (overdraft and card purchases paid in full; not card revolving credit)", REVOLVING),
    grantedToIndividuals(20667, "personal credit not deducted from payroll, tied to debt renegotiation (part of personal credit not deducted from payroll)", DEBT_COMPOSITION),
    grantedToIndividuals(20672, "personal credit, total", PERSONAL_TOTAL),
    grantedToIndividuals(20674, "purchase of other goods", OTHER_GOODS),
    grantedToIndividuals(20675, "purchase of goods, total", GOODS_TOTAL),
    grantedToIndividuals(20678, "leasing, total", LEASING),
    grantedToIndividuals(20681, "credit card purchases paid in full", CARD_CASH),
    grantedToIndividuals(20683, "cheque discount", CHEQUE_DISCOUNT),
    grantedToIndividuals(20684, "other non-earmarked credit", OTHER_FREE),
    earmarkedToCompanies(20687, "rural credit at market rates", RURAL_MARKET),
    earmarkedToCompanies(20688, "rural credit at regulated rates", RURAL_REGULATED),
    earmarkedToCompanies(20689, "rural credit", RURAL),
    earmarkedToCompanies(20690, "real estate financing at market rates", REAL_ESTATE_MARKET),
    earmarkedToCompanies(20691, "real estate financing at regulated rates", REAL_ESTATE_REGULATED),
    earmarkedToCompanies(20692, "real estate financing", REAL_ESTATE),
    earmarkedToCompanies(20693, "working capital with BNDES funds", BNDES_WORKING_CAPITAL),
    earmarkedToCompanies(20694, "investment financing with BNDES funds", BNDES_INVESTMENT),
    earmarkedToCompanies(20695, "agroindustrial financing with BNDES funds", BNDES_AGROINDUSTRY),
    earmarkedToCompanies(20697, "other earmarked credit (from November 2025 without the programmes for smaller companies, stated apart)", OTHER_EARMARKED),
    granted(29969, "New lending, programmes for micro, small and medium companies, legal entities (earmarked; inside other earmarked credit until October 2025)", CORPORATIONS, EARMARKED, SMALL_COMPANY_PROGRAMMES, from = "2025-11-01"),
    earmarkedToIndividuals(20699, "rural credit at market rates", RURAL_MARKET),
    earmarkedToIndividuals(20700, "rural credit at regulated rates", RURAL_REGULATED),
    earmarkedToIndividuals(20702, "real estate financing at market rates", REAL_ESTATE_MARKET),
    earmarkedToIndividuals(20703, "real estate financing at regulated rates", REAL_ESTATE_REGULATED),
    earmarkedToIndividuals(20708, "financing with BNDES funds", BNDES),
    earmarkedToIndividuals(20712, "microcredit", MICROCREDIT),
    earmarkedToIndividuals(20713, "other earmarked credit", OTHER_EARMARKED),
    granted(24439, "New lending, total (seasonally adjusted)", ADJUSTED),
    granted(24440, "New lending to legal entities (seasonally adjusted)", CORPORATIONS, ADJUSTED),
    granted(24441, "New lending to individuals (seasonally adjusted)", INDIVIDUALS, ADJUSTED),
    granted(24442, "New non-earmarked lending (seasonally adjusted)", FREE, ADJUSTED),
    granted(24443, "New non-earmarked lending to legal entities (seasonally adjusted)", CORPORATIONS, FREE, ADJUSTED),
    granted(24444, "New non-earmarked lending to individuals (seasonally adjusted)", INDIVIDUALS, FREE, ADJUSTED),
    granted(24445, "New earmarked lending (seasonally adjusted)", EARMARKED, ADJUSTED),
    granted(24446, "New earmarked lending to legal entities (seasonally adjusted)", CORPORATIONS, EARMARKED, ADJUSTED),
    granted(24447, "New earmarked lending to individuals (seasonally adjusted)", INDIVIDUALS, EARMARKED, ADJUSTED),
)

private val INFLATION: List<SgsEntry> = listOf(
    change(11427, IPCA_CORE, "IPCA core inflation, exclusion core EX0, monthly change", "1991-01-01", core("ex0", "Núcleo por exclusão EX0")),
    change(16121, IPCA_CORE, "IPCA core inflation, exclusion core EX1, monthly change", "1991-01-01", core("ex1", "Núcleo por exclusão EX1")),
    change(27838, IPCA_CORE, "IPCA core inflation, exclusion core EX2, monthly change", "1991-01-01", core("ex2", "Núcleo por exclusão EX2")),
    change(27839, IPCA_CORE, "IPCA core inflation, exclusion core EX3, monthly change", "1991-01-01", core("ex3", "Núcleo por exclusão EX3")),
    change(11426, IPCA_CORE, "IPCA core inflation, trimmed means without smoothing, monthly change", "1991-01-01", core("trimmed-means", "Médias aparadas sem suavização")),
    change(4466, IPCA_CORE, "IPCA core inflation, trimmed means with smoothing, monthly change", "1991-12-01", core("trimmed-means-smoothed", "Médias aparadas com suavização")),
    change(16122, IPCA_CORE, "IPCA core inflation, double weight, monthly change", "1995-01-01", core("double-weight", "Dupla ponderação")),
    change(28750, IPCA_CORE, "IPCA core inflation, 55th percentile, monthly change", "1991-01-01", core("percentile-55", "Percentil 55")),
    change(28751, IPCA_CORE, "IPCA core inflation, excluding food and energy (EX-FE), monthly change", "1991-01-01", core("ex-food-and-energy", "Ex-alimentação e energia (EX-FE)")),
    change(4447, IPCA_AGGREGATE, "IPCA, tradables, monthly change", "1991-01-01", aggregate("tradables", "Comercializáveis")),
    change(4448, IPCA_AGGREGATE, "IPCA, non-tradables, monthly change", "1991-01-01", aggregate("non-tradables", "Não comercializáveis")),
    change(4449, IPCA_AGGREGATE, "IPCA, administered (monitored) prices, monthly change", "1991-01-01", aggregate("administered", "Preços administrados (monitorados)")),
    change(11428, IPCA_AGGREGATE, "IPCA, market (non-administered) prices, monthly change", "1991-01-01", aggregate("market-prices", "Preços livres")),
    change(10844, IPCA_AGGREGATE, "IPCA, services, monthly change", "1991-01-01", aggregate("services", "Serviços")),
    of(21379, IPCA_DIFFUSION, "IPCA diffusion index", Units.percent, "1991-01-01", PRICES),
    of(27574, COMMODITIES, "Commodity index IC-Br, all commodities, in reais", Units.index, "1998-01-01", COMMODITY_PRICES, commodity("all", "Total"), currency("brl", "Reais")),
    of(27575, COMMODITIES, "Commodity index IC-Br, agriculture, in reais", Units.index, "1998-01-01", COMMODITY_PRICES, commodity("agriculture", "Agropecuária"), currency("brl", "Reais")),
    of(27576, COMMODITIES, "Commodity index IC-Br, metals, in reais", Units.index, "1998-01-01", COMMODITY_PRICES, commodity("metal", "Metal"), currency("brl", "Reais")),
    of(27577, COMMODITIES, "Commodity index IC-Br, energy, in reais", Units.index, "1998-01-01", COMMODITY_PRICES, commodity("energy", "Energia"), currency("brl", "Reais")),
    of(29042, COMMODITIES, "Commodity index IC-Br, all commodities, in US dollars", Units.index, "1998-01-01", COMMODITY_PRICES, commodity("all", "Total"), currency("usd", "Dólares dos EUA")),
    of(29041, COMMODITIES, "Commodity index IC-Br, agriculture, in US dollars", Units.index, "1998-01-01", COMMODITY_PRICES, commodity("agriculture", "Agropecuária"), currency("usd", "Dólares dos EUA")),
    of(29040, COMMODITIES, "Commodity index IC-Br, metals, in US dollars", Units.index, "1998-01-01", COMMODITY_PRICES, commodity("metal", "Metal"), currency("usd", "Dólares dos EUA")),
    of(29039, COMMODITIES, "Commodity index IC-Br, energy, in US dollars", Units.index, "1998-01-01", COMMODITY_PRICES, commodity("energy", "Energia"), currency("usd", "Dólares dos EUA")),
)

// Reference rates and savings. The monthly ones are listed for the running month too, which SgsService leaves out.
// The daily CDI (series 12) is Cetip's, now B3, so it is not here.
// The daily net inflow of savings (series 24) goes back to 1991; we start with the real, in July 1994.
private val RATES_AND_SAVINGS: List<SgsEntry> = listOf(
    of(4391, CDI_MONTH, "CDI accumulated in the month", Units.percentPerMonth, "1986-08-01", MONTH_RATE),
    of(4390, SELIC_MONTH, "Selic accumulated in the month", Units.percentPerMonth, "1986-08-01", MONTH_RATE),
    of(4189, SELIC_MONTH_ANNUALISED, "Selic accumulated in the month, annualised (252 business days)", Units.percentPerYear, "1986-08-01", MONTH_RATE),
    SgsEntry(
        226, indicator("reference-rate-tr", "Taxa referencial (TR)", "Reference rate (TR): the rate of the month of accrual that starts on each day"),
        "Reference rate (TR), by the first day of accrual", Units.percentPerMonth, LocalDate.parse("1991-02-01"), Frequency.DAILY, 0, 2,
        RevisionPolicy(RevisionScope.Latest(20), Duration.ofDays(7)),
    ),
    of(256, TJLP, "Long-term interest rate (TJLP)", Units.percentPerYear, "1994-12-01", MONTH_RATE),
    of(27572, TLP_JM, "Jm, the monthly rate for the calculation of the TLP", Units.percentPerYear, "2018-01-01", MONTH_RATE),
    of(7836, SAVINGS_BALANCE, "Savings deposits (SBPE and rural), balance at the end of the month", Units.brlMillion, "1994-08-01", SAVINGS),
    SgsEntry(
        24, indicator("savings-deposits-net-inflow", "Captação líquida diária de poupança - SBPE e rural", "Net inflow into savings deposits (SBPE and rural) on the day: deposits and credited earnings less withdrawals"),
        "Savings deposits (SBPE and rural), daily net inflow", Units.brlThousand, LocalDate.parse("1994-07-04"), Frequency.BUSINESS_DAILY, 20, 60,
        RevisionPolicy(RevisionScope.Latest(20), Duration.ofDays(7)),
    ),
)

private val SERVICES_BALANCE = indicator("services-balance", "Balanço de Pagamentos - Serviços - líquido", "Services, net, monthly")
private val PRIMARY_INCOME_BALANCE = indicator("primary-income-balance", "Balanço de Pagamentos - Renda primária - líquido", "Primary income, net, monthly")
private val PORTFOLIO_NET = indicator("portfolio-investment-net", "Balanço de Pagamentos - Investimentos em carteira - líquido", "Portfolio investment, net, monthly (assets less liabilities: positive is a net outflow)")
private val DIRECT_ABROAD = indicator("direct-investment-abroad", "Investimentos diretos no exterior - IDE - líquido", "Direct investment abroad, net, monthly")
private val DIRECT_IN_BRAZIL = indicator("direct-investment-in-brazil", "Investimentos diretos no país - IDP - líquido", "Direct investment in Brazil, net, monthly")

private val BALANCE_OF_PAYMENTS: List<SgsEntry> = listOf(
    of(
        22708, indicator("goods-exports-bop", "Exportação de bens - Balanço de Pagamentos", "Goods exports, balance of payments basis, monthly"),
        "Goods exports, balance of payments basis, monthly", Units.usdMillion, "1995-01-01", EXTERNAL,
    ),
    of(
        22709, indicator("goods-imports-bop", "Importação de bens - Balanço de Pagamentos", "Goods imports, balance of payments basis, monthly"),
        "Goods imports, balance of payments basis, monthly", Units.usdMillion, "1995-01-01", EXTERNAL,
    ),
    of(
        22719, SERVICES_BALANCE,
        "Services, net, monthly", Units.usdMillion, "1995-01-01", EXTERNAL,
    ),
    of(
        22800, PRIMARY_INCOME_BALANCE,
        "Primary income, net, monthly", Units.usdMillion, "1995-01-01", EXTERNAL,
    ),
    of(
        22838, indicator("secondary-income-balance", "Balanço de Pagamentos - Renda secundária - líquido", "Secondary income, net, monthly"),
        "Secondary income, net, monthly", Units.usdMillion, "1995-01-01", EXTERNAL,
    ),
    of(
        22863, indicator("financial-account-balance", "Balanço de Pagamentos - Conta financeira - líquido", "Financial account, net, monthly (assets less liabilities: positive is a net outflow)"),
        "Financial account, net, monthly", Units.usdMillion, "1995-01-01", EXTERNAL,
    ),
    of(
        22905, PORTFOLIO_NET,
        "Portfolio investment, net, monthly", Units.usdMillion, "1995-01-01", EXTERNAL,
    ),
    of(
        22865, DIRECT_ABROAD,
        "Direct investment abroad, net, monthly", Units.usdMillion, "1995-01-01", EXTERNAL,
    ),
)

// Net debt by level of government. In reais, from the real onwards.
private val DEBT_BY_LEVEL: List<SgsEntry> = listOf(
    of(4471, NET_DEBT, "Net debt of state and municipal governments, balance in reais", Units.brlMillion, "1994-07-01", FISCAL, STATES_AND_MUNICIPALITIES),
    of(4472, NET_DEBT, "Net debt of state governments, balance in reais", Units.brlMillion, "1998-02-01", FISCAL, STATE_GOVERNMENTS),
    of(4473, NET_DEBT, "Net debt of municipal governments, balance in reais", Units.brlMillion, "1998-02-01", FISCAL, MUNICIPAL_GOVERNMENTS),
    of(4474, NET_DEBT, "Net debt of state-owned companies (without Petrobras and Eletrobras), balance in reais", Units.brlMillion, "2001-12-01", FISCAL, STATE_OWNED_COMPANIES),
    of(4506, NET_DEBT_TO_GDP, "Net debt of state and municipal governments to GDP", Units.percent, "2001-12-01", FISCAL, STATES_AND_MUNICIPALITIES),
    of(4507, NET_DEBT_TO_GDP, "Net debt of state governments to GDP", Units.percent, "2002-01-01", FISCAL, STATE_GOVERNMENTS),
    of(4508, NET_DEBT_TO_GDP, "Net debt of municipal governments to GDP", Units.percent, "2001-12-01", FISCAL, MUNICIPAL_GOVERNMENTS),
    of(4509, NET_DEBT_TO_GDP, "Net debt of state-owned companies (without Petrobras and Eletrobras) to GDP", Units.percent, "2001-12-01", FISCAL, STATE_OWNED_COMPANIES),
)

private val FORMAL_JOBS_SERIES: List<SgsEntry> = listOf(
    formalJobs(28763, "all", "Total", "all activities, not seasonally adjusted", "1992-01-01", FORMAL_JOBS, UNADJUSTED),
    formalJobs(28764, "agriculture", "Agropecuária", "agriculture and livestock, not seasonally adjusted", "1992-01-01", FORMAL_JOBS, UNADJUSTED),
    formalJobs(28765, "mining", "Indústrias extrativas", "mining and quarrying, not seasonally adjusted", "1992-01-01", FORMAL_JOBS, UNADJUSTED),
    formalJobs(28766, "manufacturing", "Indústrias de transformação", "manufacturing, not seasonally adjusted", "1992-01-01", FORMAL_JOBS, UNADJUSTED),
    formalJobs(28767, "utilities", "Serviços industriais de utilidade pública", "industrial utilities (SIUP), not seasonally adjusted", "1992-01-01", FORMAL_JOBS, UNADJUSTED),
    formalJobs(28770, "construction", "Construção", "construction, not seasonally adjusted", "1992-01-01", FORMAL_JOBS, UNADJUSTED),
    formalJobs(28771, "trade", "Comércio", "trade, not seasonally adjusted", "1992-01-01", FORMAL_JOBS, UNADJUSTED),
    formalJobs(28772, "services", "Serviços", "services, not seasonally adjusted", "1992-01-01", FORMAL_JOBS, UNADJUSTED),
    formalJobs(28784, "all", "Total", "all activities, seasonally adjusted", "1992-01-01", FORMAL_JOBS_ADJUSTED, ADJUSTED),
)

private fun formalJobsOfSection(code: Int, activity: String, label: String, words: String) =
    formalJobs(code, activity, label, "$words, not seasonally adjusted", "2007-01-01", FORMAL_JOBS, UNADJUSTED)

/**
 * The stock by section of the CNAE 2.0, which the source starts in 2007. Sections D and E make up the industrial
 * utilities (28767). The services total (28772) takes in sections H to U, but 28773 to 28783 add to about 1.15 million
 * jobs less (October and November 2026), so 28783 is not all of the sections after Q. Which it holds is not established.
 */
private val FORMAL_JOBS_BY_SECTION: List<SgsEntry> = listOf(
    formalJobsOfSection(28768, "electricity-gas", "Eletricidade e gás", "electricity and gas"),
    formalJobsOfSection(28769, "water-waste", "Água, esgoto, gestão de resíduos e descontaminação", "water, sewerage, waste management and remediation"),
    formalJobsOfSection(28773, "transport-storage", "Transporte, armazenagem e correio", "transport, storage and mail"),
    formalJobsOfSection(28774, "accommodation-food", "Alojamento e alimentação", "accommodation and food service"),
    formalJobsOfSection(28775, "information-communication", "Informação e comunicação", "information and communication"),
    formalJobsOfSection(28776, "finance-insurance", "Atividades financeiras e seguros", "financial and insurance activities"),
    formalJobsOfSection(28777, "real-estate", "Atividades imobiliárias", "real estate activities"),
    formalJobsOfSection(28778, "professional-technical", "Atividades profissionais, científicas e técnicas", "professional, scientific and technical activities"),
    formalJobsOfSection(28779, "administrative-support", "Atividades administrativas e serviços complementares", "administrative and support services"),
    formalJobsOfSection(28780, "public-administration", "Administração pública, defesa e seguridade social", "public administration, defence and social security"),
    formalJobsOfSection(28781, "education", "Educação", "education"),
    formalJobsOfSection(28782, "health-social", "Saúde e serviços sociais", "health and social work"),
    formalJobsOfSection(28783, "other-services", "Outras atividades de serviços", "other service activities"),
)

private val HOUSEHOLD_INCOME = indicator(
    "household-gross-disposable-income", "Renda Nacional Disponível Bruta das Famílias (RNDBF)",
    "Gross national disposable income of households: labour income, rents, property income and social benefits, less " +
        "taxes on income and wealth, social contributions and other current transfers. The Banco Central's monthly estimate, " +
        "made to agree with IBGE's annual national accounts, which it does not replace and which it revises heavily",
)
private val BRL_MILLION_OF_LATEST_MONTH = MeasurementUnit(
    "brl-million-latest-month-prices", "Millions of reais at prices of the latest month, restated by the source", "R$ mi",
)

/** The Banco Central restates the whole estimate, and the constant prices move to each new month. */
private fun householdIncome(code: Int, words: String, unit: MeasurementUnit, adjustment: Dimension) = SgsEntry(
    code, HOUSEHOLD_INCOME, "Household gross disposable income (RNDBF), Banco Central estimate, $words, three-month moving average",
    unit, LocalDate.parse("2003-03-01"), earliest = HOUSEHOLDS.first, latest = HOUSEHOLDS.second,
    revisions = RevisionPolicy(RevisionScope.Everything, Duration.ofDays(30)),
    dimensions = listOf(
        if (unit == Units.brlMillion) Dimension("prices", "observatorio-prices", "current", "Preços correntes")
        else Dimension("prices", "observatorio-prices", "constant-ipca", "Preços constantes (IPCA)"),
        adjustment,
    ),
)

private val HOUSEHOLD_INCOME_SERIES: List<SgsEntry> = listOf(
    householdIncome(29023, "current prices, not seasonally adjusted", Units.brlMillion, UNADJUSTED),
    householdIncome(29025, "deflated by the IPCA, not seasonally adjusted", BRL_MILLION_OF_LATEST_MONTH, UNADJUSTED),
    householdIncome(29027, "deflated by the IPCA, seasonally adjusted", BRL_MILLION_OF_LATEST_MONTH, ADJUSTED),
)

// Credit by the sector of the borrower's activity and by company size, by who controls the lender, its cost and term,
// payroll-deducted credit by kind of borrower, broad credit, foreign exchange, external debt and the banks' capital.

private fun activitySector(code: String, label: String) = Dimension("economic-activity", "observatorio-credit-activity", code, label)

private val SECTOR_CREDIT: List<SgsEntry> = listOf(
    of(22027, CREDIT_BALANCE, "Credit outstanding by the borrower's activity: agriculture and livestock", Units.brlMillion, "2012-01-01", MONEY_AND_CREDIT, activitySector("agriculture", "Agropecuária")),
    of(22043, CREDIT_BALANCE, "Credit outstanding by the borrower's activity: industry, total", Units.brlMillion, "2012-01-01", MONEY_AND_CREDIT, activitySector("industry", "Indústria total")),
    of(22030, CREDIT_BALANCE, "Credit outstanding by the borrower's activity: construction", Units.brlMillion, "2012-01-01", MONEY_AND_CREDIT, activitySector("construction", "Indústria de construção")),
    of(22034, CREDIT_BALANCE, "Credit outstanding by the borrower's activity: industrial utilities (SIUP)", Units.brlMillion, "2012-01-01", MONEY_AND_CREDIT, activitySector("utilities", "Serviços industriais de utilidade pública")),
    of(27743, CREDIT_BALANCE, "Credit outstanding by the borrower's activity: food industry", Units.brlMillion, "2012-01-01", MONEY_AND_CREDIT, activitySector("food-industry", "Indústria de alimentos")),
    of(27744, CREDIT_BALANCE, "Credit outstanding by the borrower's activity: sugar industry", Units.brlMillion, "2012-01-01", MONEY_AND_CREDIT, activitySector("sugar-industry", "Indústria de açúcar")),
    of(27745, CREDIT_BALANCE, "Credit outstanding by the borrower's activity: textile, apparel, leather and footwear industry", Units.brlMillion, "2012-01-01", MONEY_AND_CREDIT, activitySector("textile-apparel-leather-footwear-industry", "Indústria de têxtil, vestuário, couro e calçados")),
    of(27746, CREDIT_BALANCE, "Credit outstanding by the borrower's activity: paper and pulp industry", Units.brlMillion, "2012-01-01", MONEY_AND_CREDIT, activitySector("paper-pulp-industry", "Indústria de papel e celulose")),
    of(27747, CREDIT_BALANCE, "Credit outstanding by the borrower's activity: oil, gas and ethanol industry", Units.brlMillion, "2012-01-01", MONEY_AND_CREDIT, activitySector("oil-gas-ethanol-industry", "Indústria de petróleo, gás e álcool")),
    of(27748, CREDIT_BALANCE, "Credit outstanding by the borrower's activity: metallurgy and steel industry", Units.brlMillion, "2012-01-01", MONEY_AND_CREDIT, activitySector("metallurgy-steel-industry", "Indústria de metalurgia e siderurgia")),
    of(27749, CREDIT_BALANCE, "Credit outstanding by the borrower's activity: mining industry", Units.brlMillion, "2012-02-01", MONEY_AND_CREDIT, activitySector("mining", "Indústria de mineração")),
    of(27722, CREDIT_BALANCE, "Credit outstanding by the borrower's activity: chemical and pharmaceutical industry", Units.brlMillion, "2012-01-01", MONEY_AND_CREDIT, activitySector("chemical-pharmaceutical-industry", "Indústria de química e farmacêutica")),
    of(27723, CREDIT_BALANCE, "Credit outstanding by the borrower's activity: capital goods industry", Units.brlMillion, "2012-01-01", MONEY_AND_CREDIT, activitySector("capital-goods-industry", "Indústria de bens de capital")),
    of(27724, CREDIT_BALANCE, "Credit outstanding by the borrower's activity: automobile industry", Units.brlMillion, "2012-02-01", MONEY_AND_CREDIT, activitySector("automobile-industry", "Indústria de automobilística")),
    of(27725, CREDIT_BALANCE, "Credit outstanding by the borrower's activity: infrastructure works", Units.brlMillion, "2012-01-01", MONEY_AND_CREDIT, activitySector("infrastructure-works", "Indústria de obras de infraestrutura")),
    of(27726, CREDIT_BALANCE, "Credit outstanding by the borrower's activity: other durable consumer goods industry", Units.brlMillion, "2012-01-01", MONEY_AND_CREDIT, activitySector("other-durable-consumer-goods-industry", "Indústria de outros bens de consumo duráveis")),
    of(27727, CREDIT_BALANCE, "Credit outstanding by the borrower's activity: packaging industry", Units.brlMillion, "2012-01-01", MONEY_AND_CREDIT, activitySector("packaging-industry", "Indústria de embalagens")),
    of(27728, CREDIT_BALANCE, "Credit outstanding by the borrower's activity: non-durable consumer goods industry", Units.brlMillion, "2012-01-01", MONEY_AND_CREDIT, activitySector("non-durable-consumer-goods-industry", "Indústria de bens de consumo não duráveis")),
    of(22036, CREDIT_BALANCE, "Credit outstanding by the borrower's activity: trade", Units.brlMillion, "2012-01-01", MONEY_AND_CREDIT, activitySector("trade", "Comércio")),
    of(27732, CREDIT_BALANCE, "Credit outstanding by the borrower's activity: retail of non-durable goods", Units.brlMillion, "2012-01-01", MONEY_AND_CREDIT, activitySector("retail-non-durable-goods", "Varejo - bens não duráveis")),
    of(27733, CREDIT_BALANCE, "Credit outstanding by the borrower's activity: retail of durable goods", Units.brlMillion, "2012-01-01", MONEY_AND_CREDIT, activitySector("retail-durable-goods", "Varejo - bens duráveis")),
    of(27734, CREDIT_BALANCE, "Credit outstanding by the borrower's activity: wholesale of durable and non-durable goods", Units.brlMillion, "2012-01-01", MONEY_AND_CREDIT, activitySector("wholesale", "Atacado - bens duráveis e não-duráveis")),
    of(27735, CREDIT_BALANCE, "Credit outstanding by the borrower's activity: motor vehicle trade, wholesale and retail", Units.brlMillion, "2012-01-01", MONEY_AND_CREDIT, activitySector("trade-motor-vehicles", "Geral - veículos automotores")),
    of(27736, CREDIT_BALANCE, "Credit outstanding by the borrower's activity: trade in intermediate goods", Units.brlMillion, "2012-01-01", MONEY_AND_CREDIT, activitySector("trade-intermediate-goods", "Geral - bens intermediários")),
    of(27737, CREDIT_BALANCE, "Credit outstanding by the borrower's activity: trade in capital goods", Units.brlMillion, "2012-01-01", MONEY_AND_CREDIT, activitySector("trade-capital-goods", "Geral - bens de capital")),
    of(22044, CREDIT_BALANCE, "Credit outstanding by the borrower's activity: services, total", Units.brlMillion, "2012-01-01", MONEY_AND_CREDIT, activitySector("services", "Serviços total")),
    of(22037, CREDIT_BALANCE, "Credit outstanding by the borrower's activity: transport", Units.brlMillion, "2012-01-01", MONEY_AND_CREDIT, activitySector("transport", "Transportes")),
    of(27729, CREDIT_BALANCE, "Credit outstanding by the borrower's activity: land transport of cargo and passengers", Units.brlMillion, "2012-01-01", MONEY_AND_CREDIT, activitySector("land-transport", "Via terrestre (carga e passageiro)")),
    of(27730, CREDIT_BALANCE, "Credit outstanding by the borrower's activity: water and air transport", Units.brlMillion, "2012-01-01", MONEY_AND_CREDIT, activitySector("water-air-transport", "Meios aquaviário e aéreo")),
    of(27731, CREDIT_BALANCE, "Credit outstanding by the borrower's activity: pipeline transport", Units.brlMillion, "2012-01-01", MONEY_AND_CREDIT, activitySector("pipeline-transport", "Dutoviário")),
    of(22039, CREDIT_BALANCE, "Credit outstanding by the borrower's activity: public administration", Units.brlMillion, "2012-01-01", MONEY_AND_CREDIT, activitySector("public-administration", "Administração pública")),
    of(27738, CREDIT_BALANCE, "Credit outstanding by the borrower's activity: real estate services", Units.brlMillion, "2012-01-01", MONEY_AND_CREDIT, activitySector("real-estate-services", "Serviços imobiliários")),
    of(27739, CREDIT_BALANCE, "Credit outstanding by the borrower's activity: information and communication services", Units.brlMillion, "2012-01-01", MONEY_AND_CREDIT, activitySector("information-communication", "Serviços de informação e comunicação")),
    of(27740, CREDIT_BALANCE, "Credit outstanding by the borrower's activity: other services to households", Units.brlMillion, "2012-01-01", MONEY_AND_CREDIT, activitySector("other-services-to-households", "Demais serviços prestados às famílias")),
    of(27741, CREDIT_BALANCE, "Credit outstanding by the borrower's activity: other services to companies", Units.brlMillion, "2012-01-01", MONEY_AND_CREDIT, activitySector("other-services-to-companies", "Demais serviços prestados às empresas")),
    of(27742, CREDIT_BALANCE, "Credit outstanding by the borrower's activity: financial services", Units.brlMillion, "2012-01-01", MONEY_AND_CREDIT, activitySector("financial-services", "Serviços financeiros")),
    of(22041, CREDIT_BALANCE, "Credit outstanding by the borrower's activity: other services", Units.brlMillion, "2012-01-01", MONEY_AND_CREDIT, activitySector("other-services", "Outros serviços")),
    of(22042, CREDIT_BALANCE, "Credit outstanding by the borrower's activity: other sectors", Units.brlMillion, "2012-01-01", MONEY_AND_CREDIT, activitySector("other", "Outros")),
)

private fun companySize(code: String, label: String) = Dimension("company-size", "observatorio-company-size", code, label)

/** As the source classifies them: small up to a yearly gross revenue of R$300 million or assets of R$240 million. */
private val SMALLER_COMPANIES = companySize("micro-small-medium", "Micro, pequenas e médias empresas")
private val LARGE_COMPANIES = companySize("large", "Grandes empresas")

private fun control(code: String, label: String) = Dimension("lender-control", "observatorio-lender-control", code, label)

private val PUBLIC_LENDERS = control("public", "Instituições sob controle público")
private val PRIVATE_LENDERS = control("private", "Instituições sob controle privado")
private val PRIVATE_NATIONAL_LENDERS = control("private-national", "Instituições sob controle privado nacional")
private val FOREIGN_LENDERS = control("foreign", "Instituições sob controle estrangeiro")

private val SIZE_AND_CONTROL_CREDIT: List<SgsEntry> = listOf(
    of(27701, CREDIT_BALANCE, "Credit outstanding to micro, small and medium companies", Units.brlMillion, "2012-01-01", MONEY_AND_CREDIT, CORPORATIONS, SMALLER_COMPANIES),
    of(27702, CREDIT_BALANCE, "Credit outstanding to large companies", Units.brlMillion, "2012-01-01", MONEY_AND_CREDIT, CORPORATIONS, LARGE_COMPANIES),
    of(27703, DELINQUENCY, "Delinquency rate (over 90 days), micro, small and medium companies", Units.percent, "2012-01-01", MONEY_AND_CREDIT, CORPORATIONS, SMALLER_COMPANIES),
    of(27704, DELINQUENCY, "Delinquency rate (over 90 days), large companies", Units.percent, "2012-01-01", MONEY_AND_CREDIT, CORPORATIONS, LARGE_COMPANIES),
    // The balances start in 1988, in the currencies of the time. We start with the real.
    of(2007, CREDIT_BALANCE, "Credit outstanding of publicly controlled financial institutions", Units.brlMillion, "1994-07-01", MONEY_AND_CREDIT, PUBLIC_LENDERS),
    of(2043, CREDIT_BALANCE, "Credit outstanding of privately controlled financial institutions", Units.brlMillion, "1994-07-01", MONEY_AND_CREDIT, PRIVATE_LENDERS),
    of(12106, CREDIT_BALANCE, "Credit outstanding of private domestic financial institutions", Units.brlMillion, "1994-07-01", MONEY_AND_CREDIT, PRIVATE_NATIONAL_LENDERS),
    of(12150, CREDIT_BALANCE, "Credit outstanding of foreign controlled financial institutions", Units.brlMillion, "1994-07-01", MONEY_AND_CREDIT, FOREIGN_LENDERS),
    of(13667, DELINQUENCY, "Credit delinquency rate of publicly controlled financial institutions", Units.percent, "2000-03-01", MONEY_AND_CREDIT, PUBLIC_LENDERS),
    of(13685, DELINQUENCY, "Credit delinquency rate of privately controlled financial institutions", Units.percent, "2000-03-01", MONEY_AND_CREDIT, PRIVATE_LENDERS),
    of(13673, DELINQUENCY, "Credit delinquency rate of private domestic financial institutions", Units.percent, "2000-03-01", MONEY_AND_CREDIT, PRIVATE_NATIONAL_LENDERS),
    of(13679, DELINQUENCY, "Credit delinquency rate of foreign controlled financial institutions", Units.percent, "2000-03-01", MONEY_AND_CREDIT, FOREIGN_LENDERS),
)

private val CREDIT_COST = indicator(
    "credit-cost-icc", "Indicador de Custo do Crédito (ICC)", "Average cost of the whole outstanding credit portfolio, whenever the credit was contracted (ICC)",
)
private val CREDIT_COST_SPREAD = indicator(
    "credit-cost-icc-spread", "Spread do ICC", "Cost of the outstanding credit portfolio (ICC) less the weighted average funding cost",
)
private val PORTFOLIO_TERM = indicator("credit-portfolio-term", "Prazo médio da carteira de crédito", "Average term to maturity of the outstanding credit, in months")
private val NEW_LENDING_TERM = indicator("credit-new-lending-term", "Prazo médio das concessões de crédito", "Average term of the credit granted in the month, in months")

private val CREDIT_COST_AND_TERM: List<SgsEntry> = listOf(
    of(25351, CREDIT_COST, "Cost of outstanding credit (ICC), total", Units.percentPerYear, "2013-01-01", MONEY_AND_CREDIT),
    of(25352, CREDIT_COST, "Cost of outstanding credit (ICC), companies", Units.percentPerYear, "2013-01-01", MONEY_AND_CREDIT, CORPORATIONS),
    of(25353, CREDIT_COST, "Cost of outstanding credit (ICC), individuals", Units.percentPerYear, "2013-01-01", MONEY_AND_CREDIT, INDIVIDUALS),
    of(25354, CREDIT_COST, "Cost of outstanding credit (ICC), non-earmarked", Units.percentPerYear, "2013-01-01", MONEY_AND_CREDIT, FREE),
    of(25355, CREDIT_COST, "Cost of outstanding credit (ICC), non-earmarked, companies", Units.percentPerYear, "2013-01-01", MONEY_AND_CREDIT, CORPORATIONS, FREE),
    of(25356, CREDIT_COST, "Cost of outstanding credit (ICC), non-earmarked, individuals", Units.percentPerYear, "2013-01-01", MONEY_AND_CREDIT, INDIVIDUALS, FREE),
    of(25357, CREDIT_COST, "Cost of outstanding credit (ICC), earmarked", Units.percentPerYear, "2013-01-01", MONEY_AND_CREDIT, EARMARKED),
    of(25358, CREDIT_COST, "Cost of outstanding credit (ICC), earmarked, companies", Units.percentPerYear, "2013-01-01", MONEY_AND_CREDIT, CORPORATIONS, EARMARKED),
    of(25359, CREDIT_COST, "Cost of outstanding credit (ICC), earmarked, individuals", Units.percentPerYear, "2013-01-01", MONEY_AND_CREDIT, INDIVIDUALS, EARMARKED),
    of(27443, CREDIT_COST_SPREAD, "ICC spread, total", Units.percentagePoints, "2013-01-01", MONEY_AND_CREDIT),
    of(27444, CREDIT_COST_SPREAD, "ICC spread, companies", Units.percentagePoints, "2013-01-01", MONEY_AND_CREDIT, CORPORATIONS),
    of(27445, CREDIT_COST_SPREAD, "ICC spread, individuals", Units.percentagePoints, "2013-01-01", MONEY_AND_CREDIT, INDIVIDUALS),
    of(27446, CREDIT_COST_SPREAD, "ICC spread, non-earmarked", Units.percentagePoints, "2013-01-01", MONEY_AND_CREDIT, FREE),
    of(27447, CREDIT_COST_SPREAD, "ICC spread, non-earmarked, companies", Units.percentagePoints, "2013-01-01", MONEY_AND_CREDIT, CORPORATIONS, FREE),
    of(27448, CREDIT_COST_SPREAD, "ICC spread, non-earmarked, individuals", Units.percentagePoints, "2013-01-01", MONEY_AND_CREDIT, INDIVIDUALS, FREE),
    of(27449, CREDIT_COST_SPREAD, "ICC spread, earmarked", Units.percentagePoints, "2013-01-01", MONEY_AND_CREDIT, EARMARKED),
    of(27450, CREDIT_COST_SPREAD, "ICC spread, earmarked, companies", Units.percentagePoints, "2013-01-01", MONEY_AND_CREDIT, CORPORATIONS, EARMARKED),
    of(27451, CREDIT_COST_SPREAD, "ICC spread, earmarked, individuals", Units.percentagePoints, "2013-01-01", MONEY_AND_CREDIT, INDIVIDUALS, EARMARKED),
    of(20924, PORTFOLIO_TERM, "Average term of outstanding credit, total", Units.months, "2011-03-01", MONEY_AND_CREDIT),
    of(20925, PORTFOLIO_TERM, "Average term of outstanding credit, companies", Units.months, "2011-03-01", MONEY_AND_CREDIT, CORPORATIONS),
    of(20926, PORTFOLIO_TERM, "Average term of outstanding credit, individuals", Units.months, "2011-03-01", MONEY_AND_CREDIT, INDIVIDUALS),
    of(20927, PORTFOLIO_TERM, "Average term of outstanding credit, non-earmarked", Units.months, "2011-03-01", MONEY_AND_CREDIT, FREE),
    of(20928, PORTFOLIO_TERM, "Average term of outstanding credit, non-earmarked, companies", Units.months, "2011-03-01", MONEY_AND_CREDIT, CORPORATIONS, FREE),
    of(20954, PORTFOLIO_TERM, "Average term of outstanding credit, non-earmarked, individuals", Units.months, "2011-03-01", MONEY_AND_CREDIT, INDIVIDUALS, FREE),
    of(20974, PORTFOLIO_TERM, "Average term of outstanding credit, earmarked", Units.months, "2011-03-01", MONEY_AND_CREDIT, EARMARKED),
    of(20975, PORTFOLIO_TERM, "Average term of outstanding credit, earmarked, companies", Units.months, "2011-03-01", MONEY_AND_CREDIT, CORPORATIONS, EARMARKED),
    of(20987, PORTFOLIO_TERM, "Average term of outstanding credit, earmarked, individuals", Units.months, "2011-03-01", MONEY_AND_CREDIT, INDIVIDUALS, EARMARKED),
    of(20852, NEW_LENDING_TERM, "Average term of new credit, total", Units.months, "2011-03-01", MONEY_AND_CREDIT),
    of(20853, NEW_LENDING_TERM, "Average term of new credit, companies", Units.months, "2011-03-01", MONEY_AND_CREDIT, CORPORATIONS),
    of(20854, NEW_LENDING_TERM, "Average term of new credit, individuals", Units.months, "2011-03-01", MONEY_AND_CREDIT, INDIVIDUALS),
)

private val PAYROLL_PRIVATE_SECTOR = modality("payroll-deducted-personal-private-sector", "Crédito pessoal consignado para trabalhadores do setor privado")
private val PAYROLL_PUBLIC_SECTOR = modality("payroll-deducted-personal-public-sector", "Crédito pessoal consignado para trabalhadores do setor público")
private val PAYROLL_INSS = modality("payroll-deducted-personal-inss", "Crédito pessoal consignado para aposentados e pensionistas do INSS")

/** Payroll-deducted personal credit by who borrows. The totals are among [CREDIT_MODALITIES]. */
private val PAYROLL_CREDIT: List<SgsEntry> = listOf(
    of(20576, CREDIT_BALANCE, "Credit outstanding, payroll-deducted personal credit, private sector workers (non-earmarked)", Units.brlMillion, "2007-03-01", MONEY_AND_CREDIT, INDIVIDUALS, FREE, PAYROLL_PRIVATE_SECTOR),
    of(20668, NEW_LENDING, "New lending, payroll-deducted personal credit, private sector workers (non-earmarked)", Units.brlMillion, "2011-03-01", MONEY_AND_CREDIT, INDIVIDUALS, FREE, PAYROLL_PRIVATE_SECTOR),
    of(20744, CREDIT_RATE, "Average interest rate, payroll-deducted personal credit, private sector workers (non-earmarked)", Units.percentPerYear, "2011-03-01", MONEY_AND_CREDIT, INDIVIDUALS, FREE, PAYROLL_PRIVATE_SECTOR),
    of(21116, DELINQUENCY, "Delinquency rate, payroll-deducted personal credit, private sector workers (non-earmarked)", Units.percent, "2011-03-01", MONEY_AND_CREDIT, INDIVIDUALS, FREE, PAYROLL_PRIVATE_SECTOR),
    of(20958, PORTFOLIO_TERM, "Average term of outstanding credit, payroll-deducted personal credit, private sector workers (non-earmarked)", Units.months, "2011-03-01", MONEY_AND_CREDIT, INDIVIDUALS, FREE, PAYROLL_PRIVATE_SECTOR),
    of(20577, CREDIT_BALANCE, "Credit outstanding, payroll-deducted personal credit, public sector workers (non-earmarked)", Units.brlMillion, "2007-03-01", MONEY_AND_CREDIT, INDIVIDUALS, FREE, PAYROLL_PUBLIC_SECTOR),
    of(20669, NEW_LENDING, "New lending, payroll-deducted personal credit, public sector workers (non-earmarked)", Units.brlMillion, "2011-03-01", MONEY_AND_CREDIT, INDIVIDUALS, FREE, PAYROLL_PUBLIC_SECTOR),
    of(20745, CREDIT_RATE, "Average interest rate, payroll-deducted personal credit, public sector workers (non-earmarked)", Units.percentPerYear, "2011-03-01", MONEY_AND_CREDIT, INDIVIDUALS, FREE, PAYROLL_PUBLIC_SECTOR),
    of(21117, DELINQUENCY, "Delinquency rate, payroll-deducted personal credit, public sector workers (non-earmarked)", Units.percent, "2011-03-01", MONEY_AND_CREDIT, INDIVIDUALS, FREE, PAYROLL_PUBLIC_SECTOR),
    of(20959, PORTFOLIO_TERM, "Average term of outstanding credit, payroll-deducted personal credit, public sector workers (non-earmarked)", Units.months, "2011-03-01", MONEY_AND_CREDIT, INDIVIDUALS, FREE, PAYROLL_PUBLIC_SECTOR),
    of(20578, CREDIT_BALANCE, "Credit outstanding, payroll-deducted personal credit, INSS retirees and pensioners (non-earmarked)", Units.brlMillion, "2007-03-01", MONEY_AND_CREDIT, INDIVIDUALS, FREE, PAYROLL_INSS),
    of(20670, NEW_LENDING, "New lending, payroll-deducted personal credit, INSS retirees and pensioners (non-earmarked)", Units.brlMillion, "2011-03-01", MONEY_AND_CREDIT, INDIVIDUALS, FREE, PAYROLL_INSS),
    of(20746, CREDIT_RATE, "Average interest rate, payroll-deducted personal credit, INSS retirees and pensioners (non-earmarked)", Units.percentPerYear, "2011-03-01", MONEY_AND_CREDIT, INDIVIDUALS, FREE, PAYROLL_INSS),
    of(21118, DELINQUENCY, "Delinquency rate, payroll-deducted personal credit, INSS retirees and pensioners (non-earmarked)", Units.percent, "2011-03-01", MONEY_AND_CREDIT, INDIVIDUALS, FREE, PAYROLL_INSS),
    of(20960, PORTFOLIO_TERM, "Average term of outstanding credit, payroll-deducted personal credit, INSS retirees and pensioners (non-earmarked)", Units.months, "2011-03-01", MONEY_AND_CREDIT, INDIVIDUALS, FREE, PAYROLL_INSS),
)

private fun broadCreditBorrower(code: String, label: String) = Dimension("broad-credit-borrower", "observatorio-broad-credit-borrower", code, label)

private val BROAD_CREDIT = indicator(
    "broad-credit-balance", "Saldo de crédito ampliado ao setor não financeiro",
    "Broad credit to the non-financial sector: loans and debt securities, outstanding at the end of the month",
)

private val BROAD_CREDIT_SERIES: List<SgsEntry> = listOf(
    of(28183, BROAD_CREDIT, "Broad credit to the whole non-financial sector", Units.brlMillion, "2013-01-01", MONEY_AND_CREDIT, broadCreditBorrower("non-financial-sector", "Setor não financeiro")),
    of(28196, BROAD_CREDIT, "Broad credit to the general government", Units.brlMillion, "2013-01-01", MONEY_AND_CREDIT, broadCreditBorrower("general-government", "Governo geral")),
    of(28203, BROAD_CREDIT, "Broad credit to companies and households", Units.brlMillion, "2013-01-01", MONEY_AND_CREDIT, broadCreditBorrower("companies-and-households", "Empresas e famílias")),
    of(28846, BROAD_CREDIT, "Broad credit to companies", Units.brlMillion, "2013-01-01", MONEY_AND_CREDIT, broadCreditBorrower("companies", "Empresas")),
    of(28858, BROAD_CREDIT, "Broad credit to households", Units.brlMillion, "2013-01-01", MONEY_AND_CREDIT, broadCreditBorrower("households", "Famílias")),
)

/** A daily PTAX selling rate, which like the dollar's is not revised. */
private fun exchangeRate(code: Int, currency: String, english: String, symbol: String, unit: MeasurementUnit, from: String) = daily(
    code, indicator("exchange-rate-brl-$currency", "Taxa de câmbio R\$/$symbol (venda)", "Exchange rate, reais per $english (PTAX selling)"),
    "BRL/${currency.uppercase()} exchange rate (selling)", unit, from, RevisionPolicy(RevisionScope.None, Duration.ofDays(7)),
)

private val EXCHANGE_RATES: List<SgsEntry> = listOf(
    exchangeRate(21619, "eur", "euro", "€", Units.brlPerEur, "1998-12-31"),
    exchangeRate(21621, "jpy", "yen", "¥", Units.brlPerJpy, "1994-07-01"),
    exchangeRate(21623, "gbp", "pound sterling", "£", Units.brlPerGbp, "1994-07-01"),
    exchangeRate(21625, "chf", "Swiss franc", "CHF", Units.brlPerChf, "1994-07-01"),
    exchangeRate(21633, "aud", "Australian dollar", "A\$", Units.brlPerAud, "1994-07-01"),
    exchangeRate(21635, "cad", "Canadian dollar", "C\$", Units.brlPerCad, "1994-07-01"),
)

private val FX_FLOW = indicator(
    "fx-contracted-flow", "Movimento de câmbio contratado",
    "Foreign exchange contracted by banks with non-financial customers, in US dollars in the month, whenever it settles. Interbank contracts and the Banco Central's own are left out",
)
private val FX_POSITION = indicator(
    "banks-fx-position", "Posição de câmbio dos bancos", "Position of banks in foreign exchange contracts: positive is bought, negative is sold",
)

private fun fxSegment(code: String, label: String) = Dimension("fx-segment", "observatorio-fx-segment", code, label)

private fun fxItem(code: String, label: String) = Dimension("fx-item", "observatorio-fx-item", code, label)

private val FX_COMMERCIAL = fxSegment("commercial", "Comercial")
private val FX_FINANCIAL = fxSegment("financial", "Financeiro")
private val FX_BALANCE = fxItem("balance", "Saldo")

private val EXCHANGE_FLOWS: List<SgsEntry> = listOf(
    of(11042, FX_FLOW, "Contracted exchange flow, balance, all segments", Units.usdMillion, "1982-02-01", EXTERNAL, FX_BALANCE),
    of(11045, FX_FLOW, "Contracted exchange flow, commercial segment, exports", Units.usdMillion, "1982-02-01", EXTERNAL, FX_COMMERCIAL, fxItem("exports", "Exportação")),
    of(11046, FX_FLOW, "Contracted exchange flow, commercial segment, imports", Units.usdMillion, "1982-02-01", EXTERNAL, FX_COMMERCIAL, fxItem("imports", "Importação")),
    of(11047, FX_FLOW, "Contracted exchange flow, commercial segment, balance", Units.usdMillion, "1982-02-01", EXTERNAL, FX_COMMERCIAL, FX_BALANCE),
    of(11048, FX_FLOW, "Contracted exchange flow, financial segment, purchases", Units.usdMillion, "1982-02-01", EXTERNAL, FX_FINANCIAL, fxItem("purchases", "Compras")),
    of(11049, FX_FLOW, "Contracted exchange flow, financial segment, sales", Units.usdMillion, "1982-02-01", EXTERNAL, FX_FINANCIAL, fxItem("sales", "Vendas")),
    of(11050, FX_FLOW, "Contracted exchange flow, financial segment, balance", Units.usdMillion, "1982-02-01", EXTERNAL, FX_FINANCIAL, FX_BALANCE),
    of(29561, FX_FLOW, "Contracted exchange flow, financial segment, services, balance", Units.usdMillion, "2011-01-01", EXTERNAL, FX_FINANCIAL, fxItem("services", "Serviços")),
    of(29562, FX_FLOW, "Contracted exchange flow, financial segment, primary and secondary income, balance", Units.usdMillion, "2011-01-01", EXTERNAL, FX_FINANCIAL, fxItem("primary-and-secondary-income", "Rendas primária e secundária")),
    of(29563, FX_FLOW, "Contracted exchange flow, financial segment, Brazilian capital, balance", Units.usdMillion, "2011-01-01", EXTERNAL, FX_FINANCIAL, fxItem("brazilian-capital", "Capitais brasileiros")),
    of(29564, FX_FLOW, "Contracted exchange flow, financial segment, foreign capital, balance", Units.usdMillion, "2011-01-01", EXTERNAL, FX_FINANCIAL, fxItem("foreign-capital", "Capitais estrangeiros")),
    of(21195, FX_POSITION, "Foreign exchange position of banks", Units.usdMillion, "1994-02-01", EXTERNAL),
)

private val GROSS_EXTERNAL_DEBT = indicator(
    "external-debt-gross", "Dívida externa bruta",
    "Gross external debt at the end of the quarter, without intercompany loans unless the series says so. Since December 2011 the Republic's securities abroad are at market value, the rest at nominal value",
)
private val NET_EXTERNAL_DEBT = indicator(
    "external-debt-net", "Dívida externa líquida", "Gross external debt less reserve assets, commercial banks' external assets and Brazilian credits abroad, at the end of the quarter",
)
private val INVESTMENT_POSITION = indicator(
    "international-investment-position-net", "Posição de investimento internacional - Líquida",
    "Net international investment position (BPM6) at the end of the quarter: external assets less external liabilities",
)

private fun debtBy(dimension: String, code: String, label: String) = Dimension(dimension, "observatorio-$dimension", code, label)

/** A value per quarter, dated by the source on the first day of it, and published within three months of its end. */
private fun quarterly(code: Int, indicator: Indicator, title: String, from: String, vararg dimensions: Dimension) = SgsEntry(
    code, indicator, title, Units.usdMillion, LocalDate.parse(from), Frequency.QUARTERLY, 20, 100,
    RevisionPolicy(RevisionScope.Latest(8), Duration.ofDays(30)), dimensions = dimensions.toList(),
)

// Before the last quarter of 1999 the source states gross and net debt for some quarters only; we start where every quarter has a value.
private val EXTERNAL_DEBT: List<SgsEntry> = listOf(
    quarterly(3684, GROSS_EXTERNAL_DEBT, "Gross external debt", "1999-10-01"),
    quarterly(3685, NET_EXTERNAL_DEBT, "Net external debt", "1999-10-01"),
    quarterly(21519, GROSS_EXTERNAL_DEBT, "Gross external debt, short term", "1999-10-01", debtBy("debt-maturity", "short-term", "Curto prazo")),
    quarterly(21520, GROSS_EXTERNAL_DEBT, "Gross external debt, long term", "1999-10-01", debtBy("debt-maturity", "long-term", "Longo prazo")),
    quarterly(21521, GROSS_EXTERNAL_DEBT, "Gross external debt, public sector", "1999-10-01", debtBy("debtor-sector", "public-sector", "Setor público")),
    quarterly(21522, GROSS_EXTERNAL_DEBT, "Gross external debt, private sector", "1999-10-01", debtBy("debtor-sector", "private-sector", "Setor privado")),
    quarterly(21523, GROSS_EXTERNAL_DEBT, "Gross external debt, public: public sector and what it guarantees", "1999-10-01", debtBy("debt-guarantee", "public-and-publicly-guaranteed", "Pública")),
    quarterly(21524, GROSS_EXTERNAL_DEBT, "Gross external debt, private: private sector without a public guarantee", "1999-10-01", debtBy("debt-guarantee", "private-non-guaranteed", "Privada")),
    quarterly(21526, GROSS_EXTERNAL_DEBT, "Gross external debt, owed by the government", "2002-01-01", debtBy("debtor-institution", "government", "Governo")),
    quarterly(21527, GROSS_EXTERNAL_DEBT, "Gross external debt, owed by the central bank", "2002-01-01", debtBy("debtor-institution", "central-bank", "Banco Central")),
    quarterly(21528, GROSS_EXTERNAL_DEBT, "Gross external debt, owed by banks", "2002-01-01", debtBy("debtor-institution", "banks", "Bancos")),
    quarterly(21529, GROSS_EXTERNAL_DEBT, "Gross external debt, owed by other sectors", "2002-01-01", debtBy("debtor-institution", "other-sectors", "Outros setores")),
    quarterly(21535, GROSS_EXTERNAL_DEBT, "Gross external debt, in US dollars", "2005-01-01", debtBy("debt-currency", "usd", "Dólar dos EUA")),
    quarterly(21536, GROSS_EXTERNAL_DEBT, "Gross external debt, in reais", "2005-01-01", debtBy("debt-currency", "brl", "Real")),
    quarterly(21537, GROSS_EXTERNAL_DEBT, "Gross external debt, in euros", "2005-01-01", debtBy("debt-currency", "eur", "Euro")),
    quarterly(21543, GROSS_EXTERNAL_DEBT, "Gross external debt, at floating rates", "1984-01-01", debtBy("debt-interest-rate", "floating", "Taxa flutuante")),
    quarterly(21544, GROSS_EXTERNAL_DEBT, "Gross external debt, at fixed rates", "1984-01-01", debtBy("debt-interest-rate", "fixed", "Taxa fixa")),
    quarterly(25563, GROSS_EXTERNAL_DEBT, "Gross external debt, with intercompany loans and debt securities traded in the domestic market", "2002-01-01", debtBy("debt-coverage", "with-intercompany-and-domestic-securities", "Inclusive intercompanhia e títulos no mercado doméstico")),
    quarterly(24010, INVESTMENT_POSITION, "Net international investment position", "2002-01-01"),
)

private val BASEL_RATIO = indicator("basel-capital-ratio", "Índice de Basileia", "Regulatory capital over risk weighted assets, of the whole financial system")
private val TIER1_RATIO = indicator("tier1-capital-ratio", "Índice de Patrimônio de Referência Nível 1", "Tier 1 capital over risk weighted assets, of the whole financial system")
private val LEVERAGE_RATIO = indicator("leverage-ratio", "Razão de alavancagem", "Tier 1 capital over total exposure, of the whole financial system")
private val CAPITAL_ADEQUACY = indicator(
    "capital-adequacy-index", "Índice de Adequação do Patrimônio de Referência", "Regulatory capital over the capital required, buffers and Pillar 2 included",
)
private val PROVISIONS = indicator("credit-provisions-to-portfolio", "Provisões em relação à carteira de crédito", "Credit loss provisions as a share of the credit portfolio")
private val COMPULSORY_DEPOSITS = indicator(
    "compulsory-deposits-cash", "Depósitos compulsórios em espécie", "Compulsory deposits held in cash, a component of the broad monetary base, at the end of the month",
)
private val BANK_RESERVES = indicator("bank-reserves", "Reservas bancárias", "Bank reserves, a component of the monetary base, at the end of the month")

private val CAPITAL = 60L to 180L

private val BANKING: List<SgsEntry> = listOf(
    of(29661, BASEL_RATIO, "Basel capital ratio of the financial system", Units.percent, "2008-09-01", CAPITAL),
    of(29662, TIER1_RATIO, "Tier 1 capital ratio of the financial system", Units.percent, "2008-09-01", CAPITAL),
    of(29664, LEVERAGE_RATIO, "Leverage ratio of the financial system", Units.percent, "2015-10-01", CAPITAL),
    of(29665, CAPITAL_ADEQUACY, "Capital adequacy index of the financial system", Units.index, "2008-09-01", CAPITAL),
    of(13645, PROVISIONS, "Credit provisions to the credit portfolio of the financial system", Units.percent, "1988-06-01", MONEY_AND_CREDIT),
    of(1828, COMPULSORY_DEPOSITS, "Compulsory deposits in cash, end-of-month balance", Units.brlThousand, "1994-07-01", MONEY_AND_CREDIT),
    of(1787, BANK_RESERVES, "Bank reserves, end-of-month balance", Units.brlThousand, "1994-07-01", MONEY_AND_CREDIT),
)

private val ROUND_FOUR: List<SgsEntry> = SECTOR_CREDIT + SIZE_AND_CONTROL_CREDIT + CREDIT_COST_AND_TERM + PAYROLL_CREDIT +
    BROAD_CREDIT_SERIES + EXCHANGE_RATES + EXCHANGE_FLOWS + EXTERNAL_DEBT + BANKING

/**
 * The series of [ROUND_FOUR] a run that names nothing still ingests: the headlines. A nightly run has room for some
 * fifteen more requests; the euro, a daily series since 1998, takes three of them when its whole history is asked.
 */
private val ROUND_FOUR_NIGHTLY = setOf(21619, 3684, 3685, 24010, 11042, 27701, 27702, 2007, 25351, 28183, 29661, 22043, 22044)

// The public sector's borrowing requirement and debt by level of government. The source states the state-owned
// companies without the Petrobras and Eletrobras groups.
private val FEDERAL_WITHOUT_INSS = sector("federal-government-without-social-security", "Governo Federal sem INSS")
private val INSS = sector("social-security", "INSS")
private val FEDERAL_COMPANIES = sector("federal-state-owned-companies", "Empresas estatais federais")
private val STATE_LEVEL_COMPANIES = sector("state-governments-state-owned-companies", "Empresas estatais estaduais")
private val MUNICIPAL_COMPANIES = sector("municipal-governments-state-owned-companies", "Empresas estatais municipais")

private val INTERNAL_DEBT = debtBy("net-debt-origin", "internal", "Interna")
private val EXTERNAL_DEBT_PART = debtBy("net-debt-origin", "external", "Externa")

private val GENERAL_NET_DEBT_BALANCE = indicator("general-government-net-debt-balance", "Dívida líquida do governo geral - Saldos em R$", "General government net debt, balance in reais")
private val GROSS_DEBT_UNTIL_2007 = indicator(
    "gross-government-debt-until-2007-methodology-balance", "Dívida bruta do governo geral (metodologia até 2007) - Saldos em R$",
    "General government gross debt, balance in reais, by the methodology the source labels as used until 2007",
)
private val GROSS_DEBT_UNTIL_2007_TO_GDP = indicator(
    "gross-government-debt-until-2007-methodology", "Dívida bruta do governo geral/PIB (metodologia até 2007)",
    "General government gross debt as a share of GDP, by the methodology the source labels as used until 2007",
)

private val PUBLIC_SECTOR_BY_LEVEL: List<SgsEntry> = listOf(
    // Primary result: monthly flows, then 12 months to GDP.
    of(4641, PRIMARY, "Primary result, Banco Central, monthly flow (positive = deficit)", Units.brlMillion, "1999-01-01", FISCAL, CENTRAL_BANK),
    of(4643, PRIMARY, "Primary result, state governments, monthly flow (positive = deficit)", Units.brlMillion, "1998-01-01", FISCAL, STATE_GOVERNMENTS),
    of(4644, PRIMARY, "Primary result, municipal governments, monthly flow (positive = deficit)", Units.brlMillion, "1998-01-01", FISCAL, MUNICIPAL_GOVERNMENTS),
    of(4645, PRIMARY, "Primary result, state-owned companies (without Petrobras and Eletrobras), monthly flow (positive = deficit)", Units.brlMillion, "2001-12-01", FISCAL, STATE_OWNED_COMPANIES),
    of(4646, PRIMARY, "Primary result, federal state-owned companies (without Petrobras and Eletrobras), monthly flow (positive = deficit)", Units.brlMillion, "2001-12-01", FISCAL, FEDERAL_COMPANIES),
    of(4647, PRIMARY, "Primary result, state-owned companies of the states, monthly flow (positive = deficit)", Units.brlMillion, "1996-01-01", FISCAL, STATE_LEVEL_COMPANIES),
    of(4648, PRIMARY, "Primary result, state-owned companies of the municipalities, monthly flow (positive = deficit)", Units.brlMillion, "1996-01-01", FISCAL, MUNICIPAL_COMPANIES),
    of(7853, PRIMARY, "Primary result, Federal Government without the INSS, monthly flow (positive = deficit)", Units.brlMillion, "1999-01-01", FISCAL, FEDERAL_WITHOUT_INSS),
    of(7854, PRIMARY, "Primary result, social security (INSS), monthly flow (positive = deficit)", Units.brlMillion, "1998-01-01", FISCAL, INSS),
    of(5785, PRIMARY_TO_GDP, "Primary result, Banco Central, 12 months to GDP (positive = deficit)", Units.percent, "1999-12-01", FISCAL, CENTRAL_BANK),
    of(5787, PRIMARY_TO_GDP, "Primary result, state governments, 12 months to GDP (positive = deficit)", Units.percent, "1998-12-01", FISCAL, STATE_GOVERNMENTS),
    of(5788, PRIMARY_TO_GDP, "Primary result, municipal governments, 12 months to GDP (positive = deficit)", Units.percent, "1998-12-01", FISCAL, MUNICIPAL_GOVERNMENTS),
    of(5789, PRIMARY_TO_GDP, "Primary result, state-owned companies (without Petrobras and Eletrobras), 12 months to GDP (positive = deficit)", Units.percent, "2002-11-01", FISCAL, STATE_OWNED_COMPANIES),
    of(5790, PRIMARY_TO_GDP, "Primary result, federal state-owned companies (without Petrobras and Eletrobras), 12 months to GDP (positive = deficit)", Units.percent, "2002-11-01", FISCAL, FEDERAL_COMPANIES),
    of(5791, PRIMARY_TO_GDP, "Primary result, state-owned companies of the states, 12 months to GDP (positive = deficit)", Units.percent, "1998-12-01", FISCAL, STATE_LEVEL_COMPANIES),
    of(5792, PRIMARY_TO_GDP, "Primary result, state-owned companies of the municipalities, 12 months to GDP (positive = deficit)", Units.percent, "1998-12-01", FISCAL, MUNICIPAL_COMPANIES),
    of(7869, PRIMARY_TO_GDP, "Primary result, Federal Government without the INSS, 12 months to GDP (positive = deficit)", Units.percent, "1999-12-01", FISCAL, FEDERAL_WITHOUT_INSS),
    of(7870, PRIMARY_TO_GDP, "Primary result, social security (INSS), 12 months to GDP (positive = deficit)", Units.percent, "1998-12-01", FISCAL, INSS),
    // Nominal interest: monthly flows, then 12 months to GDP.
    of(4608, INTEREST, "Nominal interest, Banco Central, monthly flow (positive = deficit)", Units.brlMillion, "1999-01-01", FISCAL, CENTRAL_BANK),
    of(4610, INTEREST, "Nominal interest, state governments, monthly flow (positive = deficit)", Units.brlMillion, "1998-01-01", FISCAL, STATE_GOVERNMENTS),
    of(4611, INTEREST, "Nominal interest, municipal governments, monthly flow (positive = deficit)", Units.brlMillion, "1998-01-01", FISCAL, MUNICIPAL_GOVERNMENTS),
    of(4612, INTEREST, "Nominal interest, state-owned companies (without Petrobras and Eletrobras), monthly flow (positive = deficit)", Units.brlMillion, "2001-12-01", FISCAL, STATE_OWNED_COMPANIES),
    of(4613, INTEREST, "Nominal interest, federal state-owned companies (without Petrobras and Eletrobras), monthly flow (positive = deficit)", Units.brlMillion, "2001-12-01", FISCAL, FEDERAL_COMPANIES),
    of(4614, INTEREST, "Nominal interest, state-owned companies of the states, monthly flow (positive = deficit)", Units.brlMillion, "1998-01-01", FISCAL, STATE_LEVEL_COMPANIES),
    of(4615, INTEREST, "Nominal interest, state-owned companies of the municipalities, monthly flow (positive = deficit)", Units.brlMillion, "1998-01-01", FISCAL, MUNICIPAL_COMPANIES),
    of(5752, INTEREST_TO_GDP, "Nominal interest, Banco Central, 12 months to GDP (positive = deficit)", Units.percent, "1999-12-01", FISCAL, CENTRAL_BANK),
    of(5754, INTEREST_TO_GDP, "Nominal interest, state governments, 12 months to GDP (positive = deficit)", Units.percent, "1998-12-01", FISCAL, STATE_GOVERNMENTS),
    of(5755, INTEREST_TO_GDP, "Nominal interest, municipal governments, 12 months to GDP (positive = deficit)", Units.percent, "1998-12-01", FISCAL, MUNICIPAL_GOVERNMENTS),
    of(5756, INTEREST_TO_GDP, "Nominal interest, state-owned companies (without Petrobras and Eletrobras), 12 months to GDP (positive = deficit)", Units.percent, "2002-11-01", FISCAL, STATE_OWNED_COMPANIES),
    of(5757, INTEREST_TO_GDP, "Nominal interest, federal state-owned companies (without Petrobras and Eletrobras), 12 months to GDP (positive = deficit)", Units.percent, "2002-11-01", FISCAL, FEDERAL_COMPANIES),
    of(5758, INTEREST_TO_GDP, "Nominal interest, state-owned companies of the states, 12 months to GDP (positive = deficit)", Units.percent, "1998-12-01", FISCAL, STATE_LEVEL_COMPANIES),
    of(5759, INTEREST_TO_GDP, "Nominal interest, state-owned companies of the municipalities, 12 months to GDP (positive = deficit)", Units.percent, "1998-12-01", FISCAL, MUNICIPAL_COMPANIES),
    // Nominal result: monthly flows, then 12 months to GDP.
    of(4575, NOMINAL, "Nominal result, Banco Central, monthly flow (positive = deficit)", Units.brlMillion, "1999-01-01", FISCAL, CENTRAL_BANK),
    of(4577, NOMINAL, "Nominal result, state governments, monthly flow (positive = deficit)", Units.brlMillion, "1998-01-01", FISCAL, STATE_GOVERNMENTS),
    of(4578, NOMINAL, "Nominal result, municipal governments, monthly flow (positive = deficit)", Units.brlMillion, "1998-01-01", FISCAL, MUNICIPAL_GOVERNMENTS),
    of(4579, NOMINAL, "Nominal result, state-owned companies (without Petrobras and Eletrobras), monthly flow (positive = deficit)", Units.brlMillion, "2001-12-01", FISCAL, STATE_OWNED_COMPANIES),
    of(4580, NOMINAL, "Nominal result, federal state-owned companies (without Petrobras and Eletrobras), monthly flow (positive = deficit)", Units.brlMillion, "2001-12-01", FISCAL, FEDERAL_COMPANIES),
    of(4581, NOMINAL, "Nominal result, state-owned companies of the states, monthly flow (positive = deficit)", Units.brlMillion, "1998-01-01", FISCAL, STATE_LEVEL_COMPANIES),
    of(4582, NOMINAL, "Nominal result, state-owned companies of the municipalities, monthly flow (positive = deficit)", Units.brlMillion, "1998-01-01", FISCAL, MUNICIPAL_COMPANIES),
    of(5719, NOMINAL_TO_GDP, "Nominal result, Banco Central, 12 months to GDP (positive = deficit)", Units.percent, "1999-12-01", FISCAL, CENTRAL_BANK),
    of(5721, NOMINAL_TO_GDP, "Nominal result, state governments, 12 months to GDP (positive = deficit)", Units.percent, "1998-12-01", FISCAL, STATE_GOVERNMENTS),
    of(5722, NOMINAL_TO_GDP, "Nominal result, municipal governments, 12 months to GDP (positive = deficit)", Units.percent, "1998-12-01", FISCAL, MUNICIPAL_GOVERNMENTS),
    of(5723, NOMINAL_TO_GDP, "Nominal result, state-owned companies (without Petrobras and Eletrobras), 12 months to GDP (positive = deficit)", Units.percent, "2002-11-01", FISCAL, STATE_OWNED_COMPANIES),
    of(5724, NOMINAL_TO_GDP, "Nominal result, federal state-owned companies (without Petrobras and Eletrobras), 12 months to GDP (positive = deficit)", Units.percent, "2002-11-01", FISCAL, FEDERAL_COMPANIES),
    of(5725, NOMINAL_TO_GDP, "Nominal result, state-owned companies of the states, 12 months to GDP (positive = deficit)", Units.percent, "1998-12-01", FISCAL, STATE_LEVEL_COMPANIES),
    of(5726, NOMINAL_TO_GDP, "Nominal result, state-owned companies of the municipalities, 12 months to GDP (positive = deficit)", Units.percent, "1998-12-01", FISCAL, MUNICIPAL_COMPANIES),
    // Net debt by level, in reais from the real onwards and as a share of GDP: the total, then its internal and external parts.
    of(4468, NET_DEBT, "Net debt of the Federal Government and Banco Central, balance in reais", Units.brlMillion, "1994-07-01", FISCAL, FEDERAL_AND_CENTRAL_BANK),
    of(4469, NET_DEBT, "Net debt of the Federal Government, balance in reais", Units.brlMillion, "1998-02-01", FISCAL, FEDERAL),
    of(4470, NET_DEBT, "Net debt of the Banco Central, balance in reais", Units.brlMillion, "1998-02-01", FISCAL, CENTRAL_BANK),
    of(4475, NET_DEBT, "Net debt of federal state-owned companies (without Petrobras and Eletrobras), balance in reais", Units.brlMillion, "2001-12-01", FISCAL, FEDERAL_COMPANIES),
    of(4476, NET_DEBT, "Net debt of state-owned companies of the states, balance in reais", Units.brlMillion, "1998-02-01", FISCAL, STATE_LEVEL_COMPANIES),
    of(4477, NET_DEBT, "Net debt of state-owned companies of the municipalities, balance in reais", Units.brlMillion, "1998-02-01", FISCAL, MUNICIPAL_COMPANIES),
    of(4504, NET_DEBT_TO_GDP, "Net debt of the Federal Government to GDP", Units.percent, "2002-01-01", FISCAL, FEDERAL),
    of(4510, NET_DEBT_TO_GDP, "Net debt of federal state-owned companies (without Petrobras and Eletrobras) to GDP", Units.percent, "2001-12-01", FISCAL, FEDERAL_COMPANIES),
    of(4511, NET_DEBT_TO_GDP, "Net debt of state-owned companies of the states to GDP", Units.percent, "2002-01-01", FISCAL, STATE_LEVEL_COMPANIES),
    of(4512, NET_DEBT_TO_GDP, "Net debt of state-owned companies of the municipalities to GDP", Units.percent, "2002-01-01", FISCAL, MUNICIPAL_COMPANIES),
    of(4479, NET_DEBT, "Net internal debt of the Federal Government and Banco Central, balance in reais", Units.brlMillion, "1994-07-01", FISCAL, FEDERAL_AND_CENTRAL_BANK, INTERNAL_DEBT),
    of(4480, NET_DEBT, "Net internal debt of the Federal Government, balance in reais", Units.brlMillion, "1998-02-01", FISCAL, FEDERAL, INTERNAL_DEBT),
    of(4481, NET_DEBT, "Net internal debt of the Banco Central, balance in reais", Units.brlMillion, "1998-02-01", FISCAL, CENTRAL_BANK, INTERNAL_DEBT),
    of(4482, NET_DEBT, "Net internal debt of state and municipal governments, balance in reais", Units.brlMillion, "1994-07-01", FISCAL, STATES_AND_MUNICIPALITIES, INTERNAL_DEBT),
    of(4483, NET_DEBT, "Net internal debt of state governments, balance in reais", Units.brlMillion, "1998-02-01", FISCAL, STATE_GOVERNMENTS, INTERNAL_DEBT),
    of(4484, NET_DEBT, "Net internal debt of municipal governments, balance in reais", Units.brlMillion, "1998-02-01", FISCAL, MUNICIPAL_GOVERNMENTS, INTERNAL_DEBT),
    of(4485, NET_DEBT, "Net internal debt of state-owned companies (without Petrobras and Eletrobras), balance in reais", Units.brlMillion, "2001-12-01", FISCAL, STATE_OWNED_COMPANIES, INTERNAL_DEBT),
    of(4486, NET_DEBT, "Net internal debt of federal state-owned companies (without Petrobras and Eletrobras), balance in reais", Units.brlMillion, "2001-12-01", FISCAL, FEDERAL_COMPANIES, INTERNAL_DEBT),
    of(4487, NET_DEBT, "Net internal debt of state-owned companies of the states, balance in reais", Units.brlMillion, "1998-02-01", FISCAL, STATE_LEVEL_COMPANIES, INTERNAL_DEBT),
    of(4488, NET_DEBT, "Net internal debt of state-owned companies of the municipalities, balance in reais", Units.brlMillion, "1998-02-01", FISCAL, MUNICIPAL_COMPANIES, INTERNAL_DEBT),
    of(4489, NET_DEBT, "Net internal debt of the consolidated public sector, balance in reais", Units.brlMillion, "2001-12-01", FISCAL, PUBLIC_SECTOR, INTERNAL_DEBT),
    of(4514, NET_DEBT_TO_GDP, "Net internal debt of the Federal Government and Banco Central to GDP", Units.percent, "2002-01-01", FISCAL, FEDERAL_AND_CENTRAL_BANK, INTERNAL_DEBT),
    of(4515, NET_DEBT_TO_GDP, "Net internal debt of the Federal Government to GDP", Units.percent, "2001-12-01", FISCAL, FEDERAL, INTERNAL_DEBT),
    of(4516, NET_DEBT_TO_GDP, "Net internal debt of the Banco Central to GDP", Units.percent, "2002-01-01", FISCAL, CENTRAL_BANK, INTERNAL_DEBT),
    of(4517, NET_DEBT_TO_GDP, "Net internal debt of state and municipal governments to GDP", Units.percent, "2002-01-01", FISCAL, STATES_AND_MUNICIPALITIES, INTERNAL_DEBT),
    of(4518, NET_DEBT_TO_GDP, "Net internal debt of state governments to GDP", Units.percent, "2002-01-01", FISCAL, STATE_GOVERNMENTS, INTERNAL_DEBT),
    of(4519, NET_DEBT_TO_GDP, "Net internal debt of municipal governments to GDP", Units.percent, "2002-01-01", FISCAL, MUNICIPAL_GOVERNMENTS, INTERNAL_DEBT),
    of(4520, NET_DEBT_TO_GDP, "Net internal debt of state-owned companies (without Petrobras and Eletrobras) to GDP", Units.percent, "2001-12-01", FISCAL, STATE_OWNED_COMPANIES, INTERNAL_DEBT),
    of(4521, NET_DEBT_TO_GDP, "Net internal debt of federal state-owned companies (without Petrobras and Eletrobras) to GDP", Units.percent, "2001-12-01", FISCAL, FEDERAL_COMPANIES, INTERNAL_DEBT),
    of(4522, NET_DEBT_TO_GDP, "Net internal debt of state-owned companies of the states to GDP", Units.percent, "2002-01-01", FISCAL, STATE_LEVEL_COMPANIES, INTERNAL_DEBT),
    of(4523, NET_DEBT_TO_GDP, "Net internal debt of state-owned companies of the municipalities to GDP", Units.percent, "2002-01-01", FISCAL, MUNICIPAL_COMPANIES, INTERNAL_DEBT),
    of(4524, NET_DEBT_TO_GDP, "Net internal debt of the consolidated public sector to GDP", Units.percent, "2001-12-01", FISCAL, PUBLIC_SECTOR, INTERNAL_DEBT),
    of(4490, NET_DEBT, "Net external debt of the Federal Government and Banco Central, balance in reais", Units.brlMillion, "1994-07-01", FISCAL, FEDERAL_AND_CENTRAL_BANK, EXTERNAL_DEBT_PART),
    of(4491, NET_DEBT, "Net external debt of the Federal Government, balance in reais", Units.brlMillion, "1998-02-01", FISCAL, FEDERAL, EXTERNAL_DEBT_PART),
    of(4492, NET_DEBT, "Net external debt of the Banco Central, balance in reais", Units.brlMillion, "1998-02-01", FISCAL, CENTRAL_BANK, EXTERNAL_DEBT_PART),
    of(4493, NET_DEBT, "Net external debt of state and municipal governments, balance in reais", Units.brlMillion, "1994-07-01", FISCAL, STATES_AND_MUNICIPALITIES, EXTERNAL_DEBT_PART),
    of(4494, NET_DEBT, "Net external debt of state governments, balance in reais", Units.brlMillion, "1998-02-01", FISCAL, STATE_GOVERNMENTS, EXTERNAL_DEBT_PART),
    of(4495, NET_DEBT, "Net external debt of municipal governments, balance in reais", Units.brlMillion, "1998-02-01", FISCAL, MUNICIPAL_GOVERNMENTS, EXTERNAL_DEBT_PART),
    of(4496, NET_DEBT, "Net external debt of state-owned companies (without Petrobras and Eletrobras), balance in reais", Units.brlMillion, "2001-12-01", FISCAL, STATE_OWNED_COMPANIES, EXTERNAL_DEBT_PART),
    of(4497, NET_DEBT, "Net external debt of federal state-owned companies (without Petrobras and Eletrobras), balance in reais", Units.brlMillion, "2001-12-01", FISCAL, FEDERAL_COMPANIES, EXTERNAL_DEBT_PART),
    of(4498, NET_DEBT, "Net external debt of state-owned companies of the states, balance in reais", Units.brlMillion, "1998-02-01", FISCAL, STATE_LEVEL_COMPANIES, EXTERNAL_DEBT_PART),
    of(4499, NET_DEBT, "Net external debt of state-owned companies of the municipalities, balance in reais", Units.brlMillion, "1998-02-01", FISCAL, MUNICIPAL_COMPANIES, EXTERNAL_DEBT_PART),
    of(4500, NET_DEBT, "Net external debt of the consolidated public sector, balance in reais", Units.brlMillion, "2001-12-01", FISCAL, PUBLIC_SECTOR, EXTERNAL_DEBT_PART),
    of(4525, NET_DEBT_TO_GDP, "Net external debt of the Federal Government and Banco Central to GDP", Units.percent, "2002-01-01", FISCAL, FEDERAL_AND_CENTRAL_BANK, EXTERNAL_DEBT_PART),
    of(4526, NET_DEBT_TO_GDP, "Net external debt of the Federal Government to GDP", Units.percent, "2002-01-01", FISCAL, FEDERAL, EXTERNAL_DEBT_PART),
    of(4527, NET_DEBT_TO_GDP, "Net external debt of the Banco Central to GDP", Units.percent, "2002-01-01", FISCAL, CENTRAL_BANK, EXTERNAL_DEBT_PART),
    of(4528, NET_DEBT_TO_GDP, "Net external debt of state and municipal governments to GDP", Units.percent, "2002-01-01", FISCAL, STATES_AND_MUNICIPALITIES, EXTERNAL_DEBT_PART),
    of(4529, NET_DEBT_TO_GDP, "Net external debt of state governments to GDP", Units.percent, "2002-01-01", FISCAL, STATE_GOVERNMENTS, EXTERNAL_DEBT_PART),
    of(4530, NET_DEBT_TO_GDP, "Net external debt of municipal governments to GDP", Units.percent, "2002-01-01", FISCAL, MUNICIPAL_GOVERNMENTS, EXTERNAL_DEBT_PART),
    of(4531, NET_DEBT_TO_GDP, "Net external debt of state-owned companies (without Petrobras and Eletrobras) to GDP", Units.percent, "2001-12-01", FISCAL, STATE_OWNED_COMPANIES, EXTERNAL_DEBT_PART),
    of(4532, NET_DEBT_TO_GDP, "Net external debt of federal state-owned companies (without Petrobras and Eletrobras) to GDP", Units.percent, "2001-12-01", FISCAL, FEDERAL_COMPANIES, EXTERNAL_DEBT_PART),
    of(4533, NET_DEBT_TO_GDP, "Net external debt of state-owned companies of the states to GDP", Units.percent, "2002-01-01", FISCAL, STATE_LEVEL_COMPANIES, EXTERNAL_DEBT_PART),
    of(4534, NET_DEBT_TO_GDP, "Net external debt of state-owned companies of the municipalities to GDP", Units.percent, "2002-01-01", FISCAL, MUNICIPAL_COMPANIES, EXTERNAL_DEBT_PART),
    of(4535, NET_DEBT_TO_GDP, "Net external debt of the consolidated public sector to GDP", Units.percent, "2001-12-01", FISCAL, PUBLIC_SECTOR, EXTERNAL_DEBT_PART),
    // General government: net debt in reais, and gross debt by the methodology the source labels as used until 2007.
    of(4501, GENERAL_NET_DEBT_BALANCE, "General government net debt, balance in reais", Units.brlMillion, "1998-02-01", FISCAL, GENERAL_GOVERNMENT),
    of(4502, GROSS_DEBT_UNTIL_2007, "General government gross debt, balance in reais (methodology used until 2007)", Units.brlMillion, "1998-02-01", FISCAL, GENERAL_GOVERNMENT),
    of(4537, GROSS_DEBT_UNTIL_2007_TO_GDP, "General government gross debt to GDP (methodology used until 2007)", Units.percent, "2002-01-01", FISCAL, GENERAL_GOVERNMENT),
)

// The detail of the balance of payments (BPM6). A component shares the indicator of the total it is part of and says
// in a dimension which part it is; the total carries none. Credits and debits are both served positive. In the
// financial account a positive value is a net acquisition of assets or a net incurrence of liabilities, and a net is
// assets less liabilities.
private fun bop(dimension: String, code: String, label: String) = Dimension("bop-$dimension", "observatorio-bop-$dimension", code, label)

private val MANUFACTURING_SERVICES = bop("service", "manufacturing-on-inputs", "Serviços de manufatura sobre insumos físicos pertencentes a outros")
private val MAINTENANCE_SERVICES = bop("service", "maintenance-and-repair", "Manutenção e reparo")
private val TRANSPORT = bop("service", "transport", "Transportes")
private val TRAVEL = bop("service", "travel", "Viagens")
private val CONSTRUCTION_SERVICES = bop("service", "construction", "Construção")
private val INSURANCE_SERVICES = bop("service", "insurance", "Seguros")
private val FINANCIAL_SERVICES = bop("service", "financial", "Serviços financeiros")
private val INTELLECTUAL_PROPERTY = bop("service", "intellectual-property", "Propriedade intelectual")
private val TELECOM_SERVICES = bop("service", "telecommunication-computer-information", "Telecomunicação, computação e informações")
private val EQUIPMENT_RENTAL = bop("service", "equipment-rental", "Aluguel de equipamentos")
private val BUSINESS_SERVICES = bop("service", "other-business", "Outros serviços de negócio")
private val CULTURAL_SERVICES = bop("service", "personal-cultural-recreational", "Serviços culturais, pessoais e recreativos")
private val GOVERNMENT_SERVICES = bop("service", "government", "Serviços governamentais")
private val COMPENSATION = bop("income", "compensation-of-employees", "Remuneração de empregados")
private val INVESTMENT_INCOME = bop("income", "investment", "Renda de investimentos")
private val DIRECT_INCOME = bop("income", "direct-investment", "Renda de investimento direto")
private val PORTFOLIO_INCOME = bop("income", "portfolio-investment", "Renda de investimento em carteira")
private val OTHER_INCOME = bop("income", "other-investment", "Renda de outros investimentos")
private val RESERVE_INCOME = bop("income", "reserve-assets", "Renda de reservas")
private val DIVIDENDS = bop("income-component", "distributed-profits-and-dividends", "Lucros e dividendos")
private val REINVESTED_INCOME = bop("income-component", "reinvested-earnings", "Lucros reinvestidos")
private val INTERCOMPANY_INTEREST = bop("income-component", "intercompany-interest", "Juros de operações intercompanhia")
private val EXTERNAL_SECURITIES_INTEREST = bop("income-component", "interest-on-securities-issued-abroad", "Juros de títulos negociados no mercado externo")
private val DOMESTIC_SECURITIES_INTEREST = bop("income-component", "interest-on-securities-issued-in-brazil", "Juros de títulos negociados no mercado doméstico")
private val ASSETS = bop("side", "assets", "Ativos")
private val LIABILITIES = bop("side", "liabilities", "Passivos")
private val EQUITY = bop("instrument", "equity", "Participação no capital")
private val EQUITY_BUT_REINVESTED = bop("instrument", "equity-excluding-reinvested-earnings", "Participação no capital, exceto reinvestimento de lucros")
private val REINVESTED = bop("instrument", "reinvested-earnings", "Reinvestimento de lucros")
private val INTERCOMPANY = bop("instrument", "intercompany-operations", "Operações intercompanhia")
private val SHARES = bop("instrument", "shares", "Ações")
private val FUNDS = bop("instrument", "investment-funds", "Fundos de investimento")
private val DEBT_SECURITIES = bop("instrument", "debt-securities", "Títulos de dívida")
private val OTHER_EQUITY = bop("instrument", "other-equity", "Outras participações em capital")
private val CURRENCY_DEPOSITS = bop("instrument", "currency-and-deposits", "Moeda e depósitos")
private val LOANS = bop("instrument", "loans", "Empréstimos")
private val INSURANCE_PENSIONS = bop("instrument", "insurance-pensions-guarantees", "Seguros, pensões e fundos de garantia")
private val TRADE_CREDIT = bop("instrument", "trade-credit-and-advances", "Créditos comerciais e adiantamentos")
private val OTHER_ACCOUNTS = bop("instrument", "other-accounts", "Outras contas a pagar/receber")
private val SDR = bop("instrument", "special-drawing-rights", "Direitos Especiais de Saque")
private val ISSUED_IN_BRAZIL = bop("market", "brazil", "No país")
private val ISSUED_ABROAD = bop("market", "abroad", "No exterior")

private val SERVICES_CREDIT = indicator("services-credit", "Balanço de Pagamentos - Serviços - receita", "Services, credits, monthly")
private val SERVICES_DEBIT = indicator("services-debit", "Balanço de Pagamentos - Serviços - despesa", "Services, debits, monthly")
private val PRIMARY_INCOME_CREDIT = indicator("primary-income-credit", "Balanço de Pagamentos - Renda primária - receita", "Primary income, credits, monthly")
private val PRIMARY_INCOME_DEBIT = indicator("primary-income-debit", "Balanço de Pagamentos - Renda primária - despesa", "Primary income, debits, monthly")
private val SECONDARY_INCOME_CREDIT = indicator("secondary-income-credit", "Balanço de Pagamentos - Renda secundária - receita", "Secondary income, credits, monthly")
private val SECONDARY_INCOME_DEBIT = indicator("secondary-income-debit", "Balanço de Pagamentos - Renda secundária - despesa", "Secondary income, debits, monthly")
private val DIRECT_NET = indicator("direct-investment-net", "Balanço de Pagamentos - Investimento direto - líquido", "Direct investment, net (assets less liabilities), monthly")
private val OTHER_INVESTMENT_NET = indicator("other-investment-net", "Balanço de Pagamentos - Outros investimentos - líquido", "Other investment, net (assets less liabilities), monthly: positive is a net outflow. A liabilities component is positive when liabilities rise and is subtracted, not added")
private val DERIVATIVES_NET = indicator("financial-derivatives-net", "Balanço de Pagamentos - Derivativos - líquido", "Financial derivatives, net (assets less liabilities), monthly: positive is a net outflow. A liabilities component is positive when liabilities rise and is subtracted, not added")
private val RESERVE_TRANSACTIONS = indicator("reserve-assets-transactions", "Balanço de Pagamentos - Ativos de reserva", "Transactions in reserve assets (not the stock of reserves), monthly. A positive value is a net acquisition")
private val CAPITAL_ACCOUNT = indicator("capital-account-balance", "Balanço de Pagamentos - Conta capital - saldo", "Capital account, balance, monthly")
private val ERRORS_OMISSIONS = indicator("errors-and-omissions", "Balanço de Pagamentos - Erros e omissões", "Errors and omissions, monthly: financial account less current and capital accounts")

private fun external(code: Int, indicator: Indicator, title: String, vararg dimensions: Dimension, from: String = "1995-01-01") =
    of(code, indicator, "$title, monthly", Units.usdMillion, from, EXTERNAL, *dimensions)

// The source has no value of reinvested earnings in Brazil, nor of the net of them, from 1999 to 2009.
private val BALANCE_OF_PAYMENTS_DETAIL: List<SgsEntry> = listOf(
    external(22720, SERVICES_CREDIT, "Services, credits"),
    external(22721, SERVICES_DEBIT, "Services, debits"),
    external(22741, SERVICES_CREDIT, "Travel, credits (spending of non-residents in Brazil)", TRAVEL),
    external(22742, SERVICES_DEBIT, "Travel, debits (spending of residents abroad)", TRAVEL),
    external(22729, SERVICES_CREDIT, "Transport services, credits", TRANSPORT),
    external(22730, SERVICES_DEBIT, "Transport services, debits", TRANSPORT),
    external(22722, SERVICES_BALANCE, "Manufacturing services on inputs owned by others, net", MANUFACTURING_SERVICES),
    external(22725, SERVICES_BALANCE, "Maintenance and repair services, net", MAINTENANCE_SERVICES),
    external(22728, SERVICES_BALANCE, "Transport services, net", TRANSPORT),
    external(22740, SERVICES_BALANCE, "Travel, net", TRAVEL),
    external(22761, SERVICES_BALANCE, "Construction services, net", CONSTRUCTION_SERVICES),
    external(22764, SERVICES_BALANCE, "Insurance services, net", INSURANCE_SERVICES),
    external(22767, SERVICES_BALANCE, "Financial services, net", FINANCIAL_SERVICES),
    external(22776, SERVICES_BALANCE, "Charges for the use of intellectual property, net", INTELLECTUAL_PROPERTY),
    external(22779, SERVICES_BALANCE, "Telecommunication, computer and information services, net", TELECOM_SERVICES),
    external(22782, SERVICES_BALANCE, "Equipment rental, net", EQUIPMENT_RENTAL),
    external(22785, SERVICES_BALANCE, "Other business services, including architecture and engineering, net", BUSINESS_SERVICES),
    external(22788, SERVICES_BALANCE, "Personal, cultural and recreational services, net", CULTURAL_SERVICES),
    external(22797, SERVICES_BALANCE, "Government services, net", GOVERNMENT_SERVICES),
    external(22801, PRIMARY_INCOME_CREDIT, "Primary income, credits"),
    external(22802, PRIMARY_INCOME_DEBIT, "Primary income, debits"),
    external(22803, PRIMARY_INCOME_BALANCE, "Compensation of employees, net", COMPENSATION),
    external(22806, PRIMARY_INCOME_BALANCE, "Investment income, net", INVESTMENT_INCOME),
    external(22809, PRIMARY_INCOME_BALANCE, "Direct investment income, net", DIRECT_INCOME),
    external(22812, PRIMARY_INCOME_BALANCE, "Direct investment income, distributed profits and dividends, net", DIRECT_INCOME, DIVIDENDS),
    external(22813, PRIMARY_INCOME_CREDIT, "Direct investment income, distributed profits and dividends, credits", DIRECT_INCOME, DIVIDENDS),
    external(22814, PRIMARY_INCOME_DEBIT, "Direct investment income, distributed profits and dividends, debits", DIRECT_INCOME, DIVIDENDS),
    external(22815, PRIMARY_INCOME_BALANCE, "Direct investment income, reinvested earnings, net", DIRECT_INCOME, REINVESTED_INCOME),
    external(22818, PRIMARY_INCOME_BALANCE, "Direct investment income, interest on intercompany lending, net", DIRECT_INCOME, INTERCOMPANY_INTEREST),
    external(22821, PRIMARY_INCOME_BALANCE, "Portfolio investment income, net", PORTFOLIO_INCOME),
    external(22824, PRIMARY_INCOME_BALANCE, "Portfolio investment income, profits and dividends, net", PORTFOLIO_INCOME, DIVIDENDS),
    external(22827, PRIMARY_INCOME_BALANCE, "Portfolio investment income, interest on securities issued abroad, net", PORTFOLIO_INCOME, EXTERNAL_SECURITIES_INTEREST),
    external(22830, PRIMARY_INCOME_BALANCE, "Portfolio investment income, interest on securities issued in Brazil, debits (served negative)", PORTFOLIO_INCOME, DOMESTIC_SECURITIES_INTEREST),
    external(22831, PRIMARY_INCOME_BALANCE, "Other investment income, interest, net", OTHER_INCOME),
    external(22834, PRIMARY_INCOME_CREDIT, "Reserve asset income, credits", RESERVE_INCOME),
    external(22839, SECONDARY_INCOME_CREDIT, "Secondary income, credits"),
    external(22840, SECONDARY_INCOME_DEBIT, "Secondary income, debits"),
    external(22851, CAPITAL_ACCOUNT, "Capital account, balance"),
    external(22864, DIRECT_NET, "Direct investment, net (abroad less in Brazil)"),
    external(22888, DIRECT_IN_BRAZIL, "Direct investment in Brazil, equity, net liabilities incurred", EQUITY),
    external(22891, DIRECT_IN_BRAZIL, "Direct investment in Brazil, equity excluding reinvested earnings, net liabilities incurred", EQUITY_BUT_REINVESTED),
    external(22892, DIRECT_IN_BRAZIL, "Direct investment in Brazil, reinvested earnings, net liabilities incurred", REINVESTED),
    external(22893, DIRECT_IN_BRAZIL, "Direct investment in Brazil, intercompany lending, net liabilities incurred", INTERCOMPANY),
    external(22868, DIRECT_ABROAD, "Direct investment abroad, equity, net assets acquired", EQUITY),
    external(22872, DIRECT_ABROAD, "Direct investment abroad, reinvested earnings, net assets acquired", REINVESTED, from = "2010-01-01"),
    external(22873, DIRECT_ABROAD, "Direct investment abroad, intercompany lending, net assets acquired", INTERCOMPANY),
    external(22906, PORTFOLIO_NET, "Portfolio investment assets, net acquisition", ASSETS),
    external(22909, PORTFOLIO_NET, "Portfolio investment assets, shares, net acquisition", ASSETS, SHARES),
    external(22912, PORTFOLIO_NET, "Portfolio investment assets, investment funds, net acquisition", ASSETS, FUNDS),
    external(22915, PORTFOLIO_NET, "Portfolio investment assets, debt securities, net acquisition", ASSETS, DEBT_SECURITIES),
    external(22924, PORTFOLIO_NET, "Portfolio investment liabilities, net incurrence", LIABILITIES),
    external(22927, PORTFOLIO_NET, "Portfolio investment liabilities, shares, net incurrence", LIABILITIES, SHARES),
    external(22930, PORTFOLIO_NET, "Portfolio investment liabilities, shares traded in Brazil, net incurrence", LIABILITIES, SHARES, ISSUED_IN_BRAZIL),
    external(22933, PORTFOLIO_NET, "Portfolio investment liabilities, shares traded abroad, net incurrence", LIABILITIES, SHARES, ISSUED_ABROAD),
    external(22936, PORTFOLIO_NET, "Portfolio investment liabilities, investment funds, net incurrence", LIABILITIES, FUNDS),
    external(22939, PORTFOLIO_NET, "Portfolio investment liabilities, debt securities, net incurrence", LIABILITIES, DEBT_SECURITIES),
    external(22942, PORTFOLIO_NET, "Portfolio investment liabilities, debt securities traded in Brazil, net incurrence", LIABILITIES, DEBT_SECURITIES, ISSUED_IN_BRAZIL),
    external(22945, PORTFOLIO_NET, "Portfolio investment liabilities, debt securities traded abroad, net incurrence", LIABILITIES, DEBT_SECURITIES, ISSUED_ABROAD),
    external(22966, DERIVATIVES_NET, "Financial derivatives, net (assets less liabilities)"),
    external(22967, DERIVATIVES_NET, "Financial derivatives, assets (net acquisition in the month)", ASSETS),
    external(22968, DERIVATIVES_NET, "Financial derivatives, liabilities (net incurrence in the month)", LIABILITIES),
    external(22969, OTHER_INVESTMENT_NET, "Other investment, net (assets less liabilities)"),
    external(22970, OTHER_INVESTMENT_NET, "Other investment assets, net acquisition", ASSETS),
    external(22971, OTHER_INVESTMENT_NET, "Other investment liabilities, net incurrence", LIABILITIES),
    external(22972, OTHER_INVESTMENT_NET, "Other investment, other equity, net (assets less liabilities)", OTHER_EQUITY),
    external(22979, OTHER_INVESTMENT_NET, "Other investment, currency and deposits, net (assets less liabilities)", CURRENCY_DEPOSITS),
    external(22990, OTHER_INVESTMENT_NET, "Other investment, loans, net (assets less liabilities)", LOANS),
    external(23021, OTHER_INVESTMENT_NET, "Other investment, insurance, pension and guarantee schemes, net (assets less liabilities)", INSURANCE_PENSIONS),
    external(23024, OTHER_INVESTMENT_NET, "Other investment, trade credit and advances, net (assets less liabilities)", TRADE_CREDIT),
    external(23035, OTHER_INVESTMENT_NET, "Other investment, other accounts receivable and payable, net (assets less liabilities)", OTHER_ACCOUNTS),
    external(23042, OTHER_INVESTMENT_NET, "Other investment liabilities, special drawing rights, net incurrence", LIABILITIES, SDR),
    external(23043, RESERVE_TRANSACTIONS, "Transactions in reserve assets (positive = net acquisition)"),
    external(23060, ERRORS_OMISSIONS, "Errors and omissions"),
)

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
        22885, DIRECT_IN_BRAZIL,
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
) + STATE_ACTIVITY + REGION_ACTIVITY + CREDIT_MODALITIES + STATE_CREDIT + INFLATION +
    RATES_AND_SAVINGS + BALANCE_OF_PAYMENTS + DEBT_BY_LEVEL + FORMAL_JOBS_SERIES + ROUND_FOUR +
    PUBLIC_SECTOR_BY_LEVEL + BALANCE_OF_PAYMENTS_DETAIL + NEW_LENDING_DETAIL + FORMAL_JOBS_BY_SECTION + HOUSEHOLD_INCOME_SERIES

/** The Banco Central's time series system: one dataset, one API, one line per series in [SGS_SERIES]. */
internal fun bcbSgs(url: String, entries: List<SgsEntry> = SGS_SERIES): PortfolioPart {
    val sgs = Dataset("bcb-sgs", "SGS", "Sistema Gerenciador de Séries Temporais", BCB.id)
    val api = Distribution("bcb-sgs-api", sgs.id, "SGS API", url)
    val descriptors = entries.map {
        SeriesDescriptor(
            it.id, api.id,
            when (it.frequency) {
                Frequency.MONTHLY -> EveryMonths.MONTHLY
                Frequency.QUARTERLY -> EveryMonths.QUARTERLY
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
        // One request per series, and a run may make 500 for all sources together. Credit by state (81 monthly series)
        // by modality (47), most of the fourth round (131), the public sector's borrowing and debt by level (103), the
        // detail of the balance of payments (73), that of new lending (63), formal jobs by section (13) and household
        // disposable income (3) are therefore ingested by name: `ops/observatorio.sh ingest` followed by the ids.
        seriesOnRequest = (STATE_CREDIT + CREDIT_MODALITIES + ROUND_FOUR.filter { it.code !in ROUND_FOUR_NIGHTLY } + PUBLIC_SECTOR_BY_LEVEL +
            BALANCE_OF_PAYMENTS_DETAIL + NEW_LENDING_DETAIL +
            FORMAL_JOBS_BY_SECTION + HOUSEHOLD_INCOME_SERIES)
            .filter { it in entries }.mapTo(mutableSetOf()) { it.id },
        services = listOf(
            SgsService(
                sgs, api, descriptors, entries.associate { it.id to it.code }, entries.filter { it.frequency == Frequency.MONTHLY }.mapTo(mutableSetOf()) { it.id },
                entries.filter { it.scheduled }.mapTo(mutableSetOf()) { it.id }, entries.filter { it.frequency == Frequency.QUARTERLY }.mapTo(mutableSetOf()) { it.id },
            ),
        ),
    )
}
