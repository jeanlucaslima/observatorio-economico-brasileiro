package observatorio.connectors

import java.time.Instant
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import observatorio.knowledge.Retrieval
import observatorio.knowledge.Severity
import observatorio.source.Artifact
import observatorio.source.Interpretation
import observatorio.source.NeedReason
import observatorio.source.SourceRequest
import observatorio.source.SourceServiceContract
import observatorio.source.SyncNeed

private const val ADDRESS = "https://www.gov.br/anp/pt-br/centrais-de-conteudo/dados-abertos/arquivos/vdpb/vendas-derivados-petroleo-e-etanol/vendas-combustiveis-m3-1990-2025.csv"
private const val HEADER = "ANO;MÊS;GRANDE REGIÃO;UNIDADE DA FEDERAÇÃO;PRODUTO;VENDAS"
private val AT: Instant = Instant.parse("2026-12-30T04:00:00Z")

private fun file(vararg lines: String, header: String = HEADER) = "\uFEFF" + (listOf(header) + lines).joinToString("") { "$it\r\n" }

/** Lines with full precision are copied from the real file, except where a test changes them. */
class AnpSalesServiceTest : SourceServiceContract() {
    override val service = Portfolio().services.single { service -> service.datasets.any { it.dataset.id == "anp-fuel-sales" } }
    override val need = SyncNeed(
        "anp-fuel-sales", "anp-fuel-sales-csv", listOf("anp-sales-etanol-hidratado-uf21"),
        LocalDate.parse("1990-01-01"), LocalDate.parse("2026-12-30"), setOf(NeedReason.REQUESTED),
    )
    override val retrievedAt = AT

    override fun answer(request: SourceRequest) = file("1990;JAN;REGIÃO NORDESTE;MARANHÃO;ETANOL HIDRATADO;7578,939").toByteArray()

    private fun interpret(bytes: ByteArray) =
        service.interpret(listOf(Artifact(Retrieval("r", "anp-fuel-sales", "anp-fuel-sales-csv", AT, ADDRESS, "h"), bytes)))

    private fun read(vararg lines: String) = interpret(file(*lines).toByteArray())

    private fun Interpretation.values() = candidates.map { "${it.seriesId} ${it.period.start} ${it.value!!.toPlainString()} ${it.evidence.single().locator}" }

    private fun Interpretation.rules() = problems.map { Triple(it.ruleId, it.seriesId, it.periodStart?.toString()) }

    private val good = "2026;ABR;REGIÃO NORTE;AMAZONAS;ÓLEO DIESEL;86191,537"

    @Test
    fun `asks for the one file, once`() {
        val group = service.plan(need).single()
        assertEquals(ADDRESS, group.requests.single().uri.toString())
        assertEquals(216, group.seriesIds.size)
    }

    @Test
    fun `describes eight products in every state, under the IBGE's names, and no total`() {
        val part = anp()
        assertEquals(216, part.series.count { it.datasetId == "anp-fuel-sales" })
        assertEquals(8, part.indicators.count { it.id.startsWith("anp-sales-") })
        assertEquals(STATES.map { it.first to it.second.uppercase() }.toSet(), ANP_STATES.map { it.value to it.key }.toSet())
        val series = part.series.single { it.id == "anp-sales-querosene-de-aviacao-uf35" }
        assertEquals("m³", series.unit.symbol)
        assertEquals(listOf("35" to "São Paulo", "querosene-de-aviacao" to "QUEROSENE DE AVIAÇÃO"), series.dimensions.map { it.code to it.label })
    }

    @Test
    fun `reads each value exactly as written, in any order, with its line`() {
        val result = read(
            "1990;JUL;REGIÃO CENTRO-OESTE;GOIÁS;ETANOL HIDRATADO;24462,251",
            "1990;JAN;REGIÃO CENTRO-OESTE;GOIÁS;ETANOL HIDRATADO;29876,051",
            "2008;ABR;REGIÃO NORTE;RONDÔNIA;ÓLEO COMBUSTÍVEL;1,5534E-05",
            "2026;MAI;REGIÃO CENTRO-OESTE;MATO GROSSO DO SUL;ÓLEO COMBUSTÍVEL;-63,62",
            "2026;MAI;REGIÃO SUDESTE;SÃO PAULO;GASOLINA DE AVIAÇÃO;0",
            "2026;MAI;REGIÃO SUDESTE;SÃO PAULO;GLP;",
        )
        assertEquals(emptyList(), result.problems)
        assertEquals(
            listOf(
                "anp-sales-etanol-hidratado-uf52 1990-01-01 29876.051 line=3&column=VENDAS",
                "anp-sales-etanol-hidratado-uf52 1990-07-01 24462.251 line=2&column=VENDAS",
                "anp-sales-gasolina-de-aviacao-uf35 2026-05-01 0 line=6&column=VENDAS",
                "anp-sales-oleo-combustivel-uf11 2008-04-01 0.000015534 line=4&column=VENDAS",
                "anp-sales-oleo-combustivel-uf50 2026-05-01 -63.62 line=5&column=VENDAS",
            ),
            result.values(),
        )
        assertEquals("1990-01-01..1990-07-01", result.covers.single { it.seriesId.endsWith("hidratado-uf52") }.let { "${it.from}..${it.to}" })
        assertEquals(5, result.covers.size)
    }

    @Test
    fun `knows all twelve months`() {
        val months = listOf("JAN", "FEV", "MAR", "ABR", "MAI", "JUN", "JUL", "AGO", "SET", "OUT", "NOV", "DEZ")
        val result = read(*months.map { "2025;$it;REGIÃO SUL;PARANÁ;GASOLINA C;1,5" }.toTypedArray())
        assertEquals(emptyList(), result.problems)
        assertEquals((1..12).toList(), result.candidates.map { it.period.start.monthValue })
    }

    @Test
    fun `an unknown product or state is one warning for each name`() {
        val result = read(
            "2026;JAN;REGIÃO SUL;PARANÁ;BIODIESEL;1", "2026;FEV;REGIÃO SUL;PARANÁ;BIODIESEL;1",
            "2026;JAN;REGIÃO SUL;PARANA;GLP;1", "2026;FEV;REGIÃO SUL;PARANA;GLP;1", good,
        )
        assertEquals(listOf("anp.product", "anp.state"), result.problems.map { it.ruleId })
        assertTrue(result.problems.all { it.severity == Severity.WARNING })
        assertEquals("line=4&column=UNIDADE DA FEDERAÇÃO", result.problems.last().evidence.single().locator)
        assertEquals(listOf("anp-sales-oleo-diesel-uf13"), result.candidates.map { it.seriesId })
        assertEquals(1, result.covers.size)
    }

    @Test
    fun `a month stated twice has no value`() {
        val result = read("2026;JAN;REGIÃO SUL;PARANÁ;GLP;1", "2026;JAN;REGIÃO SUL;PARANÁ;GLP;1", good)
        assertEquals(listOf(Triple("anp.duplicate", "anp-sales-glp-uf41", "2026-01-01")), result.rules())
        assertEquals(listOf("anp-sales-oleo-diesel-uf13"), result.candidates.map { it.seriesId })
    }

    @Test
    fun `a line that cannot be read is an error, and the others are read`() {
        val start = "2026;JAN;REGIÃO SUL;PARANÁ;GLP"
        listOf("1.234,5", "1234.5", "1,5e-05", "15E-05", "1,5E+05", " 1", "-", "n/d").forEach { number ->
            val result = read("$start;$number", good)
            assertEquals(listOf(Triple("anp.value", "anp-sales-glp-uf41", "2026-01-01")), result.rules(), number)
            assertEquals(listOf("anp-sales-oleo-diesel-uf13"), result.candidates.map { it.seriesId })
        }
        listOf(
            "$start;1;2" to Triple("anp.columns", null, "2026-01-01"),
            start to Triple("anp.columns", null, "2026-01-01"),
            "2026;Jan;REGIÃO SUL;PARANÁ;GLP;1" to Triple("anp.month", null, null),
            "26;JAN;REGIÃO SUL;PARANÁ;GLP;1" to Triple("anp.month", null, null),
            "1989;DEZ;REGIÃO SUL;PARANÁ;GLP;1" to Triple("anp.month", null, "1989-12-01"),
        ).forEach { (line, expected) ->
            val result = read(line, good)
            assertEquals(listOf(expected), result.rules(), line)
            assertEquals(Severity.ERROR, result.problems.single().severity)
            assertEquals(1, result.candidates.size)
        }
    }

    @Test
    fun `refuses other columns, another encoding and a file cut short`() {
        listOf(
            file(good, header = HEADER.replace("VENDAS", "VENDAS (m3)")).toByteArray(),
            file(good, header = HEADER.replace(';', ',')).toByteArray(),
            file(good).toByteArray(Charsets.ISO_8859_1),
            file(good).removeSuffix("\r\n").toByteArray(),
            file(good).replace("\r\n", "\n").toByteArray(),
            file().toByteArray(),
            "<html>".toByteArray(),
            ByteArray(0),
        ).forEach { bytes ->
            val result = interpret(bytes)
            assertEquals(listOf(Triple<String, String?, String?>("anp.layout", null, null)), result.rules())
            assertTrue(result.candidates.isEmpty() && result.covers.isEmpty())
        }
    }
}
