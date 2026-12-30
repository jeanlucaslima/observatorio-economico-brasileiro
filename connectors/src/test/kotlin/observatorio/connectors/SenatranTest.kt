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
import observatorio.source.SourceService
import observatorio.source.SourceServiceContract
import observatorio.source.SyncNeed

private const val SITE = "https://www.gov.br"
private const val FOLDER = "/transportes/pt-br/assuntos/transito/conteudo-Senatran"
private const val SEPTEMBER = "$FOLDER/FrotaporUFeTipodeveculoSETEMBRO2026.xlsx/@@download/file"
private const val OCTOBER = "$FOLDER/frota-de-veiculos-2026-2/frota_por_uf_e_tipo_de_veiculo_outubro_2026.xlsx/@@download/file"
private const val MARCH = "$FOLDER/copy_of_marco.xlsx/@@download/file"
private const val MARCH_XLS = "$FOLDER/marco.xls/@@download/file"

private fun link(address: String, text: String = "Frota por UF e Tipo de Veículo") = """<a href="$address">$text</a>"""

private fun heading(month: String) = "<p><strong>Frota Nacional (<strong>$month </strong>de 2026)</strong></p>"

private fun section(month: String, links: String) =
    "${heading(month)}<p>01 - $links<br/>02 - ${link("$FOLDER/municipio_$month.xlsx/@@download/file", "Frota por Município e Tipo")}</p>" +
        "<p><strong>Quantidade de Veículos por Município ($month de 2026)</strong></p>"

/**
 * Made after the pages of 2024 to 2026: a heading above each month's links, split by tags or a no-break space, the same
 * link text every month, and in March a link without text to another workbook.
 */
private val PAGE = "<h1>Frota de Veículos - 2026</h1>" +
    section("Outubro", link(OCTOBER)) +
    section("Setembro", link(SEPTEMBER, "01 - Frota por UF e Tipo de Veículo")) +
    section("Março", link(MARCH) + link(MARCH_XLS, "<br/>")) +
    "<p>Frota&nbsp;Nacional (fevereiro de 2026)</p><p>${link("$FOLDER/fev.xls/@@download/file", "frota por uf e tipo de veiculo")}</p>"

private val COLUMNS = listOf(
    "Grandes Regiões e\r\nUnidades da Federação", "TOTAL", "AUTOMÓVEL", "BONDE", "CAMINHÃO", "CAMINHÃO TRATOR", "CAMINHONETE", "CAMIONETA",
    "CHASSI PLATAFORMA", "CICLOMOTOR", "MICROÔNIBUS", "MOTOCICLETA", "MOTONETA", "ÔNIBUS", "QUADRICICLO", "REBOQUE", "SEMI-REBOQUE",
    "SIDE-CAR", "OUTROS", "TRATOR ESTEIRA", "TRATOR RODAS", "TRICICLO", "UTILITÁRIO",
)

/** Brazil, a region and the states. Some labels in the publisher's files end in a space. */
private val LABELS = listOf("Brasil", "Norte") + STATES.map { if (it.first == "12") "Acre " else it.second }

private fun row(index: Int, cells: List<String>) = """<row r="$index">""" + cells.mapIndexed { i, value ->
    val ref = Xlsx.columnLetters(i + 1) + index
    if (value.isEmpty()) "" else if (value.toBigDecimalOrNull() == null) text(ref, value) else number(ref, value)
}.joinToString("") + "</row>"

/** Made-up numbers: the line in row r holds r * 100 + the column's number. [change] replaces cells, by reference. */
private fun book(
    period: String, labels: List<String> = LABELS, columns: List<String> = COLUMNS, change: Map<String, String> = emptyMap(),
    title: String = "Frota de veículos, por tipo e com placa, segundo as Grandes Regiões e Unidades da Federação -",
): ByteArray {
    val rows = labels.mapIndexed { i, label ->
        val index = i + 4
        row(index, listOf(label) + (2..columns.size).map { change[Xlsx.columnLetters(it) + index] ?: "${index * 100 + it}" })
    }
    val end = labels.size + 4
    val table = row(1, listOf("$title $period")) + row(3, columns) + rows.joinToString("") +
        row(end + 3, listOf("Tabela 2 - Percentual")) + row(end + 4, listOf("Brasil %", "TOTAL"))
    return sheetsWorkbook(mapOf("Glossário" to row(1, listOf("", "Termos e Definições")), "MES_ANO" to table))
}

private fun Interpretation.of(series: String) = candidates.filter { it.seriesId == series }
    .map { "${it.period.start} ${it.value!!.toPlainString()} ${it.evidence.single().locator}" }

class SenatranServiceTest : SourceServiceContract() {
    override val service: SourceService = Portfolio().services.filterIsInstance<SenatranService>().single()
    override val need = need("2026-02-01", "2026-12-30")
    override val retrievedAt: Instant = Instant.parse("2026-12-30T05:00:00Z")

    private fun need(from: String, to: String) = SyncNeed(
        "senatran-frota", "senatran-frota-workbooks", listOf("senatran-fleet-total"), LocalDate.parse(from), LocalDate.parse(to), setOf(NeedReason.REQUESTED),
    )

    private var page = PAGE
    private var files = mapOf(SEPTEMBER to book("SET / 2026"), OCTOBER to book("OUT/2026"), MARCH to book("Mar/2026"))

    override fun answer(request: SourceRequest) =
        if ("#" in request.uri.toString()) page.toByteArray() else files.getValue(request.uri.toString().removePrefix(SITE))

    private fun read() = service.interpret(fetch(service.plan(need).single()))

    private fun only(bytes: ByteArray): Interpretation {
        page = section("Outubro", link(OCTOBER))
        files = mapOf(OCTOBER to bytes)
        return read()
    }

    private fun Interpretation.rules() = problems.map { it.ruleId }.distinct()

    @Test
    fun `describes nine types for Brazil and each state, on request only`() {
        val part = senatran()
        assertEquals(9 * 28, part.series.size)
        assertTrue(part.onRequest)
        assertEquals("CC BY-ND 3.0", part.datasets.single().license)
        assertTrue(part.series.any { it.id == "senatran-fleet-caminhao-trator-uf35" })
    }

    @Test
    fun `asks a page for each year and only the workbooks of the months in the window`() {
        val groups = service.plan(need("2025-11-01", "2026-09-01"))
        assertEquals(
            listOf("2025#from=2025-11-01&to=2025-12-31", "2026#from=2026-01-01&to=2026-09-01"),
            groups.map { it.requests.single().uri.toString().substringAfter("frota-de-veiculos-") },
        )
        val asked = fetch(service.plan(need("2026-04-01", "2026-09-01")).single()).drop(1).map { it.retrieval.requestUrl }
        assertEquals(listOf("$SITE$SEPTEMBER"), asked)
    }

    @Test
    fun `takes the month from the heading, and follows no xls and no link without text`() {
        val asked = fetch(service.plan(need).single()).drop(1).map { it.retrieval.requestUrl }
        assertEquals(listOf("$SITE$MARCH", "$SITE$SEPTEMBER", "$SITE$OCTOBER"), asked)
    }

    @Test
    fun `reads Brazil and the states, exactly as stored, and sums nothing`() {
        val result = read()
        assertEquals(emptyList(), result.problems)
        assertEquals(3 * 9 * 28, result.candidates.size)
        assertEquals(listOf("2026-03-01 402 MES_ANO!B4", "2026-09-01 402 MES_ANO!B4", "2026-10-01 402 MES_ANO!B4"), result.of("senatran-fleet-total"))
        // Rondônia is the first state after Brazil and the region.
        assertEquals("2026-03-01 603 MES_ANO!C6", result.of("senatran-fleet-automovel-uf11").first())
        assertEquals("2026-03-01 714 MES_ANO!N7", result.of("senatran-fleet-onibus-uf12").first())
    }

    @Test
    fun `refuses a workbook of another month, other columns, another title and what is no workbook`() {
        listOf(
            book("SET/2026"),
            book("OUT/2025"),
            book("OUT/2026", columns = COLUMNS.map { it.replace("MOTONETA", "PATINETE") }),
            book("OUT/2026", columns = COLUMNS + "ELÉTRICO"),
            book("OUT/2026", title = "Frota por município -"),
            "<html>Verificação de segurança</html>".toByteArray(),
        ).forEach {
            val result = only(it)
            assertEquals(listOf("senatran.layout"), result.rules())
            assertTrue(result.candidates.isEmpty() && result.covers.isEmpty())
        }
    }

    @Test
    fun `a cell that is no count of vehicles and a missing or unknown line are findings, not zeros`() {
        // Row 6 is Rondônia, column C the cars.
        listOf("-", "1.5", "-1", "").forEach { bad ->
            val result = only(book("OUT/2026", change = mapOf("C6" to bad)))
            assertEquals(listOf("senatran.value senatran-fleet-automovel-uf11"), result.problems.map { "${it.ruleId} ${it.seriesId}" })
            assertEquals(9 * 28 - 1, result.candidates.size)
        }
        assertEquals("0", only(book("OUT/2026", change = mapOf("C6" to "0"))).candidates.single { it.seriesId == "senatran-fleet-automovel-uf11" }.value!!.toPlainString())

        val missing = only(book("OUT/2026", labels = LABELS.filter { it != "Bahia" }))
        assertEquals(FLEET_TYPES.map { it.seriesId("29") }, missing.problems.map { it.seriesId })
        assertEquals(9 * 27, missing.candidates.size)

        val unknown = only(book("OUT/2026", labels = LABELS + "Exterior"))
        assertEquals(listOf("senatran.row"), unknown.rules())
    }

    @Test
    fun `refuses two workbooks under one month, a link under no national heading and a page without links`() {
        page = section("Outubro", link(OCTOBER)) + section("Setembro", link(SEPTEMBER) + link(MARCH))
        var result = read()
        assertEquals(listOf("2026-09-01"), result.problems.map { "${it.periodStart}" })
        assertEquals(listOf("2026-10-01 402 MES_ANO!B4"), result.of("senatran-fleet-total"))
        assertTrue(result.covers.all { it.from == LocalDate.parse("2026-10-01") })

        listOf(
            "<p>Quantidade (Outubro de 2026)</p>${link(OCTOBER)}",
            link(OCTOBER),
            "<p>Frota Nacional (Outubro de 2025)</p>${link(OCTOBER)}",
            "<html>Página não encontrada</html>",
        ).forEach {
            page = it
            result = read()
            assertEquals(listOf("senatran.page"), result.rules())
            assertTrue(result.candidates.isEmpty() && result.covers.isEmpty())
        }
    }

    @Test
    fun `a missing page is expected early in its year and at no other time`() {
        val group = service.plan(need("2027-01-01", "2027-02-01")).single()
        fun missing(at: String) = service.interpret(
            listOf(
                Artifact(
                    Retrieval(
                        "r1", "senatran-frota", "senatran-frota-workbooks", Instant.parse(at), group.requests.single().uri.toString(), "0".repeat(64),
                        httpStatus = 404,
                    ),
                    "not found".toByteArray(),
                ),
            ),
        )
        assertEquals(emptyList(), missing("2027-02-10T05:00:00Z").problems)
        assertEquals(listOf("senatran.not-found"), missing("2027-06-10T05:00:00Z").rules())
    }
}
