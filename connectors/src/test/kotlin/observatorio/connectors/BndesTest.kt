package observatorio.connectors

import java.time.Instant
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import observatorio.knowledge.Retrieval
import observatorio.source.Artifact
import observatorio.source.Interpretation
import observatorio.source.NeedReason
import observatorio.source.SourceRequest
import observatorio.source.SourceServiceContract
import observatorio.source.SyncNeed

private const val SECTOR_ADDRESS = "https://dadosabertos.bndes.gov.br/dataset/e8af6ed2-c028-4e63-bd28-dff6c31e42d5/resource/" +
    "1194b89b-71ee-4e0e-b215-c873fc321992/download/desembolsos-por-setor-bndes-desembolsos.csv"
private const val SECTOR_HEADER = "\"ano\";\"mes\";\"agropecuaria\";\"comercio_e_servicos\";\"industria\";\"infraestrutura\""
private val AT: Instant = Instant.parse("2026-12-30T04:00:00Z")

/** Every number here is made up. */
private fun file(vararg lines: String, header: String = SECTOR_HEADER) = (listOf(header) + lines).joinToString("") { "$it\n" }

private fun line(year: Int, month: Int, vararg values: String) = "$year;$month;" + values.joinToString(";") { "\"$it\"" }

class BndesServiceTest : SourceServiceContract() {
    override val service = bndes().services.first()
    override val need = SyncNeed(
        "bndes-disbursements", "bndes-disbursements-sector-csv", listOf("bndes-disbursements-sector-industria"),
        LocalDate.parse("1995-01-01"), LocalDate.parse("2026-12-30"), setOf(NeedReason.REQUESTED),
    )
    override val retrievedAt = AT

    override fun answer(request: SourceRequest) = file(line(2001, 2, "1,5", "2,5", "3,5", "4,5")).toByteArray()

    private fun interpret(bytes: ByteArray, at: Instant = AT) = service.interpret(
        listOf(Artifact(Retrieval("r", "bndes-disbursements", "bndes-disbursements-sector-csv", at, SECTOR_ADDRESS, "h"), bytes)),
    )

    private fun read(vararg lines: String) = interpret(file(*lines).toByteArray())

    private fun Interpretation.values() = candidates.map { "${it.seriesId} ${it.period.start} ${it.value!!.toPlainString()} ${it.evidence.single().locator}" }

    private fun Interpretation.rules() = problems.map { Triple(it.ruleId, it.seriesId, it.periodStart?.toString()) }

    private val good = line(2001, 2, "1,5", "2,5", "3,5", "4,5")

    @Test
    fun `asks for the three files, one request each`() {
        val part = bndes()
        assertEquals(3, part.services.size)
        assertEquals(SECTOR_ADDRESS, service.plan(need).single().requests.single().uri.toString())
        assertEquals(listOf(4, 27, 4), part.services.map { it.datasets.single().series.size })
    }

    @Test
    fun `describes sectors, the 27 states and company sizes, and no total`() {
        val series = bndes().series
        assertEquals(35, series.size)
        assertEquals(STATES.map { it.first }.toSet(), series.filter { "-state-" in it.id }.map { it.id.substringAfter("-uf") }.toSet())
        assertEquals("R$ mi", series.map { it.unit.symbol }.distinct().single())
        assertEquals(listOf("35" to "São Paulo"), series.single { it.id == "bndes-disbursements-state-uf35" }.dimensions.map { it.code to it.label })
        assertEquals(
            listOf("BR" to "Brasil", "media" to "Média"),
            series.single { it.id == "bndes-disbursements-size-media" }.dimensions.map { it.code to it.label },
        )
    }

    @Test
    fun `reads each column of each month with all its digits`() {
        val result = read(line(1995, 1, "49,123456789012345", "0,0", "-3,5", "7"), line(1995, 2, "1,5", "2,5", "", "4,5"))
        assertEquals(emptyList(), result.problems)
        assertEquals(
            listOf(
                "bndes-disbursements-sector-agropecuaria 1995-01-01 49.123456789012345 line=2&column=agropecuaria",
                "bndes-disbursements-sector-agropecuaria 1995-02-01 1.5 line=3&column=agropecuaria",
                "bndes-disbursements-sector-comercio-e-servicos 1995-01-01 0.0 line=2&column=comercio_e_servicos",
                "bndes-disbursements-sector-comercio-e-servicos 1995-02-01 2.5 line=3&column=comercio_e_servicos",
                "bndes-disbursements-sector-industria 1995-01-01 -3.5 line=2&column=industria",
                "bndes-disbursements-sector-infraestrutura 1995-01-01 7 line=2&column=infraestrutura",
                "bndes-disbursements-sector-infraestrutura 1995-02-01 4.5 line=3&column=infraestrutura",
            ),
            result.values(),
        )
        assertEquals(4, result.covers.size)
        assertEquals("1995-01-01..1995-02-01", result.covers.first().let { "${it.from}..${it.to}" })
    }

    @Test
    fun `reads each state from its own column`() {
        val state = bndes().services[1]
        val columns = "acre amapa amazonas para rondonia roraima tocantins alagoas bahia ceara maranhao paraiba pernambuco piaui " +
            "rio_grande_do_norte sergipe espirito_santo minas_gerais rio_de_janeiro sao_paulo parana rio_grande_do_sul santa_catarina " +
            "distrito_federal goias mato_grosso mato_grosso_do_sul"
        val header = "\"ano\";\"mes\";" + columns.split(" ").joinToString(";") { "\"$it\"" }
        val text = file(line(2001, 1, *Array(27) { "${it + 1},0" }), header = header)
        val retrieval = Retrieval("r", "bndes-disbursements", "bndes-disbursements-state-csv", AT, "https://example.invalid", "h")
        val result = state.interpret(listOf(Artifact(retrieval, text.toByteArray())))
        assertEquals(emptyList(), result.problems)
        val values = result.candidates.associate { it.seriesId.substringAfter("-uf") to it.value!!.toInt() }
        assertEquals(listOf(1, 5, 20, 22, 23, 27), listOf("12", "11", "35", "43", "42", "50").map(values::getValue))
    }

    @Test
    fun `leaves out a month that had not ended`() {
        val result = read(line(2026, 11, "1,0", "1,0", "1,0", "1,0"), line(2026, 12, "2,0", "2,0", "2,0", "2,0"))
        assertEquals(setOf(LocalDate.parse("2026-11-01")), result.candidates.map { it.period.start }.toSet())
        assertEquals(LocalDate.parse("2026-11-01"), result.covers.first().to)
        assertEquals(emptyList(), result.problems)
    }

    @Test
    fun `a month stated twice has no value`() {
        val result = read(good, good)
        assertTrue(result.candidates.isEmpty())
        assertEquals(List(4) { "bndes.duplicate" }, result.problems.map { it.ruleId })
    }

    @Test
    fun `a value or line that cannot be read is an error, and the others are read`() {
        listOf("1.234,5", "1234.5", "1,5E-05", " 1", "-", "n/d").forEach { number ->
            val result = read(line(2001, 3, number, "2,0", "3,0", "4,0"))
            assertEquals(listOf(Triple("bndes.value", "bndes-disbursements-sector-agropecuaria", "2001-03-01")), result.rules(), number)
            assertEquals(3, result.candidates.size)
        }
        listOf(
            "2001;3;1,0;\"2,0\";\"3,0\";\"4,0\"" to "bndes.value",
            "$good;\"1,0\"" to "bndes.columns",
            "2001;3" to "bndes.columns",
            line(2001, 13, "1,0", "1,0", "1,0", "1,0") to "bndes.month",
            line(1994, 12, "1,0", "1,0", "1,0", "1,0") to "bndes.month",
        ).forEach { (bad, rule) ->
            assertEquals(listOf(rule), read(bad).problems.map { it.ruleId }, bad)
        }
    }

    @Test
    fun `refuses other columns and a file cut short`() {
        listOf(
            file(good, header = SECTOR_HEADER.replace("industria", "industria_de_transformacao")),
            file(good, header = SECTOR_HEADER.replace("\"", "")),
            file(good, header = SECTOR_HEADER.replace(';', ',')),
            file(good).removeSuffix("\n"),
            file(good).replace("\n", "\r\n"),
            file(),
            "<html>",
            "",
        ).forEach { text ->
            val result = interpret(text.toByteArray())
            assertEquals(listOf("bndes.layout"), result.problems.map { it.ruleId }, text)
            assertTrue(result.candidates.isEmpty() && result.covers.isEmpty())
        }
    }
}
