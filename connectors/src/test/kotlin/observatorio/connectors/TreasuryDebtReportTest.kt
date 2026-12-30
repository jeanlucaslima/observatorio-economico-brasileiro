package observatorio.connectors

import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import observatorio.knowledge.Severity
import observatorio.source.Interpretation
import observatorio.source.NeedReason
import observatorio.source.SourceRequest
import observatorio.source.SourceService
import observatorio.source.SourceServiceContract
import observatorio.source.SyncNeed

private val NUMBER = Regex("""-?\d+(\.\d+)?(E-?\d+)?""")
private val NAMES = listOf("Jan", "Fev", "Mar", "Abr", "Mai", "Jun", "Jul", "Ago", "Set", "Out", "Nov", "Dez")

/** One sheet as rows of cells from column A, by row number. Null is an empty cell. */
private typealias Rows = Map<Int, List<String?>>

private fun xml(rows: Rows) = rows.toSortedMap().entries.joinToString("") { (row, cells) ->
    """<row r="$row">${cells.mapIndexedNotNull { i, v -> v?.let { "${Xlsx.columnLetters(i + 1)}$row".let { ref -> if (NUMBER.matches(v)) number(ref, v) else text(ref, v) } } }.joinToString("")}</row>"""
}

private fun months(from: String, count: Int) = (0L until count).map { YearMonth.parse(from).plusMonths(it) }
private fun YearMonth.header() = "${NAMES[monthValue - 1]}/${"%02d".format(year % 100)}"
private fun serial(day: LocalDate) = ChronoUnit.DAYS.between(LocalDate.of(1899, 12, 30), day).toString()

private fun table(title: String, unit: String, rows: Rows): Rows = mapOf(2 to listOf(title), 3 to listOf("            ", null, unit)) + rows

/** The composition tables. The first month has the values of December 2000 in the October 2026 edition. */
private fun composition(title: String, from: String) = table(
    title, "(R\$ Bilhões)",
    mapOf(
        5 to listOf("Mês", "Prefixado", null, "Índice Preços", null, "Taxa Flutuante", null, "Câmbio", null, "Demais", null, "Total"),
        7 to listOf(serial(YearMonth.parse(from).atDay(1)), "75.399299999999997", "0.11536723117047852", "30.315819999999999", "4.6385738515644259E-2", "290.88476000000003", "0.44507799609398452", "256.60066729339997", "0.39262046865337902", "0.35852000000000001", "5.4856556651374693E-4", "653.55906729339995", "0.99999999999999989"),
        8 to listOf(serial(YearMonth.parse(from).plusMonths(1).atDay(1)), "50", "0.5", "10", "0.1", "20", "0.2", "20", "0.2", "0", "0", "100", "1"),
    ),
)

/** Until May 2018, with the two restated months as text and the others as the first or the last day of the month. */
private val HOLDERS = table(
    "ANEXO 2.7- DETENTORES DOS TÍTULOS PÚBLICOS FEDERAL - DPMFi", "(R\$ Bilhões)",
    mapOf(5 to listOf("Mês", "Instituições Financeiras 1", null, "Fundos de Investimento 2", null, "Previdência 3", null, "Não-residentes 4", null, "Tesouro Direto", null, "Governo 5", null, "Seguradoras 6", null, "Outros 7", null, "Total ", null)) +
        months("2007-01", 137).mapIndexed { i, month ->
            val label = if (month.toString() in setOf("2018-03", "2018-04")) "${month.header().lowercase()}*" else serial(if (month.year < 2015) month.atDay(1) else month.atEndOfMonth())
            val government = if (month < YearMonth.of(2010, 12)) listOf("0", "0") else listOf("10", "0.1")
            val others = if (month < YearMonth.of(2010, 12)) listOf("20", "0.2") else listOf("10", "0.1")
            6 + i to listOf(label, "30", "0.3", "20", "0.2", "15", "0.15", "5", "0.05", "5", "0.05") + government + listOf("5", "0.05") + others + listOf("100", "1")
        } + (145 to listOf("1 Inclui a carteira própria de bancos comerciais.")),
)

private val TERMS = listOf("Mês", "Até 12 meses", null, "De 1 a 2 anos", null, "De 2 a 3 anos", null, "De 3 a 4 anos", null, "De 4 a 5 anos", null, "Acima de 5 anos", null, "Total")
private fun terms(day: String, unknown: Boolean = false) =
    listOf(serial(LocalDate.parse(day))) + if (unknown) List(14) { "N/D" } else listOf("30", "0.3", "20", "0.2", "10", "0.1", "10", "0.1", "10", "0.1", "20", "0.2", "100", "1")

private val MATURITIES = table(
    "ANEXO 3.1 - VENCIMENTOS DA DPF", "(R\$ Bilhões)",
    mapOf(5 to listOf("DPF"), 7 to TERMS, 23 to listOf("DPMFi"), 25 to TERMS, 27 to terms("1999-12-01"), 28 to terms("2000-01-01"), 30 to listOf("DPFe"), 32 to TERMS, 34 to terms("2006-01-01", true)) +
        months("2006-01", 12).mapIndexed { i, month -> 9 + i to terms("$month-01", unknown = month.monthValue < 11) } + (36 to listOf("Obs.: A partir de janeiro de 2010.")),
)

private val TERM_HEADER = listOf(null) + months("1999-12", 84).map { it.header() }
private fun line(label: String, count: Int, value: String) = listOf(label) + List(count) { value }

private val AVERAGE_TERM = table(
    "ANEXO 3.8 -  PRAZO MÉDIO DA DPF, POR INDEXADOR", "(Anos)",
    mapOf(
        5 to TERM_HEADER,
        // December 2005, and then nothing until November 2006.
        7 to listOf("DPF") + List(72) { null } + "2.7744360826399141" + List(10) { null } + "2.9566666666666666", 9 to line("   DPMFi ", 84, "2.2608333333333333"),
        10 to line("     Prefixados", 84, "0.5"), 11 to line("     Índice de Preços", 84, "5.25"), 12 to line("    Taxa Flutuante", 84, "2.5"), 13 to line("     Câmbio", 84, "2"), 14 to line("     Demais", 84, "1"),
        16 to listOf("   DPFe") + List(72) { null } + "5.4970819128760944", 17 to line("   Dívida Mobiliária", 84, "6"), 21 to line("     Reestruturada 1", 84, "6"), 22 to line("     Demais", 84, "7"),
        24 to listOf("1 Títulos de renegociação anteriores ao Plano Brady."),
    ),
)

/** The months before 2014 follow another method. Two of them come again by the new one, marked with a footnote. */
private val AVERAGE_LIFE = table(
    "ANEXO 3.10 -  VIDA MÉDIA DA DPF", "(Anos)",
    mapOf(
        5 to listOf(null, "Dez/05", "Nov/06", "Dez/122", "Dez/132", "Jan/14", "Fev/14"), 7 to listOf("DPF", "4.6", "4.9", "6", "6.1", "6.2", "6.3"), 8 to listOf(" "), 9 to listOf("  DPMFi", "3.3", "3.8", "5", "5.1", "5.2", "5.3"),
        10 to line("     Prefixado", 6, "1"), 16 to listOf("  DPFe", "11.5", "13.1", "12", "12.1", "12.2", "12.3"), 17 to line("  Dívida Mobiliária", 6, "1"),
    ),
)

private val COST = table(
    "ANEXO 4.2 -  CUSTO MÉDIO DA DPF, ACUMULADO NOS ÚLTIMOS 12 MESES ", "(% a.a.)",
    mapOf(
        5 to listOf(null, "Dez/05", "Jan/06"), 7 to listOf("DPF", "14.16514731735899", "14.105249618768658"), 9 to line("   DPMFi", 2, "16.9"), 10 to line("       LFT", 2, "19.3"), 11 to line("       LTN", 2, "17.8"),
        12 to line("       NTN-B", 2, "14.3"), 16 to line("       NTN-F", 2, "17.1"), 19 to line("       Demais", 2, "4"), 21 to listOf("   DPFe", "-4.7003914663739543", "-7.5537482426989433"), 28 to line("   Dívida Contratual ", 2, "N/D"),
    ),
)

/** One column per month until December 2020, and then three. */
private val COST_OF_ISSUES = table(
    "ANEXO 4.3 -  CUSTO MÉDIO DAS EMISSÕES EM OFERTA PÚBLICA DA DPMFi NOS ÚLTIMOS 12 MESES", "(% a.a.)",
    mapOf(
        5 to listOf(null, null) + months("2021-01", 36).flatMap { listOf(it.header(), null, null) }, 6 to listOf(null, "Dez/20") + List(36) { listOf("Taxa média", "Variação do\nIndexador", "CME") }.flatten(),
        7 to listOf("   DPMFi", "4.44") + List(36) { listOf(null, null, "4.6700585393000003") }.flatten(), 11 to listOf("       NTN-B1", null) + List(105) { null } + listOf("5.9", "3.5", "9.6764116156999993"),
    ) + listOf("       LTN", "       NTN-F", "       NTN-B").mapIndexed { i, label -> 8 + i to listOf(label, "4") + List(36) { listOf("3.5", "0", "3.6") }.flatten() } +
        (12 to listOf("       LFT", "4") + List(36) { listOf("0.1", "2", "2.1") }.flatten()),
)

private val SHEETS: Map<String, Rows> = mapOf(
    "2.4" to composition("ANEXO 2.4 - COMPOSIÇÃO DA DPF", "2000-12"), "2.5" to composition("ANEXO 2.5 - COMPOSIÇÃO DA DPMFi ", "1999-12"), "2.7" to HOLDERS, "3.1" to MATURITIES,
    "3.8" to AVERAGE_TERM, "3.10" to AVERAGE_LIFE, "4.2" to COST, "4.3" to COST_OF_ISSUES,
)

private fun annexes(sheets: Map<String, Rows> = SHEETS) = sheetsWorkbook(sheets.mapValues { xml(it.value) })

private fun zip(vararg files: Pair<String, ByteArray>, charset: Charset = Charsets.UTF_8): ByteArray = ByteArrayOutputStream().also { out ->
    ZipOutputStream(out, charset).use { zip -> files.forEach { (name, content) -> zip.putNextEntry(ZipEntry(name)); zip.write(content) } }
}.toByteArray()

/** [SHEETS] with row [row] of [sheet] changed. */
private fun changed(sheet: String, row: Int, change: (List<String?>) -> List<String?>) = SHEETS + (sheet to SHEETS.getValue(sheet).let { it + (row to change(it[row].orEmpty())) })

private const val ANNEX = "https://thot-arquivos.tesouro.gov.br/publicacao-anexo/29772"

/** The links of the report's page as it was on 2026-12-30, without the rest of the page. */
private val PAGE = """<html><body>
    <a target="_blank" class="download" href="https://thot-arquivos.tesouro.gov.br/publicacao/56354">Baixar</a><ul class="anexos"><li>
    <a href="$ANNEX" title="Anexo RMD_Outubro_26.zip">Anexo RMD_Outubro_26.zip</a>
    <a class="tooltip-toggle" aria-label="Download" href="$ANNEX" title="Anexo RMD_Outubro_26.zip"><i></i></a></li><li>
    <a href="https://thot-arquivos.tesouro.gov.br/publicacao-anexo/29773" title="Apresentação-RMD Outubro26.pdf">Apresentação-RMD Outubro26.pdf</a></li></ul></body></html>"""

class RmdServiceTest : SourceServiceContract() {
    override val service: SourceService = Portfolio().services.filterIsInstance<RmdService>().single()
    override val need = SyncNeed("stn-rmd", "stn-rmd-publication", listOf("stn-rmd-2.4-fixed-rate"), LocalDate.parse("1999-12-01"), LocalDate.parse("2026-12-30"), setOf(NeedReason.REQUESTED))
    override val retrievedAt: Instant = Instant.parse("2026-12-30T04:00:00Z")
    private var page = PAGE
    private var attachment = zip("Anexo RMD_Outubro_26.xlsx" to annexes())

    override fun answer(request: SourceRequest) = if (request.uri.toString() == ANNEX) attachment else page.toByteArray()

    private fun read(sheets: Map<String, Rows>? = null): Interpretation {
        sheets?.let { attachment = zip("a.xlsx" to annexes(it)) }
        return service.interpret(fetch(service.plan(need).single()))
    }

    private fun Interpretation.values(series: String) = candidates.filter { it.seriesId == "stn-rmd-$series" }.associate { it.period.start.toString().take(7) to it.value!!.toPlainString() }
    private fun Interpretation.locators(series: String) = candidates.filter { it.seriesId == "stn-rmd-$series" }.map { it.evidence.single().locator }

    @Test
    fun `asks the report's page for the annexes, whatever part of the history is wanted`() {
        val group = service.plan(need.copy(from = LocalDate.parse("2026-11-01"))).single()
        assertEquals(69, group.seriesIds.size)
        val base = "https://www.tesourotransparente.gov.br/publicacoes/relatorio-mensal-da-divida-rmd"
        assertEquals(listOf(base), group.requests.map { it.uri.toString() })
        assertEquals(listOf(base, ANNEX), fetch(group).map { it.retrieval.requestUrl })
    }

    @Test
    fun `reads amounts and shares by month, exactly as stored, and says where`() {
        val result = read()
        assertEquals(emptyList(), result.problems)
        assertEquals(mapOf("2000-12" to "75.399299999999997", "2001-01" to "50"), result.values("2.4-fixed-rate"))
        assertEquals(mapOf("2000-12" to "0.046385738515644259", "2001-01" to "0.1"), result.values("2.4-inflation-linked-share"))
        assertEquals(listOf("2.4!E7", "2.4!E8"), result.locators("2.4-inflation-linked-share"))
        assertEquals(setOf("1999-12", "2000-01"), result.values("2.5-floating-rate").keys)
        val last = result.candidates.last { it.seriesId == "stn-rmd-2.4-fixed-rate" }
        assertEquals("2001-01-01" to "2001-01-31", last.period.start.toString() to last.period.end.toString())
        assertEquals(LocalDate.parse("2000-12-01") to LocalDate.parse("2001-01-01"), result.covers.single { it.seriesId == "stn-rmd-2.4-fixed-rate" }.let { it.from to it.to })
        val units = Portfolio().series.filter { it.datasetId == "stn-rmd" }.associate { it.id.removePrefix("stn-rmd-") to it.unit.code }
        assertEquals(
            listOf("brl-billion", "fraction-of-total", "brl-billion", "years", "years", "percent-per-year", "percent-per-year"),
            listOf("2.4-fixed-rate", "2.4-fixed-rate-share", "3.1-dpf-within-12-months", "3.8-dpf", "3.10-dpf", "4.2-dpf", "4.3-dpmfi").map(units::get),
        )
    }

    @Test
    fun `reads holders through the restated months, and the government only from when it is a group`() {
        val result = read()
        val banks = result.values("2.7-financial-institutions")
        assertEquals(Triple(137, "2007-01", "2018-05"), Triple(banks.size, banks.keys.first(), banks.keys.last()))
        assertEquals("2.7!B140", result.locators("2.7-financial-institutions")[134])
        assertEquals("2010-12" to "10", result.values("2.7-government").entries.first().toPair())
    }

    @Test
    fun `tells the maturities of each debt apart, and takes N-D as no value`() {
        val result = read()
        assertEquals(mapOf("2006-11" to "0.3", "2006-12" to "0.3"), result.values("3.1-dpf-within-12-months-share"))
        assertEquals(mapOf("1999-12" to "30", "2000-01" to "30"), result.values("3.1-dpmfi-within-12-months"))
        assertEquals(listOf("3.1!M27", "3.1!M28"), result.locators("3.1-dpmfi-over-5-years-share"))
    }

    @Test
    fun `reads tables with a column per month, leaving empty cells empty and older methods out`() {
        val result = read()
        assertEquals(mapOf("2005-12" to "2.7744360826399141", "2006-11" to "2.9566666666666666"), result.values("3.8-dpf"))
        assertEquals(listOf("3.8!BV7", "3.8!CG7"), result.locators("3.8-dpf"))
        assertEquals(mapOf("2014-01" to "6.2", "2014-02" to "6.3"), result.values("3.10-dpf"))
        assertEquals("-4.7003914663739543", result.values("4.2-dpfe")["2005-12"])
        assertEquals(36, result.values("4.3-dpmfi").size)
        assertEquals("4.3!E7", result.locators("4.3-dpmfi").first())
        assertEquals("3.6", result.values("4.3-dpmfi-ltn")["2021-01"])
        assertEquals(mapOf("2023-12" to "9.6764116156999993"), result.values("4.3-dpmfi-ntn-b1"))
    }

    @Test
    fun `without exactly one link to a ZIP of annexes nothing is read`() {
        listOf(PAGE.replace("Anexo RMD_Outubro_26.zip", "Tabelas.pdf"), PAGE.replace("Apresentação-RMD Outubro26.pdf", "Anexo RMD_Setembro_26.zip"), "<html>Em manutenção</html>").forEach {
            page = it
            val result = read()
            assertEquals(0 to 0, result.candidates.size to result.covers.size)
            assertContains(result.problems.single().message, "Expected one ZIP")
        }
    }

    @Test
    fun `reads a ZIP whose names are in an old code page, with other files beside the workbook`() {
        attachment = zip("Anexo RMD_Março_26.xlsx" to annexes(), "Leia-me.txt" to ByteArray(3), charset = Charsets.ISO_8859_1)
        assertEquals(emptyList(), read().problems)
    }

    @Test
    fun `refuses a ZIP without exactly one readable workbook, or with too much in it`() {
        val book = annexes()
        mapOf(
            "2 workbooks" to zip("a.xlsx" to book, "b.xlsx" to book), "0 workbooks" to zip("a.pdf" to book), "0 workbooks " to book.copyOf(),
            "unzips to more than" to zip("a.xlsx" to ByteArray((32 shl 20) + 1)), "more than 8 files" to zip(*Array(9) { "$it.txt" to ByteArray(1) }),
            "Not a ZIP" to zip("a.xlsx" to book).copyOf(5000), "Not a zip" to zip("a.xlsx" to "nothing".toByteArray()),
        ).forEach { (reason, bytes) ->
            attachment = bytes
            val result = read()
            assertEquals(0 to 0, result.candidates.size to result.covers.size, reason)
            assertEquals(Severity.ERROR, result.problems.single().severity)
            if (reason != "0 workbooks ") assertContains(result.problems.single().message, reason)
        }
    }

    @Test
    fun `an annex that is not what we expect is left out whole, and the others are read`() {
        val gap = SHEETS.getValue("2.4") - 8 + (8 to SHEETS.getValue("2.4").getValue(8).let { listOf(serial(LocalDate.parse("2001-02-01"))) + it.drop(1) })
        val swapped = listOf(7, 8).fold(SHEETS.getValue("2.4")) { rows, row -> rows + (row to rows.getValue(row).let { listOf(it[0]) + it.drop(1).chunked(2).flatMap { pair -> pair.reversed() } }) }
        listOf(
            "2.4" to changed("2.4", 3) { listOf("(R\$ Milhões)") }, "2.4" to changed("2.4", 2) { listOf("ANEXO 2.4 - COMPOSIÇÃO DA DPMFi") }, "2.4" to SHEETS - "2.4", "2.4" to SHEETS + ("2.4" to gap),
            "2.4" to SHEETS + ("2.4" to swapped), "4.2" to changed("4.2", 5) { listOf(null, "Dez/05", "Fev/06") }, "4.2" to changed("4.2", 5) { listOf(null, "Jan/06", "Fev/06") },
            "3.10" to changed("3.10", 5) { it.dropLast(1) + "Mar/14" }, "4.3" to changed("4.3", 6) { row -> row.map { if (it == "CME") "Prazo" else it } },
            "3.1" to SHEETS + ("3.1" to SHEETS.getValue("3.1") - 30),
        ).forEach { (sheet, sheets) ->
            val result = read(sheets)
            val lines = RMD_TABLES.single { it.sheet == sheet }.lines.map { it.seriesId }.toSet()
            assertEquals(lines, result.problems.map { it.seriesId }.toSet())
            assertTrue(result.problems.all { it.ruleId == "stn-rmd.layout" && it.severity == Severity.ERROR })
            assertEquals(emptyList(), result.candidates.filter { it.seriesId in lines })
            assertEquals(RMD_TABLES.flatMap { it.lines }.size - lines.size, result.covers.size)
        }
    }

    @Test
    fun `a renamed line is not read, and the others are`() {
        val row = read(changed("4.2", 11) { listOf("       LTN-A") + it.drop(1) })
        assertEquals(listOf("stn-rmd.line" to "stn-rmd-4.2-dpmfi-ltn", "stn-rmd.unknown-line" to null), row.problems.map { it.ruleId to it.seriesId })
        assertEquals(0 to 2, row.values("4.2-dpmfi-ltn").size to row.values("4.2-dpmfi-lft").size)

        val column = read(changed("2.4", 5) { cells -> cells.map { if (it == "Câmbio") "Cambial" else it } })
        assertEquals(listOf("stn-rmd-2.4-exchange-rate-linked", "stn-rmd-2.4-exchange-rate-linked-share", null), column.problems.map { it.seriesId })
        assertEquals(listOf(Severity.ERROR, Severity.ERROR, Severity.WARNING), column.problems.map { it.severity })
        assertEquals(2, column.values("2.4-fixed-rate").size)
    }

    @Test
    fun `an empty cell is no value, and a text in place of a number is a problem of its month`() {
        val empty = read(changed("4.2", 7) { listOf("DPF", null, "14.1") })
        assertEquals(emptyList(), empty.problems)
        assertEquals(mapOf("2006-01" to "14.1"), empty.values("4.2-dpf"))

        val damaged = read(changed("4.2", 7) { listOf("DPF", "14.1", "#REF!") })
        assertEquals(listOf("stn-rmd-4.2-dpf" to LocalDate.parse("2006-01-01")), damaged.problems.map { it.seriesId to it.periodStart })
    }

    @Test
    fun `reports amounts that do not add up and shares that are not theirs`() {
        val result = read(changed("2.4", 8) { it.toMutableList().also { cells -> cells[1] = "51" } })
        assertEquals(listOf("stn-rmd.sum", "stn-rmd.share"), result.problems.map { it.ruleId })
        assertTrue(result.problems.all { it.severity == Severity.WARNING && "2001-01" in it.message })
        assertEquals("51", result.values("2.4-fixed-rate")["2001-01"])
    }
}
