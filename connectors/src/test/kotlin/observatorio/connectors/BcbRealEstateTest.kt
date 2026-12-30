package observatorio.connectors

import java.time.Instant
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import observatorio.knowledge.Retrieval
import observatorio.knowledge.Severity
import observatorio.source.Artifact
import observatorio.source.NeedReason
import observatorio.source.SourceRequest
import observatorio.source.SourceService
import observatorio.source.SourceServiceContract
import observatorio.source.SyncNeed

private const val RATE = "credito_contratacao_taxa_pf_sfh_br"
private const val RATE_ID = "bcb-real-estate-credito-contratacao-taxa-pf-sfh"

private fun row(info: String, date: String, value: String?) = """{"Data":"$date","Info":"$info","Valor":$value}"""

private fun table(vararg rows: String) =
    """{"@odata.context":"x${'$'}metadata#mercadoimobiliario","value":[${rows.joinToString(",")}]}""".toByteArray()

/** Synthetic rows in the shape the service answered with on 2026-12-30. */
class BcbRealEstateServiceTest : SourceServiceContract() {
    override val service: SourceService = Portfolio().services.filterIsInstance<BcbRealEstateService>().single()
    override val need = SyncNeed("bcb-real-estate", "bcb-real-estate-odata", listOf(RATE_ID), LocalDate.parse("2014-04-01"), LocalDate.parse("2026-12-30"), setOf(NeedReason.REQUESTED))
    override val retrievedAt: Instant = Instant.parse("2026-12-30T04:00:00Z")

    override fun answer(request: SourceRequest) = table(
        row(RATE, "2026-09-30", "13.910000000000000142108547152020037174224853515625"),
        row(RATE, "2014-04-30", "8.970000000000000"),
        row("indices_mvg_r_br", "2026-09-30", "290000"),
        row("contabil_financiamento_residencial_br", "2024-12-31", "60014995886582.8125"),
    )

    private fun read(vararg rows: String) = service.interpret(
        listOf(Artifact(Retrieval("r", "bcb-real-estate", "bcb-real-estate-odata", retrievedAt, "https://olinda.bcb.gov.br/x", "h"), table(*rows))),
    )

    @Test
    fun `asks for the whole national table once`() {
        val group = service.plan(need).single()
        assertEquals(REAL_ESTATE_SERIES.map { it.id }, group.seriesIds)
        assertEquals(
            "https://olinda.bcb.gov.br/olinda/servico/MercadoImobiliario/versao/v1/odata/mercadoimobiliario?\$format=json&\$filter=endswith(Info,'_br')",
            group.requests.single().uri.toString(),
        )
    }

    @Test
    fun `knows each of the 167 national codes once`() {
        assertEquals(39, REAL_ESTATE_SERIES.map { it.info }.distinct().size)
        assertEquals(128, REAL_ESTATE_UNREAD.size)
    }

    @Test
    fun `reads values exactly, by month, and says where, ignoring codes it does not read`() {
        val result = service.interpret(fetch(service.plan(need).single()))
        assertEquals(emptyList(), result.problems)
        val rates = result.candidates.filter { it.seriesId == RATE_ID }
        assertEquals(listOf("13.910000000000000142108547152020037174224853515625", "8.970000000000000"), rates.map { it.value!!.toPlainString() })
        assertEquals("2026-09-01" to "2026-09-30", rates.first().period.let { "${it.start}" to "${it.end}" })
        assertEquals(listOf("/value/0/Valor", "/value/1/Valor"), rates.map { it.evidence.single().locator })
        assertEquals("290000", result.candidates.single { it.seriesId == "bcb-real-estate-indices-mvg-r" }.value!!.toPlainString())
        assertEquals(3, result.candidates.size)
        val cover = result.covers.single { it.seriesId == RATE_ID }
        assertEquals("2014-04-01" to "2026-09-01", "${cover.from}" to "${cover.to}")
        assertEquals(2, result.covers.size)
    }

    @Test
    fun `warns once of a national series it does not know`() {
        val result = read(row("novo_br", "2026-08-31", "1"), row("novo_br", "2026-09-30", "2"), row(RATE, "2026-09-30", "13.91"))
        val problem = result.problems.single()
        assertEquals(Severity.WARNING, problem.severity)
        assertEquals(true, "novo_br" in problem.message)
        assertEquals(1, result.candidates.size)
    }

    @Test
    fun `a month given twice has no value`() {
        val result = read(row(RATE, "2026-09-30", "13.91"), row(RATE, "2026-09-30", "14"), row(RATE, "2026-08-31", "13"))
        val problem = result.problems.single()
        assertEquals(Triple(Severity.ERROR, RATE_ID, LocalDate.parse("2026-09-01")), Triple(problem.severity, problem.seriesId, problem.periodStart))
        assertEquals(listOf("2026-08-01"), result.candidates.map { "${it.period.start}" })
    }

    @Test
    fun `refuses a date that is not the end of a month`() {
        listOf("2026-09-01", "2026-09-29", "30/09/2026", "2026-09").forEach { date ->
            val result = read(row(RATE, date, "13.91"))
            assertEquals(listOf("bcb-real-estate.date" to Severity.ERROR), result.problems.map { it.ruleId to it.severity })
            assertEquals(0, result.candidates.size + result.covers.size)
        }
    }

    @Test
    fun `null or empty is no value, other text an error`() {
        val result = read(row(RATE, "2026-07-31", "null"), row(RATE, "2026-08-31", "\"\""), row(RATE, "2026-09-30", "\"13,91\""))
        assertEquals(listOf("bcb-real-estate.value" to LocalDate.parse("2026-09-01")), result.problems.map { it.ruleId to it.periodStart })
        assertEquals(0, result.candidates.size)
    }

    @Test
    fun `trusts nothing in an answer of another shape`() {
        listOf(
            read(),
            read("""{"Data":"2026-09-30","Info":"$RATE"}"""),
            read(row("credito_contratacao_taxa_pf_sfh_sp", "2026-09-30", "1")),
        ).forEach {
            assertEquals(listOf("bcb-real-estate.layout"), it.problems.map { problem -> problem.ruleId })
            assertEquals(0, it.candidates.size + it.covers.size)
        }
    }
}
