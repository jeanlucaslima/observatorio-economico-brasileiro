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
    // BCB's household series are monthly, dated the first of each month, released with roughly two months' delay
    // and revised for a while afterwards. The delays and lookback below are estimates, as elsewhere.
    private val householdDebt = SeriesDescriptor(
        "bcb-sgs-29037", sgsApi.id, EveryMonths.MONTHLY, AfterPeriodEnds(Duration.ofDays(50), Duration.ofDays(95), KNOWLEDGE_ZONE),
        HistoricalCoverage(LocalDate.of(2005, 1, 1)), RevisionPolicy(RevisionScope.Latest(6), Duration.ofDays(30)), Duration.ofHours(6),
    )
    private val householdDebtService = householdDebt.copy(seriesId = "bcb-sgs-29034", coverage = HistoricalCoverage(LocalDate.of(2005, 3, 1)))

    val services = listOf(
        SgsService(
            sgs, sgsApi, listOf(selic, dollar, householdDebt, householdDebtService),
            mapOf("bcb-sgs-11" to 11, "bcb-sgs-1" to 1, "bcb-sgs-29037" to 29037, "bcb-sgs-29034" to 29034),
            monthly = setOf("bcb-sgs-29037", "bcb-sgs-29034"),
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
