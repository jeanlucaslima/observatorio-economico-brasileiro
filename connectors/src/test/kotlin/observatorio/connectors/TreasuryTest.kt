package observatorio.connectors

import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.LocalDate
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import observatorio.knowledge.Retrieval
import observatorio.knowledge.Severity
import observatorio.source.Artifact
import observatorio.source.NeedReason
import observatorio.source.SourceRequest
import observatorio.source.SourceService
import observatorio.source.SourceServiceContract
import observatorio.source.SyncNeed

private const val HEAD = """<?xml version="1.0" encoding="UTF-8"?>"""
private const val MAIN = """xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main""""
private const val OFFICE = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"

internal fun text(ref: String, value: String) = """<c r="$ref" t="inlineStr"><is><t xml:space="preserve">${value.replace("&", "&amp;").replace("<", "&lt;")}</t></is></c>"""

internal fun number(ref: String, value: String, style: Int = 0) = """<c r="$ref" s="$style"><v>$value</v></c>"""

/**
 * A workbook laid out as the Treasury's table 1.1: title, unit, months from January 1997 in row 5 as dates, labels in column A
 * with their footnote marks and double spaces. [cells] gives the values of each line by its number, one per month.
 */
private fun workbook(
    cells: Map<String, List<String?>>, months: List<Int> = listOf(35431, 35462, 35490), unit: String = "R\$ Milhões - Valores Correntes ", sheet: String = "1.1",
    labels: (RtnLine) -> String = { it.label.replace(" ", "  ") + if (it.code == "1") " 1/" else "" }, extra: String = "",
): ByteArray {
    val columns = listOf("B", "C", "D")
    val rows = StringBuilder()
    rows.append("""<row r="1">${text("A1", "Voltar")}</row><row r="2">${text("A2", "Tabela 1.1. Resultado Primário do Governo Central - Brasil - Mensal - Resumida")}</row>""")
    rows.append("""<row r="3">${text("A3", unit)}</row>""")
    rows.append("""<row r="5">${text("A5", "Discriminação")}${months.mapIndexed { i, serial -> number("${columns[i]}5", serial.toString(), 1) }.joinToString("")}</row>""")
    RTN_LINES.forEachIndexed { i, line ->
        val row = 6 + i
        val values = cells[line.code] ?: listOf("1", "1", "1")
        rows.append("""<row r="$row">${text("A$row", labels(line))}${values.mapIndexed { m, v -> if (v == null) """<c r="${columns[m]}$row" s="2"/>""" else number("${columns[m]}$row", v) }.joinToString("")}</row>""")
    }
    val last = 6 + RTN_LINES.size
    rows.append("""<row r="$last">${text("A$last", "8. RESULTADO PRIMÁRIO DO GOVERNO CENTRAL - ABAIXO DA LINHA (5 + 6 + 7)")}${number("B$last", "9")}</row>$extra""")
    rows.append("""<row r="${last + 3}">${text("A${last + 3}", "Obs.: Dados sujeitos à alteração.")}</row><row r="${last + 4}">${text("A${last + 4}", "1/ Apurado pelo conceito de caixa.")}</row>""")
    return sheetWorkbook(sheet, rows.toString())
}

/** A workbook with one sheet, whose rows are given as XML. Style 1 is a date, style 2 a number format on an empty cell. */
internal fun sheetWorkbook(sheet: String, rows: String) = sheetsWorkbook(mapOf(sheet to rows))

/** The same with several sheets, by name. */
internal fun sheetsWorkbook(sheets: Map<String, String>): ByteArray {
    fun relationships(vararg items: Pair<String, String>) = """$HEAD<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""" +
        items.mapIndexed { i, (type, target) -> """<Relationship Id="rId${i + 1}" Type="$OFFICE/$type" Target="$target"/>""" }.joinToString("") + "</Relationships>"
    val parts = mapOf(
        "[Content_Types].xml" to "$HEAD<Types/>",
        "_rels/.rels" to relationships("officeDocument" to "xl/workbook.xml"),
        "xl/workbook.xml" to """$HEAD<workbook $MAIN xmlns:r="$OFFICE"><sheets>${sheets.keys.mapIndexed { i, name -> """<sheet name="$name" sheetId="${i + 1}" r:id="rId${i + 1}"/>""" }.joinToString("")}</sheets></workbook>""",
        "xl/_rels/workbook.xml.rels" to relationships(*sheets.keys.mapIndexed { i, _ -> "worksheet" to "worksheets/sheet${i + 1}.xml" }.toTypedArray(), "styles" to "styles.xml"),
        "xl/styles.xml" to """$HEAD<styleSheet $MAIN><cellXfs count="3"><xf numFmtId="0"/><xf numFmtId="17"/><xf numFmtId="4"/></cellXfs></styleSheet>""",
    ) + sheets.values.mapIndexed { i, rows -> "xl/worksheets/sheet${i + 1}.xml" to "$HEAD<worksheet $MAIN><sheetData>$rows</sheetData></worksheet>" }
    return ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { zip -> parts.forEach { (name, content) -> zip.putNextEntry(ZipEntry(name)); zip.write(content.toByteArray()) } }
    }.toByteArray()
}

private const val ATTACHMENT = "https://thot-arquivos.tesouro.gov.br/publicacao-anexo/30134"

/** The links of the bulletin's page as it was on 2026-12-30, without the rest of the page. */
private val PAGE = """<html><body><ul>
    <li><a href="https://thot-arquivos.tesouro.gov.br/publicacao-anexo/30132" target="_blank"><span>Boletim RTN nov26.pdf</span></a></li>
    <li><a href="$ATTACHMENT" target="_blank"> <span>serie_historica_nov26.xlsx</span> </a></li>
    <li><a href="https://thot-arquivos.tesouro.gov.br/publicacao-anexo/30135">Sumário Executivo.pdf</a></li></ul></body></html>"""

private val STATEMENT = mapOf(
    "1" to listOf("100.5", "254852.72535707001", "300"), "2" to listOf("20", "61531.330632166952", "50"),
    "4" to listOf("70", "202381.91516781558", "200"), "5" to listOf("10.5", "-9060.5204429125297", "50"), "6" to listOf("0", "-19.5", null),
)

/** Table 1.1 alone. The others are in RtnTablesTest. */
class RtnServiceTest : SourceServiceContract() {
    override val service: SourceService = treasury(tables = listOf(RTN_PRIMARY_RESULT)).services.filterIsInstance<RtnService>().single()
    override val need = SyncNeed("stn-rtn", "stn-rtn-publication", listOf("stn-rtn-1.1-1"), LocalDate.parse("1997-01-01"), LocalDate.parse("2026-12-30"), setOf(NeedReason.REQUESTED))
    override val retrievedAt: Instant = Instant.parse("2026-12-30T04:00:00Z")
    private var book = workbook(STATEMENT)
    private var page = PAGE

    override fun answer(request: SourceRequest) = if (request.uri.toString() == ATTACHMENT) book else page.toByteArray()

    private fun read() = service.interpret(fetch(service.plan(need).single()))

    @Test
    fun `asks the bulletin's page for the workbook of the month, whatever part of the history is wanted`() {
        val group = service.plan(need.copy(from = LocalDate.parse("2026-11-01"))).single()
        assertEquals(RTN_LINES.size, group.seriesIds.size)
        assertEquals("https://www.tesourotransparente.gov.br/publicacoes/boletim-resultado-do-tesouro-nacional-rtn", group.requests.single().uri.toString())
        assertEquals(listOf(group.requests.single().uri.toString(), ATTACHMENT), fetch(group).map { it.retrieval.requestUrl })
    }

    @Test
    fun `reads every line by month, exactly as stored, and says where`() {
        val result = read()
        assertEquals(emptyList(), result.problems)
        val revenue = result.candidates.filter { it.seriesId == "stn-rtn-1.1-1" }
        assertEquals(listOf("100.5", "254852.72535707001", "300"), revenue.map { it.value!!.toPlainString() })
        assertEquals(listOf("1997-01-01" to "1997-01-31", "1997-02-01" to "1997-02-28", "1997-03-01" to "1997-03-31"), revenue.map { "${it.period.start}" to "${it.period.end}" })
        assertEquals("1.1!C6", revenue[1].evidence.single().locator)
        assertEquals("-9060.5204429125297", result.candidates.single { it.seriesId == "stn-rtn-1.1-5" && it.period.start.monthValue == 2 }.value!!.toPlainString())
        assertEquals(RTN_LINES.size * 3 - 1, result.candidates.size)
    }

    @Test
    fun `an empty cell is no value, and coverage ends where the line does`() {
        val result = read()
        assertEquals(2, result.candidates.count { it.seriesId == "stn-rtn-1.1-6" })
        assertEquals(LocalDate.parse("1997-02-01"), result.covers.single { it.seriesId == "stn-rtn-1.1-6" }.to)
        assertEquals(LocalDate.parse("1997-03-01"), result.covers.single { it.seriesId == "stn-rtn-1.1-1" }.to)
    }

    @Test
    fun `refuses a table in other prices, another sheet, or months that do not follow each other`() {
        listOf(
            workbook(STATEMENT, unit = "R\$ Milhões - A preços de nov/26 (IPCA)"), workbook(STATEMENT, sheet = "1.1-A"),
            workbook(STATEMENT, months = listOf(35431, 35462, 35521)), workbook(STATEMENT, months = listOf(35431, 35462, 35491)), "PK not a workbook".toByteArray(),
        ).forEach {
            book = it
            val result = read()
            assertEquals(0 to 0, result.candidates.size to result.covers.size)
            assertEquals(Severity.ERROR, result.problems.single().severity)
        }
    }

    @Test
    fun `a renamed line is not read, and the others are`() {
        book = workbook(STATEMENT, labels = { if (it.code == "4.2") "4.2  Pessoal" else it.label })
        val result = read()
        assertEquals(listOf("stn-rtn.line" to "stn-rtn-1.1-4.2", "stn-rtn.unknown-line" to null), result.problems.map { it.ruleId to it.seriesId })
        assertEquals(0, result.candidates.count { it.seriesId == "stn-rtn-1.1-4.2" })
        assertEquals(3, result.candidates.count { it.seriesId == "stn-rtn-1.1-4.1" })
    }

    @Test
    fun `reports a month whose lines do not add up`() {
        book = workbook(STATEMENT + mapOf("5" to listOf("10.5", "-9060.5204429125297", "55")))
        assertEquals(listOf("stn-rtn.identity" to LocalDate.parse("1997-03-01")), read().problems.map { it.ruleId to it.periodStart })
    }

    @Test
    fun `without exactly one workbook link nothing is read`() {
        listOf(PAGE.replace("serie_historica_nov26.xlsx", "tabelas.xlsx"), PAGE.replace("30135\">Sumário Executivo.pdf", "30136\">Série histórica - revisada.xlsx")).forEach {
            page = it
            val result = read()
            assertEquals(0, result.candidates.size)
            assertContains(result.problems.single().message, "Expected one workbook")
        }
    }

    @Test
    fun `reads a workbook that was kept on its own, as a captured file is`() {
        val alone = Artifact(Retrieval("r", "stn-rtn", "stn-rtn-publication", retrievedAt, ATTACHMENT, "h"), book)
        assertTrue(service.interpret(listOf(alone)).candidates.isNotEmpty())
    }
}
