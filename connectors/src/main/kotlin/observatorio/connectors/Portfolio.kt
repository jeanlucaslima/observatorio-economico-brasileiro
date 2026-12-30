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
import observatorio.knowledge.Source
import observatorio.knowledge.Transformation
import observatorio.source.AfterPeriodEnds
import observatorio.source.EveryMonths
import observatorio.source.HistoricalCoverage
import observatorio.source.RevisionPolicy
import observatorio.source.RevisionScope
import observatorio.source.SeriesDescriptor

/**
 * The series this system ingests: what they are, how they behave and who serves them.
 *
 * To add one that an existing service can read, add its catalog entry, its descriptor and its code here.
 * Economy refers to series by these IDs.
 */
class Portfolio(sgsUrl: String = "https://api.bcb.gov.br/dados/serie", sidraUrl: String = "https://apisidra.ibge.gov.br") {
    val sources = listOf(
        Source("bcb", "BCB", "Banco Central do Brasil", "https://www.bcb.gov.br"),
        Source("ibge", "IBGE", "Instituto Brasileiro de Geografia e Estatística", "https://www.ibge.gov.br"),
    )
    private val sgs = Dataset("bcb-sgs", "SGS", "Sistema Gerenciador de Séries Temporais", "bcb")
    private val sgsApi = Distribution("bcb-sgs-api", sgs.id, "SGS API", sgsUrl)
    private val sidra1737 = Dataset("ibge-sidra-1737", "SIDRA 1737", "IPCA: série histórica", "ibge", "https://sidra.ibge.gov.br/tabela/1737")
    private val sidra1737Api = Distribution("ibge-sidra-1737-api", sidra1737.id, "SIDRA API", sidraUrl)
    val distributions = listOf(sgsApi, sidra1737Api)
    val indicators = listOf(
        Indicator("selic-effective", "SELIC_EFFECTIVE", "Taxa Selic efetiva", "bcb", "Effective overnight interest rate"),
        Indicator("ipca", "IPCA", "Índice Nacional de Preços ao Consumidor Amplo", "ibge", "Consumer price inflation"),
        Indicator("exchange-rate-brl-usd", "EXCHANGE_RATE_BRL_USD", "Taxa de câmbio R$/US$ (venda)", "bcb", "Exchange rate, reais per US dollar (PTAX selling)"),
        Indicator("household-debt-to-income", "HOUSEHOLD_DEBT_TO_INCOME", "Endividamento das famílias", "bcb", "Household debt as a share of 12-month income"),
        Indicator("household-debt-service", "HOUSEHOLD_DEBT_SERVICE", "Comprometimento de renda das famílias", "bcb", "Household debt service as a share of income"),
        Indicator("credit-balance", "CREDIT_BALANCE", "Saldo de crédito do SFN", "bcb", "Outstanding credit of the financial system"),
        Indicator("credit-to-gdp", "CREDIT_TO_GDP", "Crédito/PIB", "bcb", "Outstanding credit as a share of GDP"),
        Indicator("credit-interest-nonearmarked", "CREDIT_INTEREST_NONEARMARKED", "Taxa média de juros do crédito livre", "bcb", "Average interest rate on non-earmarked credit"),
        Indicator("gross-government-debt", "GROSS_GOVERNMENT_DEBT", "Dívida bruta do governo geral/PIB", "bcb", "General government gross debt as a share of GDP"),
        Indicator("public-net-debt", "PUBLIC_NET_DEBT", "Dívida líquida do setor público/PIB", "bcb", "Public sector net debt as a share of GDP"),
    )
    private val brazil = listOf(Dimension.geography(GeographyScheme.COUNTRY, "BR", "Brasil"))
    val series = listOf(
        Series(
            "bcb-sgs-11", "11", "Effective Selic", "selic-effective", sgs.id, Frequency.BUSINESS_DAILY, Transformation.NONE,
            MeasurementUnit("percent-per-day", "Percent per business day", "% a.d."), brazil,
        ),
        Series(
            "ibge-sidra-1737-2265", "2265", "IPCA, 12-month change", "ipca", sidra1737.id, Frequency.MONTHLY,
            Transformation.CHANGE_OVER_12_MONTHS, MeasurementUnit("percent", "Percent", "%"), brazil,
        ),
        Series(
            "ibge-sidra-1737-63", "63", "IPCA, monthly change", "ipca", sidra1737.id, Frequency.MONTHLY,
            Transformation.CHANGE_ON_PREVIOUS_PERIOD, MeasurementUnit("percent", "Percent", "%"), brazil,
        ),
        Series(
            "ibge-sidra-1737-69", "69", "IPCA, year-to-date change", "ipca", sidra1737.id, Frequency.MONTHLY,
            Transformation.CHANGE_YEAR_TO_DATE, MeasurementUnit("percent", "Percent", "%"), brazil,
        ),
        Series(
            "bcb-sgs-1", "1", "BRL/USD exchange rate (selling)", "exchange-rate-brl-usd", sgs.id, Frequency.BUSINESS_DAILY,
            Transformation.NONE, MeasurementUnit("brl-per-usd", "Brazilian reais per US dollar", "R$/US$"), brazil,
        ),
        Series(
            "bcb-sgs-29037", "29037", "Household debt to income", "household-debt-to-income", sgs.id, Frequency.MONTHLY,
            Transformation.NONE, MeasurementUnit("percent", "Percent", "%"), brazil,
        ),
        Series(
            "bcb-sgs-29034", "29034", "Household debt service ratio", "household-debt-service", sgs.id, Frequency.MONTHLY,
            Transformation.NONE, MeasurementUnit("percent", "Percent", "%"), brazil,
        ),
        Series(
            "bcb-sgs-20539", "20539", "Credit balance of the financial system", "credit-balance", sgs.id, Frequency.MONTHLY,
            Transformation.NONE, MeasurementUnit("brl-million", "Millions of reais", "R$ mi"), brazil,
        ),
        Series(
            "bcb-sgs-20622", "20622", "Credit to GDP", "credit-to-gdp", sgs.id, Frequency.MONTHLY,
            Transformation.NONE, MeasurementUnit("percent", "Percent", "%"), brazil,
        ),
        Series(
            "bcb-sgs-20714", "20714", "Average interest rate on non-earmarked credit", "credit-interest-nonearmarked", sgs.id, Frequency.MONTHLY,
            Transformation.NONE, MeasurementUnit("percent-per-year", "Percent per year", "% a.a."), brazil,
        ),
        Series(
            "bcb-sgs-13762", "13762", "General government gross debt to GDP", "gross-government-debt", sgs.id, Frequency.MONTHLY,
            Transformation.NONE, MeasurementUnit("percent", "Percent", "%"), brazil,
        ),
        Series(
            "bcb-sgs-4513", "4513", "Public sector net debt to GDP", "public-net-debt", sgs.id, Frequency.MONTHLY,
            Transformation.NONE, MeasurementUnit("percent", "Percent", "%"), brazil,
        ),
    )

    // The delays and revision habits below are our estimates. Neither source documents them.
    private val selic = SeriesDescriptor(
        "bcb-sgs-11", sgsApi.id, BankHolidays.businessDays, AfterPeriodEnds(Duration.ZERO, Duration.ofDays(2), KNOWLEDGE_ZONE),
        HistoricalCoverage(LocalDate.of(1986, 6, 4)), RevisionPolicy(RevisionScope.Latest(20), Duration.ofDays(7)), Duration.ofHours(6),
    )
    private val ipca = SeriesDescriptor(
        "ibge-sidra-1737-2265", sidra1737Api.id, EveryMonths.MONTHLY, AfterPeriodEnds(Duration.ofDays(5), Duration.ofDays(15), KNOWLEDGE_ZONE),
        HistoricalCoverage(LocalDate.of(1979, 12, 1)), RevisionPolicy(RevisionScope.Latest(13), Duration.ofDays(30)), Duration.ofHours(6),
    )
    // The monthly and year-to-date IPCA variations live in the same table as the 12-month one and behave the same way.
    private val ipcaMonthly = ipca.copy(seriesId = "ibge-sidra-1737-63")
    private val ipcaYearToDate = ipca.copy(seriesId = "ibge-sidra-1737-69")
    // The selling US-dollar rate is published each business day and, like Selic, is not revised afterwards.
    private val dollar = SeriesDescriptor(
        "bcb-sgs-1", sgsApi.id, BankHolidays.businessDays, AfterPeriodEnds(Duration.ZERO, Duration.ofDays(2), KNOWLEDGE_ZONE),
        HistoricalCoverage(LocalDate.of(1994, 7, 1)), RevisionPolicy(RevisionScope.None, Duration.ofDays(7)), Duration.ofHours(6),
    )
    // A monthly BCB series: dated the first of each month, released some weeks after the month ends and
    // revised for a while afterwards. The delays and lookback are estimates, as elsewhere. Household series
    // lag by about two months; credit and debt statistics by about one.
    private fun monthlySgs(seriesId: String, from: LocalDate, earliest: Long, latest: Long) = SeriesDescriptor(
        seriesId, sgsApi.id, EveryMonths.MONTHLY, AfterPeriodEnds(Duration.ofDays(earliest), Duration.ofDays(latest), KNOWLEDGE_ZONE),
        HistoricalCoverage(from), RevisionPolicy(RevisionScope.Latest(6), Duration.ofDays(30)), Duration.ofHours(6),
    )
    private val householdDebt = monthlySgs("bcb-sgs-29037", LocalDate.of(2005, 1, 1), earliest = 50, latest = 95)
    private val householdDebtService = monthlySgs("bcb-sgs-29034", LocalDate.of(2005, 3, 1), earliest = 50, latest = 95)
    private val creditBalance = monthlySgs("bcb-sgs-20539", LocalDate.of(2007, 3, 1), earliest = 25, latest = 60)
    private val creditToGdp = monthlySgs("bcb-sgs-20622", LocalDate.of(2007, 3, 1), earliest = 25, latest = 60)
    private val creditRate = monthlySgs("bcb-sgs-20714", LocalDate.of(2011, 3, 1), earliest = 25, latest = 60)
    private val grossDebt = monthlySgs("bcb-sgs-13762", LocalDate.of(2006, 12, 1), earliest = 25, latest = 60)
    private val netDebt = monthlySgs("bcb-sgs-4513", LocalDate.of(2001, 12, 1), earliest = 25, latest = 60)

    val services = listOf(
        SgsService(
            sgs, sgsApi,
            listOf(selic, dollar, householdDebt, householdDebtService, creditBalance, creditToGdp, creditRate, grossDebt, netDebt),
            mapOf(
                "bcb-sgs-11" to 11, "bcb-sgs-1" to 1, "bcb-sgs-29037" to 29037, "bcb-sgs-29034" to 29034,
                "bcb-sgs-20539" to 20539, "bcb-sgs-20622" to 20622, "bcb-sgs-20714" to 20714, "bcb-sgs-13762" to 13762, "bcb-sgs-4513" to 4513,
            ),
            monthly = setOf(
                "bcb-sgs-29037", "bcb-sgs-29034", "bcb-sgs-20539", "bcb-sgs-20622", "bcb-sgs-20714", "bcb-sgs-13762", "bcb-sgs-4513",
            ),
        ),
        SidraService(
            listOf(
                SidraTable(
                    1737, sidra1737, sidra1737Api, listOf(ipca, ipcaMonthly, ipcaYearToDate),
                    mapOf(
                        "ibge-sidra-1737-2265" to SidraVariable(2265, "%"),
                        "ibge-sidra-1737-63" to SidraVariable(63, "%"),
                        "ibge-sidra-1737-69" to SidraVariable(69, "%"),
                    ),
                ),
            ),
        ),
    )
    val datasets = listOf(sgs, sidra1737)
}
