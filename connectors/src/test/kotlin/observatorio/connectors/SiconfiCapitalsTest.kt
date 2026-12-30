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
 * The recorded answers are the API's of 2026-12-30, cut down to the accounts that are read and their parents, with `count` set to
 * match and without `links`. The rows are as served.
 */
private fun recorded(name: String) = checkNotNull(SiconfiCapitalDcaServiceTest::class.java.getResource("/recorded/siconfi-$name.json")) { name }.readText()

private fun need(dataset: String, from: String, to: String, vararg series: String) =
    SyncNeed(dataset, "$dataset-api", series.toList(), LocalDate.parse(from), LocalDate.parse(to), setOf(NeedReason.REQUESTED))

class SiconfiCapitalDcaServiceTest : SourceServiceContract() {
    override val service: SourceService = Portfolio().services.filterIsInstance<SiconfiCapitalDcaService>().single()
    override val need = need("stn-siconfi-dca-capitals", "2024-01-01", "2024-12-31", "stn-siconfi-dca-revenue-iss-mun1302603")
    override val retrievedAt: Instant = Instant.parse("2026-12-30T05:00:00Z")
    private var text = recorded("dca-capital-mn-2024")

    override fun answer(request: SourceRequest) = text.toByteArray()

    private fun values(name: String, year: Int, capital: String): Map<String, String> {
        text = recorded("dca-capital-$name")
        val wanted = need("stn-siconfi-dca-capitals", "$year-01-01", "$year-12-31", "stn-siconfi-dca-revenue-total-mun$capital")
        val group = service.plan(wanted).single()
        assertEquals("$API/dca?an_exercicio=$year&id_ente=$capital", group.requests.single().uri.toString())
        val result = service.interpret(fetch(group))
        assertEquals(emptyList(), result.problems)
        assertEquals(group.seriesIds.toSet(), result.candidates.map { it.seriesId }.toSet())
        return result.candidates.associate { it.seriesId.removePrefix("stn-siconfi-dca-").removeSuffix("-mun$capital") to it.value!!.toPlainString() }
    }

    @Test
    fun `reads a capital's taxes and transfers under each classification`() {
        val old = values("mn-2014", 2014, "1302603")
        assertEquals(
            listOf("575511967.36", "364076224.19", "1211493719.12"),
            listOf("revenue-iss-2013-2017", "revenue-fpm-2013-2017", "revenue-icms-share-2013-2017").map { old[it] },
        )
        // From 2018 to 2021 the FPM is not stated whole, and its parts are not summed.
        val middle = values("poa-2018", 2018, "4314902")
        assertEquals(listOf("992876583.3", "253810468.97", null), listOf("revenue-iss", "revenue-fpm-monthly", "revenue-fpm").map { middle[it] })
        val new = values("mn-2024", 2024, "1302603")
        assertEquals(
            listOf("1423718112.17", "490357384.87", "112682229.81", "1190799894.04", "1079370751.97", "2426438256.93"),
            listOf("revenue-iss", "revenue-iptu", "revenue-itbi", "revenue-fpm", "revenue-fpm-monthly", "revenue-icms-share").map { new[it] },
        )
    }

    @Test
    fun `lists each capital by its municipality, apart from the states`() {
        val portfolio = Portfolio()
        val series = portfolio.series.filter { it.datasetId == "stn-siconfi-dca-capitals" || it.datasetId == "stn-siconfi-rgf-capitals" }
        assertEquals(26 * 26 + 26 * 10, series.size)
        assertEquals(26, series.map { it.dimensions.first() }.distinct().size)
        assertEquals(
            Dimension.geography(GeographyScheme.MUNICIPALITY, "3550308", "São Paulo"),
            series.single { it.id == "stn-siconfi-dca-revenue-iss-mun3550308" }.dimensions.first(),
        )
        assertEquals(series.map { it.id }.toSet(), portfolio.onRequest.intersect(series.map { it.id }.toSet()))
    }

    @Test
    fun `asks once per capital and year`() {
        val all = service.datasets.single().series.map { it.seriesId }.toTypedArray()
        val asked = service.plan(need("stn-siconfi-dca-capitals", "2013-01-01", "2025-12-31", *all)).flatMap { it.requests }.map { it.uri }
        assertEquals(26 * 13, asked.distinct().size)
        assertEquals(asked.distinct(), asked)
    }
}

class SiconfiCapitalRgfServiceTest : SourceServiceContract() {
    override val service: SourceService = Portfolio().services.filterIsInstance<SiconfiCapitalRgfService>().single()
    override val need = need("stn-siconfi-rgf-capitals", "2024-01-01", "2024-12-31", "stn-siconfi-rgf-debt-consolidated-net-mun1302603")
    override val retrievedAt: Instant = Instant.parse("2026-12-30T05:00:00Z")
    private var text = recorded("rgf-capital-mn-2024")

    override fun answer(request: SourceRequest) = text.toByteArray()

    private fun read(year: Int, capital: String) =
        service.interpret(fetch(service.plan(need("stn-siconfi-rgf-capitals", "$year-01-01", "$year-12-31", "stn-siconfi-rgf-debt-consolidated-mun$capital")).single()))

    @Test
    fun `reads the report of a mayor's office`() {
        val result = read(2024, "1302603")
        assertEquals(emptyList(), result.problems)
        val values = result.candidates.associate { it.seriesId.removePrefix("stn-siconfi-rgf-").removeSuffix("-mun1302603") to it.value!!.toPlainString() }
        assertEquals(
            listOf("3065950098.74", "33.47", "3169707448.09", "34.96"),
            listOf("debt-consolidated-net", "debt-consolidated-net-ratio", "personnel-executive", "personnel-executive-ratio").map { values[it] },
        )
        assertEquals(
            "$API/rgf?an_exercicio=2024&in_periodicidade=Q&nr_periodo=3&co_tipo_demonstrativo=RGF&co_esfera=M&co_poder=E&id_ente=1302603",
            service.plan(need).single().requests.single().uri.toString(),
        )
    }

    @Test
    fun `reports what a capital did not fill in, and refuses another level of government`() {
        text = recorded("rgf-capital-boavista-2017")
        assertEquals(
            listOf("debt-consolidated-net", "debt-consolidated-net-ratio-2015-2019").map { "stn-siconfi-rgf-$it-mun1400100" },
            read(2017, "1400100").problems.map { it.seriesId },
        )
        text = recorded("rgf-capital-mn-2024").replaceFirst("\"esfera\":\"M\"", "\"esfera\":\"E\"")
        assertEquals("stn-siconfi-rgf-capitals.layout", read(2024, "1302603").problems.single().ruleId)
    }
}
