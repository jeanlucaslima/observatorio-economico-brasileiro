package observatorio.connectors

import java.time.Duration
import java.time.LocalDate
import observatorio.knowledge.Dataset
import observatorio.knowledge.Distribution
import observatorio.knowledge.Frequency
import observatorio.knowledge.Indicator
import observatorio.knowledge.KNOWLEDGE_ZONE
import observatorio.knowledge.Series
import observatorio.knowledge.Transformation
import observatorio.source.AfterPeriodEnds
import observatorio.source.EveryMonths
import observatorio.source.HistoricalCoverage
import observatorio.source.RevisionPolicy
import observatorio.source.RevisionScope
import observatorio.source.SeriesDescriptor

/** IBGE's tables, read through the SIDRA API. Each table is a dataset. */
internal fun ibgeSidra(url: String): PortfolioPart {
    val sidra1737 = Dataset("ibge-sidra-1737", "SIDRA 1737", "IPCA: série histórica", "ibge", "https://sidra.ibge.gov.br/tabela/1737")
    val sidra1737Api = Distribution("ibge-sidra-1737-api", sidra1737.id, "SIDRA API", url)
    // The delays and revision habits are our estimates. IBGE does not document them.
    val ipca = SeriesDescriptor(
        "ibge-sidra-1737-2265", sidra1737Api.id, EveryMonths.MONTHLY, AfterPeriodEnds(Duration.ofDays(5), Duration.ofDays(15), KNOWLEDGE_ZONE),
        HistoricalCoverage(LocalDate.of(1979, 12, 1)), RevisionPolicy(RevisionScope.Latest(13), Duration.ofDays(30)), Duration.ofHours(6),
    )
    // The monthly and year-to-date IPCA variations live in the same table as the 12-month one and behave the same way.
    val ipcaMonthly = ipca.copy(seriesId = "ibge-sidra-1737-63")
    val ipcaYearToDate = ipca.copy(seriesId = "ibge-sidra-1737-69")
    return PortfolioPart(
        sources = listOf(IBGE),
        datasets = listOf(sidra1737),
        distributions = listOf(sidra1737Api),
        indicators = listOf(Indicator("ipca", "IPCA", "Índice Nacional de Preços ao Consumidor Amplo", "ibge", "Consumer price inflation")),
        series = listOf(
            Series("ibge-sidra-1737-2265", "2265", "IPCA, 12-month change", "ipca", sidra1737.id, Frequency.MONTHLY, Transformation.CHANGE_OVER_12_MONTHS, Units.percent, BRAZIL),
            Series("ibge-sidra-1737-63", "63", "IPCA, monthly change", "ipca", sidra1737.id, Frequency.MONTHLY, Transformation.CHANGE_ON_PREVIOUS_PERIOD, Units.percent, BRAZIL),
            Series("ibge-sidra-1737-69", "69", "IPCA, year-to-date change", "ipca", sidra1737.id, Frequency.MONTHLY, Transformation.CHANGE_YEAR_TO_DATE, Units.percent, BRAZIL),
        ),
        services = listOf(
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
        ),
    )
}
