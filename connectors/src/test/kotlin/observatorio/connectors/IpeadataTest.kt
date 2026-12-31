package observatorio.connectors

import java.time.Instant
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import observatorio.knowledge.Retrieval
import observatorio.knowledge.Severity
import observatorio.source.Artifact
import observatorio.source.Interpretation
import observatorio.source.NeedReason
import observatorio.source.SourceRequest
import observatorio.source.SourceService
import observatorio.source.SourceServiceContract
import observatorio.source.SyncNeed

private const val CODE = "GAC12_INDFBCF12"
private const val ID = "ipea-gac12-indfbcf12"
private const val API = "https://www.ipeadata.gov.br/api/odata4"

private fun recorded(name: String) = checkNotNull(IpeadataServiceTest::class.java.getResource("/recorded/$name")) { name }.readBytes()

/** Synthetic rows and metadata, in the shape the service answered with on 2026-12-30. */
private fun value(date: String, value: String, code: String = CODE, level: String = "", territory: String = "", offset: String = "-03:00") =
    """{"SERCODIGO":"$code","VALDATA":"${date}T00:00:00$offset","VALVALOR":$value,"NIVNOME":"$level","TERCODIGO":"$territory"}"""

/** Recorded answers of 2026-12-30, the values trimmed to four rows. */
class IpeadataServiceTest : SourceServiceContract() {
    override val service: SourceService = Portfolio().services.filterIsInstance<IpeadataService>().single()
    override val need = SyncNeed("ipea-ipeadata", "ipeadata-odata", listOf(ID), LocalDate.parse("1996-01-01"), LocalDate.parse("2026-12-30"), setOf(NeedReason.REQUESTED))
    override val retrievedAt: Instant = Instant.parse("2026-12-30T08:30:00Z")

    private val metadata = recorded("ipeadata-metadata-gac12-indfbcf12.json").decodeToString()

    override fun answer(request: SourceRequest) =
        recorded(if ("Metadados" in request.uri.toString()) "ipeadata-metadata-gac12-indfbcf12.json" else "ipeadata-values-gac12-indfbcf12.json")

    private fun read(vararg rows: String, about: String = metadata, code: String = CODE): Interpretation {
        fun artifact(id: String, uri: String, text: String) =
            Artifact(Retrieval(id, "ipea-ipeadata", "ipeadata-odata", retrievedAt, uri, "h"), text.toByteArray())
        return service.interpret(
            listOf(
                artifact("m", "$API/Metadados('$code')", about),
                artifact("v", "$API/ValoresSerie(SERCODIGO='$code')", """{"value":[${rows.joinToString(",")}]}"""),
            ),
        )
    }

    private fun refused(rule: String, result: Interpretation) {
        assertEquals(listOf(rule), result.problems.map { it.ruleId })
        assertEquals(0, result.candidates.size + result.covers.size)
    }

    @Test
    fun `asks for the metadata and the values of each series`() {
        assertEquals(
            listOf("$API/Metadados('$CODE')", "$API/ValoresSerie(SERCODIGO='$CODE')"),
            service.plan(need).single().requests.map { it.uri.toString() },
        )
    }

    @Test
    fun `reads recorded values exactly, by month, in winter and summer time`() {
        val result = service.interpret(fetch(service.plan(need).single()))
        assertEquals(emptyList(), result.problems)
        assertEquals(listOf("89.664300266389", "97.8551972521267", "188.384370636167", "180.685441610903"), result.candidates.map { it.value!!.toPlainString() })
        assertEquals(listOf("1996-01-01", "1996-03-01", "2026-08-01", "2026-09-01"), result.candidates.map { "${it.period.start}" })
        assertEquals("2026-09-30", "${result.candidates.last().period.end}")
        assertEquals("/value/0/VALVALOR", result.candidates.first().evidence.single().locator)
        val cover = result.covers.single()
        assertEquals("1996-01-01" to "2026-09-01", "${cover.from}" to "${cover.to}")
    }

    @Test
    fun `refuses metadata that is not what the series is read as`() {
        listOf(
            "\"SERCODIGO\":\"$CODE\"" to "\"SERCODIGO\":\"OTHER\"",
            "\"FNTSIGLA\":\"IPEA\"" to "\"FNTSIGLA\":\"IBGE\"",
            "\"PERNOME\":\"Mensal\"" to "\"PERNOME\":\"Trimestral\"",
            "\"UNINOME\":\"-\"" to "\"UNINOME\":\"(%)\"",
            "\"MULNOME\":null" to "\"MULNOME\":\"mil\"",
            "1995 = 100" to "2022 = 100",
        ).forEach { (from, to) ->
            assertEquals(true, from in metadata, from)
            refused("ipeadata.metadata", read(value("2026-09-01", "1"), about = metadata.replace(from, to)))
        }
    }

    @Test
    fun `reads the Novo CAGED as the Ministry's, republished, and tells late declarations from season`() {
        val code = "CAGED12_SALDONAJU12"
        fun about(source: String) = """{"value":[{"SERCODIGO":"$code","FNTSIGLA":"$source","PERNOME":"Mensal","UNINOME":"Pessoa",
            "MULNOME":null,"SERSTATUS":"A","SERNOME":"Empregados - saldo - com ajuste - novo Caged"}]}"""
        val row = value("2026-09-01", "123802.0", code = code)
        val result = read(row, about = about("Min. Economia/SEPRT/Novo Caged"), code = code)
        assertEquals(emptyList(), result.problems)
        assertEquals("123802.0", result.candidates.single().value!!.toPlainString())
        refused("ipeadata.metadata", read(row, about = about("IPEA"), code = code))

        val portfolio = Portfolio()
        val series = portfolio.series.single { it.id == "ipea-caged12-saldonaju12" }
        assertEquals("ipea-ipeadata", series.datasetId)
        assertEquals("mte", portfolio.indicators.single { it.id == series.indicatorId }.producerId)
        assertEquals(listOf("BR", "with-late", "unadjusted"), series.dimensions.map { it.code })
    }

    @Test
    fun `warns of a series no longer active, and still reads it`() {
        val result = read(value("2026-09-01", "1"), about = metadata.replace("\"SERSTATUS\":\"A\"", "\"SERSTATUS\":\"I\""))
        assertEquals(listOf("ipeadata.inactive" to Severity.WARNING), result.problems.map { it.ruleId to it.severity })
        assertEquals(1, result.candidates.size)
    }

    @Test
    fun `refuses values of another series, of a territory, or of another periodicity`() {
        refused("ipeadata.layout", read(value("2026-09-01", "1", code = "OTHER")))
        refused("ipeadata.territory", read(value("2026-09-01", "1", level = "Estados", territory = "35")))
        refused("ipeadata.date", read(value("2026-09-02", "1")))
        refused("ipeadata.date", read(value("2026-09-01", "1", offset = "+00:00")))
        val gini = """{"value":[{"SERCODIGO":"PNADS_GINI","FNTSIGLA":"IPEA","PERNOME":"Anual","UNINOME":"-","MULNOME":null,"SERSTATUS":"A",
            "SERNOME":"x"}]}"""
        refused("ipeadata.date", read(value("2025-02-01", "1", code = "PNADS_GINI"), about = gini, code = "PNADS_GINI"))
        val year = read(value("2025-01-01", "51.1", code = "PNADS_GINI"), about = gini, code = "PNADS_GINI").candidates.single()
        assertEquals("2025-01-01" to "2025-12-31", "${year.period.start}" to "${year.period.end}")
    }

    @Test
    fun `takes a price base of any year, restated by the source`() {
        fun about(unit: String) = """{"value":[{"SERCODIGO":"DIMAC_CFELCTOT","FNTSIGLA":"IPEA","PERNOME":"Anual","UNINOME":"$unit",
            "MULNOME":"milhões","SERSTATUS":"A","SERNOME":"x"}]}"""
        val row = value("2025-01-01", "25656925.86988", code = "DIMAC_CFELCTOT")
        assertEquals("25656925.86988", read(row, about = about("R$ de 2026"), code = "DIMAC_CFELCTOT").candidates.single().value!!.toPlainString())
        refused("ipeadata.metadata", read(row, about = about("US$ de 2025"), code = "DIMAC_CFELCTOT"))
    }

    @Test
    fun `null is no value, text an error, a period twice no value, and an unfinished one is left out`() {
        val result = read(
            value("2026-06-01", "null"), value("2026-07-01", "\"1,5\""), value("2026-08-01", "1"), value("2026-08-01", "2"),
            value("2026-09-01", "0"), value("2026-12-01", "3"),
        )
        assertEquals(listOf("ipeadata.value" to "2026-07-01", "ipeadata.duplicate" to "2026-08-01"), result.problems.map { it.ruleId to "${it.periodStart}" })
        assertEquals(listOf("2026-09-01" to "0"), result.candidates.map { "${it.period.start}" to it.value!!.toPlainString() })
        assertEquals("2026-06-01" to "2026-09-01", result.covers.single().let { "${it.from}" to "${it.to}" })
    }

    @Test
    fun `trusts nothing in an answer of another shape`() {
        refused("ipeadata.layout", read())
        refused("ipeadata.layout", read("""{"SERCODIGO":"$CODE"}"""))
        refused("ipeadata.layout", read(value("2026-09-01", "1"), about = """{"error":{}}"""))
    }
}
