package observatorio.connectors

import java.net.URLDecoder
import java.time.Instant
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import observatorio.knowledge.Retrieval
import observatorio.knowledge.Severity
import observatorio.source.Artifact
import observatorio.source.NeedReason
import observatorio.source.SourceRequest
import observatorio.source.SourceService
import observatorio.source.SourceServiceContract
import observatorio.source.SyncNeed

private fun service(distribution: String) = Portfolio().services.filterIsInstance<BcbFocusService>()
    .single { it.datasets.single().distributions.single().distribution.id == distribution }

private fun need(distribution: String, series: List<String>, from: String, to: String = "2026-12-31") =
    SyncNeed("bcb-focus", distribution, series, LocalDate.parse(from), LocalDate.parse(to), setOf(NeedReason.REQUESTED))

private fun table(vararg rows: String) =
    """{"@odata.context":"x${'$'}metadata#ExpectativasMercadoAnuais","value":[${rows.joinToString(",")}]}""".toByteArray()

private fun row(day: String, year: String, median: String, deviation: String, detail: String = "null", basis: Int = 0) =
    """{"Indicador":"IPCA","IndicadorDetalhe":$detail,"Data":"$day","DataReferencia":"$year","Mediana":$median,"DesvioPadrao":$deviation,"baseCalculo":$basis}"""

private val AT: Instant = Instant.parse("2026-12-31T12:00:00Z")

private fun read(service: SourceService, bytes: ByteArray) =
    service.interpret(listOf(Artifact(Retrieval("r", "bcb-focus", "bcb-focus-ipca", AT, "https://olinda.bcb.gov.br/x", "h"), bytes)))

/** Rows of the answers of 2026-12-31. */
class BcbFocusServiceTest : SourceServiceContract() {
    override val service: SourceService = service("bcb-focus-ipca")
    override val need = need("bcb-focus-ipca", listOf("bcb-focus-ipca-2026", "bcb-focus-ipca-stddev-2026"), "2022-01-20")
    override val retrievedAt: Instant = AT

    override fun answer(request: SourceRequest) = table(
        row("2022-01-11", "2026", "3.0000", "0.2600"),
        row("2026-12-24", "2026", "5.2133", "0.0966"),
        row("2026-12-24", "2027", "5.3818", "0.4514"),
    )

    private fun url(from: String) =
        URLDecoder.decode(service.plan(need(need.distributionId, need.seriesIds, from)).single().requests.single().uri.toString(), "UTF-8")

    @Test
    fun `asks from where the live years begin, or for the whole survey`() {
        assertContains(url("2022-01-20"), "Indicador eq 'IPCA' and baseCalculo eq 0 and Data ge '2021-11-01' and Data le '2026-12-31'")
        assertContains(url("2026-12-01"), "Data ge '2021-11-01'")
        assertContains(url("2006-01-20"), "Data ge '1999-01-01'")
        val trade = service("bcb-focus-trade-balance").plan(need("bcb-focus-trade-balance", listOf("bcb-focus-trade-balance-2026"), "2022-01-15")).single()
        val asked = trade.requests.single().uri.toString()
        assertContains(asked, "Indicador%20eq%20'Balan%C3%A7a%20comercial'%20and%20baseCalculo%20eq%200%20and%20IndicadorDetalhe%20eq%20'Saldo'")
        assertContains(asked, "&\$select=Indicador,IndicadorDetalhe,Data,DataReferencia,Mediana,baseCalculo")
    }

    @Test
    fun `a survey day is an observed day, with the target year in the series`() {
        val result = service.interpret(fetch(service.plan(need).single()))
        assertEquals(emptyList(), result.problems)
        val latest = result.candidates.filter { it.period.start == LocalDate.parse("2026-12-24") }.associate { it.seriesId to it.value!!.toPlainString() }
        assertEquals(
            mapOf("bcb-focus-ipca-2026" to "5.2133", "bcb-focus-ipca-stddev-2026" to "0.0966", "bcb-focus-ipca-2027" to "5.3818", "bcb-focus-ipca-stddev-2027" to "0.4514"),
            latest,
        )
        assertEquals("/value/0/Mediana", result.candidates.first { it.seriesId == "bcb-focus-ipca-2026" }.evidence.single().locator)
        val cover = result.covers.single { it.seriesId == "bcb-focus-ipca-2026" }
        assertEquals("2022-01-11" to "2026-12-24", "${cover.from}" to "${cover.to}")
    }

    @Test
    fun `a day given twice differently has no value, and alike is read once`() {
        val result = read(
            service,
            table(
                row("2026-12-23", "2026", "5.2", "0.1"), row("2026-12-23", "2026", "5.3", "0.1"),
                row("2026-12-24", "2026", "5.2133", "0.0966"), row("2026-12-24", "2026", "5.2133", "0.0966"),
            ),
        )
        assertEquals(setOf("bcb-focus-ipca-2026", "bcb-focus-ipca-stddev-2026"), result.problems.map { it.seriesId }.toSet())
        assertEquals(listOf(LocalDate.parse("2026-12-23")), result.problems.map { it.periodStart }.distinct())
        assertEquals(listOf("5.2133", "0.0966"), result.candidates.map { it.value!!.toPlainString() })
    }

    @Test
    fun `refuses a detail it did not ask for`() {
        val result = read(service, table(row("2026-12-24", "2026", "5.2", "0.1", detail = "\"Livres\"")))
        assertEquals(listOf("bcb-focus.detail", "bcb-focus.detail"), result.problems.map { it.ruleId })
        assertEquals(0, result.candidates.size)
    }

    @Test
    fun `leaves out early years, warns of a year not declared, and refuses another basis or shape`() {
        val result = read(service, table(row("2009-01-05", "2009", "4.5", "0.1"), row("2026-12-24", "2032", "3.5", "0.1")))
        assertEquals(Severity.WARNING, result.problems.single().severity)
        assertContains(result.problems.single().message, "2032")
        assertEquals(0, result.candidates.size)
        listOf(
            table(row("2026-12-24", "2026", "5.2", "0.1", basis = 1)),
            table("""{"Indicador":"IPCA","Data":"2026-12-24"}"""),
            """{"value":[],"@odata.nextLink":"x"}""".toByteArray(),
            "<html>".toByteArray(),
        ).forEach {
            val refused = read(service, it)
            assertEquals(Triple(0, 0, 1), Triple(refused.candidates.size, refused.covers.size, refused.problems.size))
        }
    }

    @Test
    fun `tells the smoothed 12 months from the other`() {
        val twelve = service("bcb-focus-ipca-12m")
        fun row(smoothed: String, median: String) = """{"Indicador":"IPCA","Data":"2001-12-03","Suavizada":"$smoothed","Mediana":$median,"baseCalculo":0}"""
        val result = read(twelve, table(row("S", "5.2000"), row("N", "5.3000")))
        assertEquals(
            mapOf("bcb-focus-ipca-12m-smoothed" to "5.2000", "bcb-focus-ipca-12m" to "5.3000"),
            result.candidates.associate { it.seriesId to it.value!!.toPlainString() },
        )
    }

    @Test
    fun `declares each series once, and keeps target years gone by out of the nightly run`() {
        val part = bcbFocus()
        assertEquals(290, part.series.size)
        assertEquals(13, part.services.size)
        assertEquals(16 * 8 + 5 + 16 * 3 + 9, part.seriesOnRequest.size)
    }
}
