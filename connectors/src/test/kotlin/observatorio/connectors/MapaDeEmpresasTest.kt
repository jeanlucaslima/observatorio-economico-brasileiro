package observatorio.connectors

import java.time.Instant
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import observatorio.knowledge.GeographyScheme
import observatorio.knowledge.ValueKind
import observatorio.source.Interpretation
import observatorio.source.NeedReason
import observatorio.source.SourceRequest
import observatorio.source.SourceService
import observatorio.source.SourceServiceContract
import observatorio.source.SyncNeed

private const val PAGE = "https://www.gov.br/memp/pt-br/acesso-a-informacao/dados-abertos/repositorio-de-dados-abertos"
private const val FOLDER = "/memp/pt-br/acesso-a-informacao/dados-abertos"
private const val JUNE = "$FOLDER/06_arquivodados_jun26-mapa-de-empresas.xlsx/@@download/file"
private const val AUGUST = "$FOLDER/08_arquivodados_ago26-mapa-de-empresas.xlsx/@@download/file"
private const val OCTOBER = "$FOLDER/10_arquivodados_out26-mapa-de-empresas.xlsx/@@download/file"

private fun link(address: String, text: String) = """<div class="mb-4 text-center"><a href="$address" class="item br-button">$text</a></div>"""

/** Links as the page had them on 2026-12-30, with one of the other workbooks it links. */
private val LINKS = link(JUNE, "Dados abertos - Mapa de Empresa - Junho  2026") + link(AUGUST, "Dados abertos - Mapa de Empresas - Agosto 2026") +
    link(OCTOBER, "Dados abertos - Mapa de Empresas - Outubro 2026") + link("$FOLDER/1t-26_ranking-dispensa-de-alvaras.xlsx/@@download/file", "Base de dados")

private const val REVIEW = "Em revisão. Será atualizado posteriormente"

private val TOWNS = listOf("dt_referencia", "dt_geracao", "cod_ibge", "nome") + MAPA_MEASURES.map { it.column }
private val HEADER = listOf("dt_referencia", "dt_geracao", "cod_ibge", "Estado") + MAPA_MEASURES.map { it.column }

/** What the workbooks hold for Acre and São Paulo. Every other state gets made-up numbers. */
private val JUNE_VALUES = mapOf("12" to listOf("846", "428", "48017", "23.95621621621622"), "35" to listOf("137117", "71573", "7456273", "41.479899174122522"))
private val AUGUST_VALUES = mapOf("12" to listOf("859", "419", "47790", REVIEW), "35" to listOf("149747", "77240", "7546975", REVIEW))
private val OCTOBER_VALUES = mapOf("12" to listOf("969", "453", "49479", "15.64188034188034"), "35" to listOf("140816", "75064", "7635237", "39.931840349917991"))

/** The two tables side by side, with an empty column between them. [letters] adds the column that only August has. */
private fun book(
    reference: String, generated: String, values: Map<String, List<String>>, other: List<String> = listOf("1", "0", "2", "3.5"),
    letters: Boolean = false, header: List<String> = HEADER, states: List<Pair<String, String>> = STATES, sheet: String = "Abertas, Fechadas e Ativas",
): ByteArray {
    fun <T> List<T>.lettered(value: T) = if (letters) take(3) + value + drop(3) else this
    fun row(index: Int, cells: List<String>) = """<row r="$index">""" + cells.mapIndexed { i, value ->
        val ref = Xlsx.columnLetters(i + 1) + index
        if (value.isEmpty()) "" else if (value.toBigDecimalOrNull() == null) text(ref, value) else number(ref, value)
    }.joinToString("") + "</row>"
    val town = listOf(reference, generated, "520005", "Abadia de Goiás - GO", "58", "24", "2544", "-")
    val rows = states.mapIndexed { i, (code, name) ->
        row(i + 2, town + "" + (listOf(reference, generated, code, "$name - XX") + (values[code] ?: other)).lettered("XX"))
    }
    return sheetWorkbook(sheet, row(1, TOWNS + "" + header.lettered("UF")) + rows.joinToString(""))
}

private fun june() = book("46203", "46207", JUNE_VALUES)
private fun august() = book("46265", "46269", AUGUST_VALUES, listOf("1", "0", "2", REVIEW), letters = true)
private fun october() = book("46326", "46330", OCTOBER_VALUES)

private fun Interpretation.of(series: String) = candidates.filter { it.seriesId == series }
    .map { "${it.period.start} ${it.value?.toPlainString() ?: it.kind} ${it.evidence.single().locator!!.substringAfter('!')}" }

class MapaDeEmpresasServiceTest : SourceServiceContract() {
    override val service: SourceService = Portfolio().services.filterIsInstance<MapaDeEmpresasService>().single()
    override val need = SyncNeed(
        "memp-mapa-de-empresas", "memp-mapa-de-empresas-workbooks", listOf("memp-companies-opened-uf12"),
        LocalDate.parse("2026-05-01"), LocalDate.parse("2026-12-30"), setOf(NeedReason.REQUESTED),
    )
    override val retrievedAt: Instant = Instant.parse("2026-12-30T05:00:00Z")

    private val site = mapOf(PAGE to LINKS.toByteArray()) + mapOf(JUNE to june(), AUGUST to august(), OCTOBER to october()).mapKeys { "https://www.gov.br${it.key}" }
    private var changed = emptyMap<String, ByteArray>()

    override fun answer(request: SourceRequest) = request.uri.toString().let { changed[it] ?: site.getValue(it) }

    private fun read(vararg changes: Pair<String, ByteArray>): Interpretation {
        changed = changes.toMap().mapKeys { if (it.key == PAGE) PAGE else "https://www.gov.br${it.key}" }
        return service.interpret(fetch(service.plan(need).single()))
    }

    private fun only(bytes: ByteArray) = read(PAGE to link(OCTOBER, "Dados abertos - Mapa de Empresas - Outubro 2026").toByteArray(), OCTOBER to bytes)

    @Test
    fun `describes four measures for each state, and no national figure`() {
        val part = mapaDeEmpresas()
        assertEquals(4 * 27, part.series.size)
        assertTrue(part.series.all { it.dimensions.single().scheme == GeographyScheme.STATE.code })
        assertEquals("CC BY-ND 3.0", part.datasets.single().license)
        val kept = Portfolio().distributions.filter { it.datasetId == "memp-mapa-de-empresas" }.map { it.id }.toSet()
        assertEquals(setOf("workbooks", "files", "bulletins", "panel", "documentation").map { "memp-mapa-de-empresas-$it" }.toSet(), kept)
    }

    @Test
    fun `asks the page, then every workbook of the Mapa it links and no other`() {
        val asked = fetch(service.plan(need).single()).map { it.retrieval.requestUrl }
        assertEquals(listOf(PAGE, "https://www.gov.br$JUNE", "https://www.gov.br$AUGUST", "https://www.gov.br$OCTOBER"), asked)
    }

    @Test
    fun `reads each month from its own workbook, exactly as stored, whatever columns it has`() {
        val result = read()
        assertEquals(emptyList(), result.problems)
        assertEquals(listOf("2026-06-01 846 N3", "2026-08-01 859 O3", "2026-10-01 969 N3"), result.of("memp-companies-opened-uf12"))
        assertEquals(listOf("2026-06-01 428 O3", "2026-08-01 419 P3", "2026-10-01 453 O3"), result.of("memp-companies-closed-uf12"))
        assertEquals(listOf("2026-06-01 7456273 P21", "2026-08-01 7546975 Q21", "2026-10-01 7635237 P21"), result.of("memp-active-companies-uf35"))
        assertEquals("0", result.candidates.first { it.seriesId == "memp-companies-closed-uf33" }.value!!.toPlainString())
    }

    @Test
    fun `an opening time under review is missing, and those that counted branches are not read`() {
        val result = read()
        assertEquals(listOf("2026-08-01 MISSING R3", "2026-10-01 15.64188034188034 Q3"), result.of("memp-opening-time-uf12"))
        assertEquals(listOf("2026-08-01", "2026-10-01"), result.covers.filter { it.seriesId == "memp-opening-time-uf12" }.map { "${it.from}" })
        assertEquals(27 * (3 + 4 + 4), result.candidates.size)
    }

    @Test
    fun `of two workbooks for one month, reads the one generated last`() {
        val later = book("46326", "46340", OCTOBER_VALUES + ("12" to listOf("970", "453", "49479", "15")))
        val result = read(AUGUST to later)
        assertEquals(listOf("2026-06-01 846 N3", "2026-10-01 970 N3"), result.of("memp-companies-opened-uf12"))
    }

    @Test
    fun `refuses a count that is none, and a state that is missing or repeated, and reads the others`() {
        listOf("-", "1.5", "-1").forEach { bad ->
            val result = only(book("46326", "46330", OCTOBER_VALUES + ("35" to listOf("140816", bad, "7635237", "39.9"))))
            assertEquals(listOf("memp-mapa.value memp-companies-closed-uf35 2026-10-01"), result.problems.map { "${it.ruleId} ${it.seriesId} ${it.periodStart}" })
            assertEquals(27 * 4 - 1, result.candidates.size)
        }
        listOf(STATES.filter { it.first != "12" }, STATES + ("12" to "Acre"), STATES.map { if (it.first == "12") "12" to "Amapá" else it }).forEach { states ->
            val result = only(book("46326", "46330", OCTOBER_VALUES, states = states))
            assertEquals(MAPA_MEASURES.map { it.seriesId("12") }, result.problems.map { it.seriesId })
            assertEquals(26 * 4, result.candidates.size)
        }
    }

    @Test
    fun `refuses other columns, another sheet, a month that had not ended and what is no workbook`() {
        listOf(
            book("46326", "46330", OCTOBER_VALUES, header = HEADER.map { it.replace("Fechadas", "Baixadas") }),
            book("46326", "46330", OCTOBER_VALUES, header = HEADER.map { it.replace("dt_referencia", "data") }),
            book("46326", "46330", OCTOBER_VALUES, sheet = "Inova Simples"),
            book("46325", "46330", OCTOBER_VALUES),
            book("46326", "46326", OCTOBER_VALUES),
            "<html>Em manutenção</html>".toByteArray(),
        ).forEach { bytes ->
            val result = only(bytes)
            assertEquals(listOf("memp-mapa.layout"), result.problems.map { it.ruleId })
            assertTrue(result.candidates.isEmpty() && result.covers.isEmpty())
        }
        assertEquals(27 * (3 + 4), read(AUGUST to "<html>".toByteArray()).candidates.size)
    }

    @Test
    fun `a page without workbooks is a problem`() {
        val result = read(PAGE to "<html>Página não encontrada</html>".toByteArray())
        assertEquals(listOf("memp-mapa.page"), result.problems.map { it.ruleId })
        assertTrue(result.covers.isEmpty())
    }

    @Test
    fun `a missing value is not an observed one`() {
        assertTrue(read().candidates.all { (it.value == null) == (it.kind == ValueKind.MISSING) })
    }
}
