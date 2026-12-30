package observatorio.memory

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import observatorio.knowledge.Dataset
import observatorio.knowledge.Dimension
import observatorio.knowledge.Distribution
import observatorio.knowledge.Evidence
import observatorio.knowledge.EvidenceClaim
import observatorio.knowledge.Frequency
import observatorio.knowledge.GeographyScheme
import observatorio.knowledge.Indicator
import observatorio.knowledge.MeasurementUnit
import observatorio.knowledge.RecordedRevision
import observatorio.knowledge.ReferencePeriod
import observatorio.knowledge.Retrieval
import observatorio.knowledge.Series
import observatorio.knowledge.Source
import observatorio.knowledge.Transformation
import observatorio.knowledge.ValueKind
import observatorio.knowledge.knowledgeDate

/**
 * Real Selic and IPCA values captured once from BCB and IBGE on 2026-12-29, December 2025 onwards.
 *
 * Neither source states when a value was first published, so all of it is known only from that day.
 *
 * This is a fixture: the original responses were not kept, so its evidence cannot be verified again.
 */
object SampleKnowledge {
    private val retrievedAt = Instant.parse("2026-12-29T23:39:44Z")
    private val brazil = listOf(Dimension.geography(GeographyScheme.COUNTRY, "BR", "Brasil"))
    private val percent = MeasurementUnit("percent", "Percent", "%")

    val data: KnowledgeData by lazy {
        KnowledgeData(
            sources = listOf(
                Source("bcb", "BCB", "Banco Central do Brasil", "https://www.bcb.gov.br"),
                Source("ibge", "IBGE", "Instituto Brasileiro de Geografia e Estatística", "https://www.ibge.gov.br"),
            ),
            datasets = listOf(
                Dataset("bcb-sgs", "SGS", "Sistema Gerenciador de Séries Temporais", publisherId = "bcb"),
                Dataset(
                    "ibge-sidra-1737", "SIDRA 1737", "IPCA: série histórica",
                    publisherId = "ibge",
                    url = "https://sidra.ibge.gov.br/tabela/1737",
                ),
            ),
            distributions = listOf(
                Distribution("bcb-sgs-api", "bcb-sgs", "SGS API", "https://api.bcb.gov.br/dados/serie"),
                Distribution("ibge-apisidra", "ibge-sidra-1737", "SIDRA API", "https://apisidra.ibge.gov.br"),
                Distribution(
                    "ibge-servicodados", "ibge-sidra-1737", "IBGE data service",
                    "https://servicodados.ibge.gov.br/api/v3/agregados",
                ),
            ),
            indicators = listOf(
                Indicator("ipca", "IPCA", "Índice Nacional de Preços ao Consumidor Amplo", "ibge", "Consumer price inflation"),
                Indicator("selic-target", "SELIC_TARGET", "Meta Selic", "bcb", "Policy interest rate set by Copom"),
                Indicator("selic-effective", "SELIC_EFFECTIVE", "Taxa Selic efetiva", "bcb", "Effective overnight interest rate"),
            ),
            series = listOf(
                Series(
                    "bcb-sgs-432", "432", "Selic target", "selic-target", "bcb-sgs", Frequency.DAILY,
                    Transformation.NONE, MeasurementUnit("percent-per-year", "Percent per year", "% a.a."), brazil,
                ),
                Series(
                    "bcb-sgs-11", "11", "Effective Selic", "selic-effective", "bcb-sgs", Frequency.BUSINESS_DAILY,
                    Transformation.NONE, MeasurementUnit("percent-per-day", "Percent per business day", "% a.d."), brazil,
                ),
                ipca("63", "IPCA, monthly change", Transformation.CHANGE_ON_PREVIOUS_PERIOD, percent),
                ipca("2265", "IPCA, 12-month change", Transformation.CHANGE_OVER_12_MONTHS, percent),
                ipca(
                    "2266", "IPCA, index level", Transformation.NONE,
                    MeasurementUnit("index-1993-12", "Index, December 1993 = 100", "index"),
                ),
            ),
            retrievals = listOf(
                Retrieval(
                    "sample-bcb-sgs-11", "bcb-sgs", "bcb-sgs-api", retrievedAt,
                    "https://api.bcb.gov.br/dados/serie/bcdata.sgs.11/dados?formato=json&dataInicial=01/12/2025&dataFinal=29/12/2026",
                    "fc8fe5161df2fc515afb9c85510d8f162b913e82af13d9f8b6fa7df2d056342d",
                ),
                Retrieval(
                    "sample-bcb-sgs-432", "bcb-sgs", "bcb-sgs-api", retrievedAt,
                    "https://api.bcb.gov.br/dados/serie/bcdata.sgs.432/dados?formato=json&dataInicial=01/12/2025&dataFinal=31/01/2027",
                    "7b882c457efcb26fe44a36d39cb0e3fa51cb8ee301e4e9d583a29bf7b21f4f38",
                ),
                Retrieval(
                    "sample-ibge-sidra-1737", "ibge-sidra-1737", "ibge-apisidra", retrievedAt,
                    "https://apisidra.ibge.gov.br/values/t/1737/n1/all/v/63,2265,2266/p/last%2013",
                    "72653d8e5c5a0ea5b472414b6db3a02ddb827321471e996f722cfee0c8831851",
                ),
                Retrieval(
                    "sample-ibge-sidra-1737-periods", "ibge-sidra-1737", "ibge-servicodados",
                    Instant.parse("2026-12-29T23:34:14Z"),
                    "https://servicodados.ibge.gov.br/api/v3/agregados/1737/periodos",
                    "3877527545b9eb4ca486763a5191b814779bc8697a83176e358b27531af49dfd",
                ),
            ),
            revisions = selic("bcb-sgs-11") + selic("bcb-sgs-432") + ipcaRevisions(),
        )
    }

    private fun ipca(variable: String, title: String, transformation: Transformation, unit: MeasurementUnit) =
        Series(
            "ibge-sidra-1737-$variable", variable, title, "ipca", "ibge-sidra-1737",
            Frequency.MONTHLY, transformation, unit, brazil,
        )

    private fun selic(seriesId: String) = rows(seriesId).mapIndexed { index, (date, value) ->
        val day = LocalDate.parse(date)
        RecordedRevision(
            seriesId = seriesId,
            period = ReferencePeriod.day(day),
            value = BigDecimal(value),
            // BCB lists the target up to the next Copom decision, so later days are decided, not observed.
            kind = if (day > retrievedAt.knowledgeDate()) ValueKind.SCHEDULED else ValueKind.OBSERVED,
            evidence = listOf(Evidence("sample-$seriesId", EvidenceClaim.OBSERVATION_VALUE, "/$index/valor")),
        )
    }

    private fun ipcaRevisions() = rows("ibge-sidra-1737").map { row ->
        val (variable, month, value, modified, valueLocator) = row
        val modifiedLocator = row[5]
        RecordedRevision(
            seriesId = "ibge-sidra-1737-$variable",
            period = ReferencePeriod.month(YearMonth.parse(month)),
            value = BigDecimal(value),
            kind = ValueKind.OBSERVED,
            evidence = listOf(
                Evidence("sample-ibge-sidra-1737", EvidenceClaim.OBSERVATION_VALUE, valueLocator),
                Evidence(
                    "sample-ibge-sidra-1737-periods", EvidenceClaim.MODIFICATION_TIMING, modifiedLocator,
                    LocalDate.parse(modified),
                ),
            ),
        )
    }

    private fun rows(name: String): List<List<String>> =
        checkNotNull(javaClass.getResource("/sample/$name.csv")) { "Missing sample $name" }
            .readText().trim().lines().drop(1).map { it.split(",") }
}
