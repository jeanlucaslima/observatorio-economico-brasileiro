package observatorio.connectors

import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.LocalDate
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import observatorio.knowledge.ValueKind
import observatorio.source.Interpretation
import observatorio.source.NeedReason
import observatorio.source.SourceRequest
import observatorio.source.SourceService
import observatorio.source.SourceServiceContract
import observatorio.source.SyncNeed

private const val SITE = "https://www.gov.br/previdencia/pt-br/assuntos/previdencia-social"
private const val PAGE = "$SITE/Dados-estatisticos-previdencia-social-e-inss/anuarios-da-previdencia-social"
private const val ZIP_2024 = "$SITE/arquivos/aeps_2024.zip"
private const val ZIP_2025 = "$SITE/arquivos/aeps_2025-1.zip"

private fun link(address: String) = """<a data-mce-style="" href="$address" title="">Download de tabelas</a>"""

private val LINKS = listOf(
    ZIP_2025, ZIP_2024, "$SITE/arquivos/aeps-2019-html-2.zip", "$SITE/arquivos/aeps_supl_historico_2023.zip", "$SITE/arquivos/aeat_2025.zip",
    "https://www.gov.br/previdencia/pt-br/outros/imagens/2019/04/AEPS-2017-04-17.zip",
).joinToString("", transform = ::link)

private val MONTH_NAMES = listOf("Janeiro", "Fevereiro", "Março", "Abril", "Maio", "Junho", "Julho", "Agosto", "Setembro", "Outubro", "Novembro", "Dezembro")

/** Made up: every value is the row times a hundred, plus the month. */
private fun made(row: Int, month: Int) = "${row * 100 + month}"

/** One table as the yearbook lays it out, with made-up values. */
private fun book(
    measure: AepsMeasure, states: Boolean, year: Int, header: String = measure.header, labels: List<String> = if (states) AEPS_PLACE_LABELS else AEPS_GROUP_LABELS,
    value: (Int, Int) -> String = ::made,
): ByteArray {
    val number = if (states) measure.byState else measure.byGroup
    val grouping = if (states) "segundo as Grandes Regiões e Unidades da Federação" else "segundo os grupos de espécies"
    val first = if (states) "GRANDES REGIÕES E UNIDADES DA FEDERAÇÃO" else "GRUPOS DE ESPÉCIES"
    fun half(start: Int): String {
        fun row(index: Int, cells: String) = """<row r="$index">$cells</row>"""
        val months = (0..5).joinToString("") { text("${'B' + it}5", MONTH_NAMES[start + it] + if (start + it == 7) "(2)" else "") }
        val lines = labels.mapIndexed { i, label ->
            val r = i + 6
            row(r, text("A$r", if (label == "Salário-Maternidade") "$label(1)" else label) + (0..5).joinToString("") {
                val cell = value(r, start + it + 1)
                if (cell.toBigDecimalOrNull() == null) text("${'B' + it}$r", cell) else number("${'B' + it}$r", cell)
            })
        }
        return row(2, text("A2", "$number - ${measure.subject}, $grouping - $year")) + row(4, text("A4", first) + text("B4", header.replace("(R$ ", "(R$\n"))) +
            row(5, months) + lines.joinToString("") + row(47, text("A47", "FONTE: DATAPREV, SUB, SINTESE."))
    }
    val name = "${year % 100}${if (states) measure.stateFile else measure.groupFile}"
    return sheetsWorkbook(mapOf(name to half(0), "$name 2" to half(6)))
}

private fun tables(year: Int): Map<String, ByteArray> = AEPS_MEASURES.flatMap { measure ->
    listOf(false, true).map { states -> "AEPS $year/SEÇÃO I/${year % 100}${if (states) measure.stateFile else measure.groupFile}.xlsx" to book(measure, states, year) }
}.toMap()

private fun zip(entries: Map<String, ByteArray>): ByteArray = ByteArrayOutputStream().also { out ->
    ZipOutputStream(out).use { zip ->
        entries.forEach { (name, bytes) ->
            // A fixed time, so that the same entries give the same bytes.
            zip.putNextEntry(ZipEntry(name).apply { time = 0 })
            zip.write(bytes)
        }
    }
}.toByteArray()

class PrevidenciaServiceTest : SourceServiceContract() {
    override val service: SourceService = Portfolio().services.filterIsInstance<PrevidenciaService>().single()
    override val need = SyncNeed(
        "mps-aeps", "mps-aeps-tables", listOf("mps-benefits-emitted-count-total"),
        LocalDate.parse("2024-01-01"), LocalDate.parse("2026-12-30"), setOf(NeedReason.REQUESTED),
    )
    override val retrievedAt: Instant = Instant.parse("2026-12-30T05:00:00Z")

    private val site by lazy { mapOf(PAGE to LINKS.toByteArray(), ZIP_2024 to zip(tables(2024)), ZIP_2025 to zip(tables(2025))) }
    private var changed = emptyMap<String, ByteArray>()

    override fun answer(request: SourceRequest) = request.uri.toString().let { changed[it] ?: site.getValue(it) }

    private fun read(vararg changes: Pair<String, ByteArray>): Interpretation {
        changed = changes.toMap()
        return service.interpret(fetch(service.plan(need).single()))
    }

    /** Only the yearbook of 2025, with one of its tables replaced, or left out if [bytes] is null. */
    private fun with(file: String, bytes: ByteArray?): Interpretation {
        val entries = tables(2025).toMutableMap()
        val key = entries.keys.single { it.endsWith("/25$file.xlsx") }
        if (bytes == null) entries.remove(key) else entries[key] = bytes
        return read(PAGE to link(ZIP_2025).toByteArray(), ZIP_2025 to zip(entries))
    }

    private fun Interpretation.value(series: String, month: String) =
        candidates.single { it.seriesId == series && "${it.period.start}" == "$month-01" }

    @Test
    fun `describes twelve groups for Brazil and the total of each state, in four measures`() {
        val part = previdencia()
        assertEquals(4 * (12 + 27), part.series.size)
        assertEquals(4 * 12, part.indicators.size)
        assertEquals("CC BY-ND 3.0", part.datasets.single().license)
        assertEquals(33, AEPS_GROUP_LABELS.size)
        assertEquals(33, AEPS_PLACE_LABELS.size)
        AEPS_KINDS.forEach { assertEquals(it.path.substringAfterLast('/'), AEPS_GROUP_LABELS[it.row - 6]) }
    }

    @Test
    fun `asks the page, then the zips of spreadsheets it links from 2018 on and no other`() {
        assertEquals(listOf(PAGE, ZIP_2025, ZIP_2024), fetch(service.plan(need).single()).map { it.retrieval.requestUrl })
    }

    @Test
    fun `reads each group and state where the tables have them`() {
        val result = read()
        assertEquals(emptyList(), result.problems)
        assertEquals(2 * 12 * 4 * (12 + 27), result.candidates.size)
        val total = result.value("mps-benefits-emitted-count-total", "2025-01")
        assertEquals("601", total.value!!.toPlainString())
        assertEquals("25SB07.xlsx!25SB07!B6", total.evidence.single().locator)
        assertEquals("25SB07.xlsx!25SB07 2!G6", result.value("mps-benefits-emitted-count-total", "2025-12").evidence.single().locator)
        assertEquals("1808", result.value("mps-benefits-emitted-value-maternity", "2024-08").value!!.toPlainString())
        assertEquals("3303", result.value("mps-benefits-granted-value-amparos-elderly", "2024-03").value!!.toPlainString())
        // Rondônia follows Brazil and the North, and the Federal District ends the table.
        assertEquals("801", result.value("mps-benefits-granted-count-total-uf11", "2025-01").value!!.toPlainString())
        assertEquals("25SB17.xlsx!25SB17!B38", result.value("mps-benefits-emitted-value-total-uf53", "2025-01").evidence.single().locator)
    }

    @Test
    fun `a zero is a value, a dash is none, and anything else is refused`() {
        val measure = AEPS_MEASURES.first()
        val result = with("SB07", book(measure, false, 2025) { row, month ->
            if (month != 1) made(row, month) else when (row) {
                6 -> "0"
                7 -> "-"
                8 -> "..."
                9 -> "-1"
                13 -> "1.5"
                else -> made(row, month)
            }
        })
        assertEquals("0", result.value("mps-benefits-emitted-count-total", "2025-01").value!!.toPlainString())
        assertEquals(ValueKind.MISSING, result.value("mps-benefits-emitted-count-rgps", "2025-01").kind)
        assertEquals(
            listOf("previdenciary", "retirements", "survivor-pensions").map { "mps-aeps.value mps-benefits-emitted-count-$it 2025-01-01" },
            result.problems.map { "${it.ruleId} ${it.seriesId} ${it.periodStart}" },
        )
    }

    @Test
    fun `refuses a table of another layout or year, and reads the others`() {
        val measure = AEPS_MEASURES.first()
        val all = 12 * 4 * (12 + 27)
        listOf(
            null,
            book(measure, false, 2025, header = "QUANTIDADE DE BENEFÍCIOS"),
            book(measure, false, 2025, labels = AEPS_GROUP_LABELS.map { if (it == "Idoso") "Idosos" else it }),
            book(measure, false, 2025, labels = AEPS_GROUP_LABELS.take(3) + "Nova linha" + AEPS_GROUP_LABELS.drop(3)),
            book(AEPS_MEASURES[2], false, 2025),
            book(measure, false, 2026),
            "<html>".toByteArray(),
        ).forEach { bytes ->
            val result = with("SB07", bytes)
            assertEquals(listOf("mps-aeps.layout"), result.problems.map { it.ruleId })
            assertEquals(all - 12 * 12, result.candidates.size)
            assertTrue(result.covers.none { it.seriesId == "mps-benefits-emitted-count-total" })
        }
        val states = with("SB16", book(measure, true, 2025, labels = AEPS_PLACE_LABELS.map { if (it == "Acre") "Amapá" else it }))
        assertEquals(listOf("mps-aeps.layout"), states.problems.map { it.ruleId })
        assertEquals(all - 27 * 12, states.candidates.size)
    }

    @Test
    fun `what is no zip, and a page without zips, are problems`() {
        val broken = read(ZIP_2025 to "<html>Em manutenção</html>".toByteArray())
        assertEquals(listOf("mps-aeps.zip"), broken.problems.map { it.ruleId })
        assertEquals(12 * 4 * (12 + 27), broken.candidates.size)
        val empty = read(PAGE to "<html>Página não encontrada</html>".toByteArray())
        assertEquals(listOf("mps-aeps.page"), empty.problems.map { it.ruleId })
        assertTrue(empty.covers.isEmpty())
    }
}
