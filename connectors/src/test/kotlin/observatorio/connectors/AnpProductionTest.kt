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
import observatorio.source.SourceService
import observatorio.source.SourceServiceContract
import observatorio.source.SyncNeed

private const val ARQUIVOS = "https://www.gov.br/anp/pt-br/centrais-de-conteudo/dados-abertos/arquivos"
private const val OIL_HEADER = "ANO;MÊS;GRANDE REGIÃO;UNIDADE DA FEDERAÇÃO;PRODUTO;LOCALIZAÇÃO;PRODUÇÃO"
private const val LGN_HEADER = "ANO;MÊS;GRANDE REGIÃO;UNIDADE DA FEDERAÇÃO;PRODUTO;PRODUÇÃO"
private const val TRADE_HEADER = "ANO;MÊS;PRODUTO;OPERAÇÃO COMERCIAL;IMPORTADO / EXPORTADO;DISPÊNDIO / RECEITA"
private val AT: Instant = Instant.parse("2026-12-30T05:00:00Z")

private fun file(header: String, vararg lines: String) = ("\uFEFF" + (listOf(header) + lines).joinToString("") { "$it\r\n" }).toByteArray()

private fun service(distribution: String) =
    Portfolio().services.single { service -> service.datasets.any { d -> d.distributions.any { it.distribution.id == distribution } } }

private fun SourceService.read(bytes: ByteArray, at: Instant = AT): Interpretation {
    val dataset = datasets.single()
    val distribution = dataset.distributions.single().distribution
    return interpret(listOf(Artifact(Retrieval("r", dataset.dataset.id, distribution.id, at, distribution.url!!, "h"), bytes)))
}

private fun Interpretation.values() = candidates.map { "${it.seriesId} ${it.period.start} ${it.value!!.toPlainString()} ${it.evidence.single().locator}" }

/** Lines with full precision are copied from the real files, except where a test changes them. */
class AnpOilServiceTest : SourceServiceContract() {
    override val service = service("anp-production-petroleo-csv")
    override val need = SyncNeed(
        "anp-production", "anp-production-petroleo-csv", listOf("anp-production-petroleo-offshore-uf33"),
        LocalDate.parse("1997-01-01"), LocalDate.parse("2026-12-30"), setOf(NeedReason.REQUESTED),
    )
    override val retrievedAt = AT

    override fun answer(request: SourceRequest) = file(OIL_HEADER, rio)

    private val rio = "2026;OUT;REGIÃO SUDESTE;RIO DE JANEIRO;PETRÓLEO;MAR;18595878,64"

    private fun read(vararg lines: String) = service.read(file(OIL_HEADER, *lines))

    @Test
    fun `asks for the one file, once`() {
        val group = service.plan(need).single()
        assertEquals("$ARQUIVOS/ppgn-el/producao-petroleo-m3.csv", group.requests.single().uri.toString())
        assertEquals(22, group.seriesIds.size)
    }

    @Test
    fun `describes states by location, liquids by state, trade for Brazil, and no total`() {
        val part = anpProduction()
        assertEquals(142, part.series.count { it.datasetId == "anp-production" })
        assertEquals(66, part.series.count { it.datasetId == "anp-trade" })
        assertEquals(10, part.services.size)
        val oil = part.series.single { it.id == "anp-production-petroleo-offshore-uf33" }
        assertEquals("m³", oil.unit.symbol)
        assertEquals(listOf("33" to "Rio de Janeiro", "petroleo" to "PETRÓLEO", "offshore" to "MAR"), oil.dimensions.map { it.code to it.label })
        assertEquals("mil m³", part.series.single { it.id == "anp-production-gas-natural-onshore-uf13" }.unit.symbol)
        assertEquals(2, part.series.single { it.id == "anp-production-lgn-uf33" }.dimensions.size)
        assertEquals("US$", part.series.single { it.id == "anp-exports-petroleo-value" }.unit.symbol)
        assertTrue(part.series.none { it.id == "anp-imports-combustiveis-para-navios" })
        assertTrue(Portfolio().series.map { it.id }.containsAll(part.series.map { it.id }))
    }

    @Test
    fun `reads each value exactly as written, and leaves out months still to be published`() {
        val result = read(
            rio,
            "1997;JAN;REGIÃO NORTE;AMAZONAS;PETRÓLEO;TERRA;122200",
            "1997;JAN;REGIÃO NORTE;AMAZONAS;PETRÓLEO;MAR;0",
            // As the file has them: zeros for a month that is over and for one that is not.
            "2026;NOV;REGIÃO SUDESTE;RIO DE JANEIRO;PETRÓLEO;MAR;0",
            "2026;DEZ;REGIÃO SUDESTE;RIO DE JANEIRO;PETRÓLEO;MAR;0",
        )
        assertEquals(emptyList(), result.problems)
        assertEquals(
            listOf(
                "anp-production-petroleo-offshore-uf13 1997-01-01 0 line=4&column=PRODUÇÃO",
                "anp-production-petroleo-offshore-uf33 2026-10-01 18595878.64 line=2&column=PRODUÇÃO",
                "anp-production-petroleo-onshore-uf13 1997-01-01 122200 line=3&column=PRODUÇÃO",
            ),
            result.values(),
        )
        assertEquals(LocalDate.parse("2026-10-01"), result.covers.single { it.seriesId.endsWith("uf33") }.to)
    }

    @Test
    fun `a month that has not ended is left out even with numbers`() {
        val december = "2026;DEZ;REGIÃO SUDESTE;RIO DE JANEIRO;PETRÓLEO;MAR;1,5"
        assertEquals(listOf("2026-10-01"), read(rio, december).candidates.map { it.period.start.toString() })
        val later = service.read(file(OIL_HEADER, rio, december), Instant.parse("2027-01-02T05:00:00Z"))
        assertEquals(listOf("2026-10-01", "2026-12-01"), later.candidates.map { it.period.start.toString() })
    }

    @Test
    fun `what cannot be read is reported, and the rest is read`() {
        val start = "2026;SET;REGIÃO SUDESTE;SÃO PAULO;PETRÓLEO;MAR"
        val bad = read("$start;1.234,5", rio)
        assertEquals(listOf("anp.value" to "anp-production-petroleo-offshore-uf35"), bad.problems.map { it.ruleId to it.seriesId })
        assertEquals(1, bad.candidates.size)
        val twice = read("$start;1", "$start;1", rio)
        assertEquals(listOf("anp.duplicate"), twice.problems.map { it.ruleId })
        assertEquals(1, twice.candidates.size)
        val strange = read(start.replace("MAR", "LAGO") + ";1", start.replace("MAR", "LAGO") + ";2", rio)
        assertEquals(listOf("anp.series" to Severity.WARNING), strange.problems.map { it.ruleId to it.severity })
        assertEquals(1, strange.candidates.size)
        listOf(file(LGN_HEADER, rio), file(OIL_HEADER, rio).dropLast(2).toByteArray(), "<html>".toByteArray()).forEach {
            val result = service.read(it)
            assertEquals(listOf("anp.layout"), result.problems.map { problem -> problem.ruleId })
            assertTrue(result.candidates.isEmpty() && result.covers.isEmpty())
        }
    }

    @Test
    fun `reads natural gas liquids, which have no location`() {
        val result = service("anp-production-lgn-csv").read(
            file(LGN_HEADER, "1997;DEZ;REGIÃO SUL;PARANÁ;LGN;1104", "2026;OUT;REGIÃO SUDESTE;RIO DE JANEIRO;LGN;173599,333"),
        )
        assertEquals(emptyList(), result.problems)
        assertEquals(
            listOf(
                "anp-production-lgn-uf33 2026-10-01 173599.333 line=3&column=PRODUÇÃO",
                "anp-production-lgn-uf41 1997-12-01 1104 line=2&column=PRODUÇÃO",
            ),
            result.values(),
        )
    }

    @Test
    fun `reads each other measure of natural gas from its own file and column`() {
        listOf(
            Triple("reinjected", "reinjecao-gn-1000m3", "REINJETADO"),
            Triple("flared-lost", "queima-e-perda-gn-1000m3.csv", "QUEIMADO"),
            Triple("own-use", "consumo-proprio-gn1000m3.csv", "CONSUMO"),
            Triple("available", "gn-disponivel-1000m3.csv", "DISPONÍVEL"),
        ).forEach { (slug, path, column) ->
            val service = service("anp-production-gas-$slug-csv")
            assertEquals("$ARQUIVOS/ppgn-el/$path", service.datasets.single().distributions.single().distribution.url)
            val header = "ANO;MÊS;GRANDE REGIÃO;UNIDADE DA FEDERAÇÃO;PRODUTO;LOCALIZAÇÃO;$column"
            val result = service.read(file(header, "2000;JAN;REGIÃO NORTE;AMAZONAS;GÁS NATURAL;TERRA;79266"))
            assertEquals(listOf("anp-gas-$slug-onshore-uf13 2000-01-01 79266 line=2&column=$column"), result.values())
            assertEquals(22, result.run { service.datasets.single().series.size })
            assertEquals(emptyList(), result.problems)
        }
    }

    @Test
    fun `keeps the negative values and the residues of the available gas`() {
        val header = "ANO;MÊS;GRANDE REGIÃO;UNIDADE DA FEDERAÇÃO;PRODUTO;LOCALIZAÇÃO;DISPONÍVEL"
        val start = "REGIÃO NORDESTE;BAHIA;GÁS NATURAL;MAR"
        val result = service("anp-production-gas-available-csv").read(
            file(header, "2000;JAN;$start;-2,2737", "2000;FEV;$start;-1,19904E-14", "2000;MAR;$start;5E-05"),
        )
        assertEquals(emptyList(), result.problems)
        assertEquals(listOf("-2.2737", "-1.19904E-14", "0.00005"), result.candidates.map { "${it.value}" })
        val gas = anpProduction().series.single { it.id == "anp-gas-available-offshore-uf29" }
        assertEquals("mil m³", gas.unit.symbol)
        assertEquals("DISPONÍVEL/GÁS NATURAL/29/MAR", gas.externalCode)
    }

    @Test
    fun `reads volume and value of trade from one line`() {
        val result = service("anp-trade-petroleum-trade-csv").read(
            file(TRADE_HEADER, "2026;NOV;PETRÓLEO;EXPORTAÇÃO;12897793,41;7884325505", "2026;NOV;PETRÓLEO;IMPORTAÇÃO;1069334,986;679517685"),
        )
        assertEquals(emptyList(), result.problems)
        assertEquals(
            listOf(
                "anp-exports-petroleo 2026-11-01 12897793.41 line=2&column=IMPORTADO / EXPORTADO",
                "anp-exports-petroleo-value 2026-11-01 7884325505 line=2&column=DISPÊNDIO / RECEITA",
                "anp-imports-petroleo 2026-11-01 1069334.986 line=3&column=IMPORTADO / EXPORTADO",
                "anp-imports-petroleo-value 2026-11-01 679517685 line=3&column=DISPÊNDIO / RECEITA",
            ),
            result.values(),
        )
        val gas = service("anp-trade-gas-imports-csv").read(
            file("ANO;MÊS;PRODUTO;OPERAÇÃO COMERCIAL;IMPORTADO;DISPÊNDIO", "2026;NOV;GÁS NATURAL;IMPORTAÇÃO;625646,159;363255081,9"),
        )
        assertEquals(listOf("625646.159", "363255081.9"), gas.candidates.map { it.value!!.toPlainString() })
    }
}
