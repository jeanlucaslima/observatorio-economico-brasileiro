package observatorio.connectors

import java.time.Instant
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import observatorio.knowledge.Dimension
import observatorio.knowledge.GeographyScheme
import observatorio.source.NeedReason
import observatorio.source.SourceRequest
import observatorio.source.SourceService
import observatorio.source.SourceServiceContract
import observatorio.source.SyncNeed

private const val API = "https://apidatalake.tesouro.gov.br/ords/siconfi/tt"

/**
 * The recorded answers are the API's of 2026-12-30, cut down to the accounts that are read and, in the personnel annex, its four
 * tables, with `count` set to match, `offset` 0 and without `links`. The rows are as served.
 */
private fun recorded(name: String) = checkNotNull(SiconfiUnionDcaServiceTest::class.java.getResource("/recorded/siconfi-$name.json")) { name }.readText()

private fun need(dataset: String, year: Int, vararg series: String) =
    SyncNeed(dataset, "$dataset-api", series.toList(), LocalDate.of(year, 1, 1), LocalDate.of(year, 12, 31), setOf(NeedReason.REQUESTED))

class SiconfiUnionDcaServiceTest : SourceServiceContract() {
    override val service: SourceService = Portfolio().services.filterIsInstance<SiconfiUnionDcaService>().single()
    override val need = need("stn-siconfi-dca-union", 2024, "stn-siconfi-dca-revenue-contributions-union")
    override val retrievedAt: Instant = Instant.parse("2026-12-30T05:00:00Z")
    private var text = recorded("dca-union-2024")

    override fun answer(request: SourceRequest) = text.toByteArray()

    private fun values(year: Int): Map<String, String> {
        text = recorded("dca-union-$year")
        val group = service.plan(need("stn-siconfi-dca-union", year, "stn-siconfi-dca-revenue-total-union")).single()
        assertEquals("$API/dca?an_exercicio=$year&id_ente=1", group.requests.single().uri.toString())
        val result = service.interpret(fetch(group))
        assertEquals(emptyList(), result.problems)
        assertEquals(group.seriesIds.toSet(), result.candidates.map { it.seriesId }.toSet())
        return result.candidates.associate { it.seriesId.removePrefix("stn-siconfi-dca-").removeSuffix("-union") to it.value!!.toPlainString() }
    }

    @Test
    fun `reads the Union's gross revenue and committed expenditure under each classification`() {
        val first = values(2013)
        assertEquals(
            listOf("1232773606962.1", "398154602886.26", "635640172749.25"),
            listOf("revenue-current", "revenue-taxes-2013-2015", "revenue-contributions-2013-2015").map { first[it] },
        )
        assertEquals("447872742621", values(2015)["revenue-taxes-2013-2015"])
        val new = values(2024)
        assertEquals(
            listOf("4982554274527.41", "1408456527958.06", "4898389927114.94", "391116994072.84", "352050818891.49", "68629730678.66"),
            listOf("revenue-total", "revenue-contributions", "expenditure-total", "expenditure-personnel", "expenditure-interest", "expenditure-investment")
                .map { new[it] },
        )
    }

    @Test
    fun `lists the Union as the federal government of Brazil, on request`() {
        val portfolio = Portfolio()
        val series = portfolio.series.filter { it.datasetId == "stn-siconfi-dca-union" || it.datasetId == "stn-siconfi-rgf-union" }
        assertEquals(17 + 6, series.size)
        series.forEach {
            assertEquals(
                listOf(
                    Dimension.geography(GeographyScheme.COUNTRY, "BR", "Brasil"),
                    Dimension("institutional-sector", "observatorio-sector", "federal-government", "Governo Federal"),
                ),
                it.dimensions,
            )
        }
        assertEquals(series.map { it.id }.toSet(), portfolio.onRequest.intersect(series.map { it.id }.toSet()))
        val all = service.datasets.single().series.map { it.seriesId }.toTypedArray()
        val asked = service.plan(SyncNeed("stn-siconfi-dca-union", "stn-siconfi-dca-union-api", all.toList(), LocalDate.of(2013, 1, 1), LocalDate.of(2025, 12, 31), setOf(NeedReason.REQUESTED)))
        assertEquals(13, asked.flatMap { it.requests }.map { it.uri }.distinct().size)
    }
}

class SiconfiUnionRgfServiceTest : SourceServiceContract() {
    override val service: SourceService = Portfolio().services.filterIsInstance<SiconfiUnionRgfService>().single()
    override val need = need("stn-siconfi-rgf-union", 2024, "stn-siconfi-rgf-debt-consolidated-net-union")
    override val retrievedAt: Instant = Instant.parse("2026-12-30T05:00:00Z")
    private var text = recorded("rgf-union-2024")

    override fun answer(request: SourceRequest) = text.toByteArray()

    private fun read(year: Int) = service.interpret(fetch(service.plan(need("stn-siconfi-rgf-union", year, "stn-siconfi-rgf-debt-consolidated-union")).single()))

    private fun values(year: Int): Map<String, String> {
        text = recorded("rgf-union-$year")
        val result = read(year)
        assertEquals(emptyList(), result.problems)
        return result.candidates.associate { it.seriesId.removePrefix("stn-siconfi-rgf-").removeSuffix("-union") to it.value!!.toPlainString() }
    }

    @Test
    fun `reads the federal executive's own table of personnel, and not those of the DF, Amapa and Roraima`() {
        val new = values(2024)
        assertEquals(
            listOf("9967635161219.81", "7109710779871.49", "1430035654401.57", "497.17", "260083853782.39", "18.187229"),
            listOf("debt-consolidated", "debt-consolidated-net", "net-current-revenue", "debt-consolidated-net-ratio", "personnel-executive", "personnel-executive-ratio")
                .map { new[it] },
        )
        assertEquals("205594722094.29", values(2017)["personnel-executive"])
        // In 2016 the four tables have no label: personnel is not asked of that year.
        assertEquals(null, values(2016)["personnel-executive"])
        assertEquals("353.18", values(2016)["debt-consolidated-net-ratio"])
        assertEquals(
            "$API/rgf?an_exercicio=2024&in_periodicidade=Q&nr_periodo=3&co_tipo_demonstrativo=RGF&co_poder=E&id_ente=1",
            service.plan(need).single().requests.single().uri.toString(),
        )
    }

    @Test
    fun `refuses another sphere of government`() {
        text = recorded("rgf-union-2024").replaceFirst("\"esfera\":\"U\"", "\"esfera\":\"E\"")
        assertEquals("stn-siconfi-rgf-union.layout", read(2024).problems.single().ruleId)
    }
}
