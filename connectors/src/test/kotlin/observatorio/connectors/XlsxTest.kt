package observatorio.connectors

import java.io.ByteArrayOutputStream
import java.math.BigDecimal
import java.nio.file.Files
import java.time.LocalDate
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import observatorio.source.Archive
import observatorio.source.BytesContent
import observatorio.source.Scratch

private const val HEAD = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>"""
private const val MAIN = """xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main""""
private const val OFFICE = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
private const val PACKAGE = """xmlns="http://schemas.openxmlformats.org/package/2006/relationships""""

private fun zip(parts: Map<String, String>): ByteArray = ByteArrayOutputStream().also { out ->
    ZipOutputStream(out).use { zip ->
        parts.forEach { (name, content) ->
            zip.putNextEntry(ZipEntry(name))
            zip.write(content.toByteArray())
        }
    }
}.toByteArray()

private fun relationships(vararg items: Triple<String, String, String>) = "$HEAD<Relationships $PACKAGE>" +
    items.joinToString("") { (id, type, target) -> """<Relationship Id="$id" Type="$OFFICE/$type" Target="$target"/>""" } + "</Relationships>"

private fun worksheet(rows: String, after: String = "") = "$HEAD<worksheet $MAIN><sheetData>$rows</sheetData>$after</worksheet>"

/** The parts of a workbook with one sheet, `Data`, for a test to change. */
private fun parts(rows: String, strings: String = "", styles: String = "", properties: String = "", after: String = "") = mapOf(
    "[Content_Types].xml" to "$HEAD<Types/>",
    "_rels/.rels" to relationships(Triple("rId1", "officeDocument", "xl/workbook.xml")),
    "xl/workbook.xml" to """$HEAD<workbook $MAIN xmlns:r="$OFFICE">$properties<sheets><sheet name="Data" sheetId="1" r:id="rId1"/></sheets></workbook>""",
    "xl/_rels/workbook.xml.rels" to relationships(
        Triple("rId1", "worksheet", "worksheets/sheet1.xml"), Triple("rId2", "sharedStrings", "sharedStrings.xml"), Triple("rId3", "styles", "styles.xml"),
    ),
    "xl/worksheets/sheet1.xml" to worksheet(rows, after),
    "xl/sharedStrings.xml" to "$HEAD<sst $MAIN>$strings</sst>",
    "xl/styles.xml" to "$HEAD<styleSheet $MAIN>$styles</styleSheet>",
)

private fun data(rows: String, strings: String = "", styles: String = "", properties: String = "", after: String = ""): Sheet =
    assertNotNull(Xlsx.read(zip(parts(rows, strings, styles, properties, after))).sheet("Data"))

private fun refused(parts: Map<String, String>, limits: Xlsx.Limits = Xlsx.Limits()) = assertFailsWith<UnreadableWorkbook> { Xlsx.read(zip(parts), limits) }.message!!

private fun Cell?.text() = assertIs<Cell.Text>(this).value
private fun Cell?.number() = assertIs<Cell.Number>(this)

class XlsxTest {
    @Test
    fun `reads shared, inline and formula texts`() {
        val sheet = data(
            """<row r="1"><c r="A1" t="s"><v>1</v></c><c r="B1" t="inlineStr"><is><t>em linha</t></is></c>
                <c r="C1" t="str"><f>A1&amp;"x"</f><v>R&amp;D</v></c><c r="D1" t="str"><f>""</f><v></v></c></row>""",
            "<si><t>zero</t></si><si><t>Dívida</t></si>",
        )
        assertEquals(listOf("Dívida", "em linha", "R&D", ""), sheet.rows.single().cells.map { it.text() })
    }

    @Test
    fun `joins rich text without its phonetic hints`() {
        val rich = """<r><rPr><b/></rPr><t xml:space="preserve">Receita </t></r><r><t>total</t></r><rPh sb="0" eb="1"><t>hint</t></rPh><phoneticPr fontId="1"/>"""
        val sheet = data("""<row r="1"><c r="A1" t="s"><v>0</v></c><c r="B1" t="inlineStr"><is>$rich</is></c></row>""", "<si>$rich</si>")
        assertEquals(listOf("Receita total", "Receita total"), sheet.rows.single().cells.map { it.text() })
    }

    @Test
    fun `keeps outer spaces only when told to, and unescapes`() {
        val texts = listOf(
            "<t> a b </t>" to "a b", """<t xml:space="preserve"> a b </t>""" to " a b ", "<t>a_x000D_b</t>" to "a\rb", "<t>_x005F_x0041_</t>" to "_x0041_",
            "<t>max_x_y</t>" to "max_x_y", "<t>_x0024_1</t>" to "\$1", "<t><![CDATA[a<b]]>&amp;c</t>" to "a<b&c", "<t/>" to "",
        )
        val rows = texts.indices.joinToString("") { """<row><c t="s"><v>$it</v></c></row>""" }
        assertEquals(texts.map { it.second }, data(rows, texts.joinToString("") { "<si>${it.first}</si>" }).rows.map { it.cells.single().text() })
    }

    @Test
    fun `keeps numbers exactly as stored`() {
        val stored = listOf("1234.5600000000001", "1.2E-3", "-7", "1E+20", "0.1", "100", "-1.5e2", "123456789012345678901234567890.123456789")
        val cells = data(stored.joinToString("") { "<row><c><v>$it</v></c></row>" }).rows.map { it.cells.single().number() }
        assertEquals(stored, cells.map { it.raw })
        assertEquals(stored.map(::BigDecimal), cells.map { it.value })
        assertEquals("0.0012", cells[1].value.toPlainString())
        assertTrue(cells.none { it.isDate })
    }

    @Test
    fun `gives the stored result of a formula and nothing for one without`() {
        val sheet = data("""<row r="1"><c r="A1"><f>1+1</f><v>2</v></c><c r="B1"><f>1+1</f></c></row>""")
        assertEquals("2", sheet["A1"].number().raw)
        assertNull(sheet["B1"])
    }

    @Test
    fun `reads booleans, errors and ISO dates`() {
        val sheet = data("""<row r="1"><c r="A1" t="b"><v>1</v></c><c r="B1" t="b"><v>0</v></c><c r="C1" t="e"><v>#N/A</v></c><c r="D1" t="d"><v>2026-12-30</v></c></row>""")
        assertEquals(listOf(Cell.Bool(1, 1, true), Cell.Bool(1, 2, false), Cell.Error(1, 3, "#N/A"), Cell.Text(1, 4, "2026-12-30")), sheet.rows.single().cells)
    }

    @Test
    fun `leaves out empty cells and rows`() {
        val sheet = data("""<row r="2"><c r="B2" s="1"/><c r="AA2"><v>5</v></c><c r="AB2" t="s"><v/></c></row><row r="3"><c r="A3"/></row><row r="1000"><c r="XFD1000"><v>6</v></c></row>""")
        assertEquals(listOf("AA2", "XFD1000"), sheet.rows.flatMap { it.cells }.map { it.ref })
        assertEquals(listOf(2, 1000), sheet.rows.map { it.index })
        assertEquals("5", sheet[2, 27].number().raw)
        assertEquals("6", sheet.row(1000)!![16_384].number().raw)
        listOf("A1", "B2", "AB2", "A3", "Z1000").forEach { assertNull(sheet[it], it) }
        assertFailsWith<IllegalArgumentException> { sheet["2B"] }
        assertEquals(0, data("").rows.size)
    }

    @Test
    fun `infers positions that are not stated`() {
        val sheet = data("""<row><c><v>1</v></c><c/><c><v>2</v></c><c r="F1"><v>3</v></c><c><v>4</v></c></row><row r="5"><c><v>5</v></c></row><row><c><v>6</v></c></row>""")
        assertEquals(listOf("A1", "C1", "F1", "G1", "A5", "A6"), sheet.rows.flatMap { it.cells }.map { it.ref })
    }

    @Test
    fun `puts rows and cells in order but refuses two in one place`() {
        val sheet = data("""<row r="3"><c r="B3"><v>1</v></c><c r="A3"><v>2</v></c></row><row r="1"><c r="A1"><v>3</v></c></row>""")
        assertEquals(listOf("A1", "A3", "B3"), sheet.rows.flatMap { it.cells }.map { it.ref })
        assertContains(refused(parts("""<row r="1"><c r="A1"><v>1</v></c><c r="A1"><v>2</v></c></row>""")), "A1 twice")
        assertContains(refused(parts("""<row r="1"><c r="A1"><v>1</v></c></row><row r="1"><c r="B1"><v>2</v></c></row>""")), "row 1 twice")
        assertContains(refused(parts("""<row r="1"><c r="A2"><v>1</v></c></row>""")), "'A2' in row 1")
    }

    private fun formatted(ids: List<Int>, custom: Map<Int, String> = emptyMap()): List<Boolean> {
        fun escaped(code: String) = code.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;")
        val styles = "<numFmts>" + custom.entries.joinToString("") { """<numFmt numFmtId="${it.key}" formatCode="${escaped(it.value)}"/>""" } + "</numFmts>" +
            """<cellStyleXfs><xf numFmtId="14"/></cellStyleXfs><cellXfs>""" + ids.joinToString("") { """<xf numFmtId="$it"/>""" } + "</cellXfs>"
        return data(ids.indices.joinToString("") { """<row><c s="$it"><v>45000</v></c></row>""" }, styles = styles).rows.map { it.cells.single().number().isDate }
    }

    @Test
    fun `knows the built-in date formats`() {
        val dates = (0..60).zip(formatted((0..60).toList())).filter { it.second }.map { it.first }
        assertEquals((14..22) + (27..36) + (45..47) + (50..58), dates)
    }

    @Test
    fun `tells date formats from others`() {
        val dates = listOf("dd/mm/yyyy", "mmm-yy", "[$-416]mmm\\-yy;@", "yyyy", "h:mm AM/PM", "[h]:mm:ss", "\"Dia\" D", "[Red]0;yyyy")
        val others = listOf("General", "#,##0.00", "0.00E+00", "[Red]-#,##0", "#,##0 \"mil dias\"", "\"R$\" #,##0", "0\\d", "_d0*y", "[$ USD] 0", "[>=100]0;@", "0 \"unclosed day")
        val codes = (dates + others).withIndex().associate { 164 + it.index to it.value }
        assertEquals(dates, codes.values.zip(formatted(codes.keys.toList(), codes)).filter { it.second }.map { it.first })
        assertEquals(listOf(false), formatted(listOf(14), mapOf(14 to "0.00")), "the file's own code wins")
    }

    @Test
    fun `a style nobody describes is no date`() {
        val rows = """<row><c s="7"><v>1</v></c><c s="-1"><v>1</v></c><c s="x"><v>1</v></c></row>"""
        assertTrue(data(rows).rows.single().cells.none { it.number().isDate })
    }

    @Test
    fun `turns serials into days, but not the one that never was`() {
        val workbook = Xlsx.read(zip(parts("")))
        assertFalse(workbook.date1904)
        val days = mapOf(
            "1" to "1900-01-01", "59" to "1900-02-28", "60" to null, "60.5" to null, "61" to "1900-03-01", "45000" to "2023-03-15", "45000.99" to "2023-03-15",
            "0" to null, "0.5" to null, "-1" to null, "2958465" to "9999-12-31", "2958466" to null, "1E300" to null,
        )
        days.forEach { (serial, day) -> assertEquals(day?.let(LocalDate::parse), workbook.date(BigDecimal(serial)), serial) }
    }

    @Test
    fun `counts from 1904 if the workbook does`() {
        listOf("1", "true").forEach { assertTrue(Xlsx.read(zip(parts("", properties = """<workbookPr date1904="$it"/>"""))).date1904) }
        assertFalse(Xlsx.read(zip(parts("", properties = """<workbookPr date1904="0"/>"""))).date1904)
        val workbook = Workbook(emptyList(), date1904 = true)
        val days = mapOf("0" to "1904-01-01", "60" to "1904-03-01", "43538" to "2023-03-15", "2957003" to "9999-12-31", "2957004" to null)
        days.forEach { (serial, day) -> assertEquals(day?.let(LocalDate::parse), workbook.date(BigDecimal(serial)), serial) }
    }

    @Test
    fun `lists merged ranges`() {
        val sheet = data("""<row r="1"><c r="A1"><v>1</v></c></row>""", after = """<mergeCells count="2"><mergeCell ref="A1:C2"/><mergeCell ref="E5"/></mergeCells>""")
        assertEquals(listOf("A1:C2", "E5:E5"), sheet.mergedRanges.map { it.toString() })
        assertTrue(Position(2, 3) in sheet.mergedRanges.first())
        assertFalse(Position(3, 3) in sheet.mergedRanges.first())
        assertNull(sheet["B1"])
        listOf("C2:A1", "A:A", "").forEach { refused(parts("", after = """<mergeCells><mergeCell ref="$it"/></mergeCells>""")) }
    }

    @Test
    fun `follows the workbook, not file names, for order, places and visibility`() {
        fun one(value: Int) = worksheet("<row><c><v>$value</v></c></row>")
        val workbook = Xlsx.read(
            zip(
                parts("") + mapOf(
                    "xl/workbook.xml" to """$HEAD<workbook $MAIN xmlns:r="$OFFICE"><sheets><sheet name="Último" sheetId="9" r:id="c"/><sheet name="Gráfico" sheetId="4" r:id="g"/>
                        <sheet name="Oculta" sheetId="1" state="hidden" r:id="a"/><sheet name="Mais oculta" sheetId="2" state="veryHidden" r:id="b"/></sheets></workbook>""",
                    "xl/_rels/workbook.xml.rels" to relationships(
                        Triple("a", "worksheet", "worksheets/sheet1.xml"), Triple("b", "worksheet", "/xl/worksheets/Sheet2.xml"),
                        Triple("c", "worksheet", "../other/./sheet3.xml"), Triple("g", "chartsheet", "chartsheets/sheet1.xml"),
                    ),
                    "xl/worksheets/sheet1.xml" to one(1), "xl/worksheets/sheet2.xml" to one(2), "other/sheet3.xml" to one(3),
                ),
            ),
        )
        assertEquals(listOf(Triple("Último", false, "3"), Triple("Oculta", true, "1"), Triple("Mais oculta", true, "2")), workbook.sheets.map { Triple(it.name, it.hidden, it["A1"].number().raw) })
        assertNull(workbook.sheet("oculta"))
    }

    @Test
    fun `finds a workbook kept elsewhere, and reads the strict format with prefixes`() {
        val strict = "http://purl.oclc.org/ooxml/officeDocument/relationships"
        fun link(id: String, type: String, target: String) = """<Relationships $PACKAGE><Relationship Id="$id" Type="$strict/$type" Target="$target"/></Relationships>"""
        val workbook = Xlsx.read(
            zip(
                mapOf(
                    "_rels/.rels" to link("x", "officeDocument", "/book.xml"),
                    "_rels/book.xml.rels" to link("y", "worksheet", "s.xml"),
                    "book.xml" to """<x:workbook xmlns:x="http://purl.oclc.org/ooxml/spreadsheetml/main" xmlns:q="$strict"><x:sheets><x:sheet name="S" sheetId="1" q:id="y"/></x:sheets></x:workbook>""",
                    "s.xml" to """<x:worksheet xmlns:x="http://purl.oclc.org/ooxml/spreadsheetml/main"><x:sheetData><x:row><x:c><x:v>1</x:v></x:c></x:row></x:sheetData></x:worksheet>""",
                ),
            ),
        )
        assertEquals("1", workbook.sheet("S")!!["A1"].number().raw)
    }

    @Test
    fun `ignores elements it does not know, even if they look familiar`() {
        val sheet = data("""<row r="1"><c r="A1"><v>1</v><extLst><ext><v>9</v></ext></extLst></c></row>""", after = """<extLst><ext><sheetData><row r="1"><c r="B1"><v>9</v></c></row></sheetData></ext></extLst>""")
        assertEquals(listOf<Cell>(Cell.Number(1, 1, BigDecimal.ONE, "1", false)), sheet.rows.single().cells)
    }

    @Test
    fun `converts column letters both ways`() {
        mapOf("A" to 1, "Z" to 26, "AA" to 27, "AZ" to 52, "BA" to 53, "ZZ" to 702, "AAA" to 703, "XFD" to 16_384).forEach { (letters, index) ->
            assertEquals(index, Xlsx.columnIndex(letters))
            assertEquals(letters, Xlsx.columnLetters(index))
        }
        (1..16_384).forEach { assertEquals(it, Xlsx.columnIndex(Xlsx.columnLetters(it))) }
        listOf("", "a", "A1", "ABCD").forEach { assertFailsWith<IllegalArgumentException> { Xlsx.columnIndex(it) } }
        assertFailsWith<IllegalArgumentException> { Xlsx.columnLetters(0) }
    }

    @Test
    fun `refuses document types and never expands or fetches an entity`() {
        val secret = Files.createTempFile("xlsx-test", ".txt")
        try {
            Files.writeString(secret, "SECRET")
            val types = listOf(
                """<!DOCTYPE worksheet [<!ENTITY x SYSTEM "${secret.toUri()}">]>""", """<!DOCTYPE worksheet SYSTEM "${secret.toUri()}">""",
                """<!DOCTYPE worksheet [<!ENTITY x "expanded">]>""", "<!DOCTYPE worksheet>",
            )
            types.forEach { type ->
                val rows = """<row><c t="inlineStr"><is><t>&x;</t></is></c></row>"""
                val message = refused(parts("") + ("xl/worksheets/sheet1.xml" to worksheet(rows).replace("<worksheet", "$type<worksheet")))
                assertContains(message, "document type")
                assertFalse("SECRET" in message || "expanded" in message)
            }
            refused(parts("""<row><c t="inlineStr"><is><t>&x;</t></is></c></row>"""))
            listOf("xl/workbook.xml", "xl/sharedStrings.xml", "xl/styles.xml", "_rels/.rels", "xl/_rels/workbook.xml.rels").forEach { part ->
                assertContains(refused(parts("").mapValues { if (it.key == part) it.value.replace("?>", "?><!DOCTYPE x>") else it.value }), "document type")
            }
        } finally {
            Files.delete(secret)
        }
    }

    @Test
    fun `refuses what is not a whole zip`() {
        val whole = zip(parts("<row><c><v>1</v></c></row>"))
        val ole = byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte()) + ByteArray(600)
        val damaged = whole.copyOf().also { it[60] = (it[60] + 1).toByte() }
        listOf(ByteArray(0), "PK".toByteArray(), "<html>Em manutenção</html>".repeat(50).toByteArray(), ByteArray(4096), ole, damaged, zip(emptyMap()))
            .forEach { bytes -> assertFailsWith<UnreadableWorkbook> { Xlsx.read(bytes) } }
        whole.indices.forEach { size -> assertFailsWith<UnreadableWorkbook>("cut at $size") { Xlsx.read(whole.copyOf(size)) } }
    }

    @Test
    fun `refuses missing, malformed or contradictory parts`() {
        val good = parts("""<row><c t="s"><v>0</v></c></row>""", "<si><t>a</t></si>")
        Xlsx.read(zip(good))
        listOf("xl/workbook.xml", "xl/_rels/workbook.xml.rels", "xl/worksheets/sheet1.xml", "xl/sharedStrings.xml", "xl/styles.xml").forEach { refused(good - it) }
        good.keys.filter { it != "[Content_Types].xml" }.forEach { part ->
            refused(good + (part to good.getValue(part).dropLast(3)))
            refused(good + (part to good.getValue(part) + "<more/>"))
            refused(good + (part to ""))
            refused(good + (part to "<html/>"))
        }
        fun sheets(text: String) = good + ("xl/workbook.xml" to """<workbook $MAIN xmlns:r="$OFFICE"><sheets>$text</sheets></workbook>""")
        assertContains(refused(sheets("")), "No sheets")
        assertContains(refused(sheets("""<sheet name="A" r:id="rId9"/>""")), "'A'")
        assertContains(refused(sheets("""<sheet name="A" r:id="rId1"/><sheet name="B" r:id="rId1"/>""")), "share")
        assertContains(refused(good + ("XL/Workbook.xml" to "<workbook/>")), "Two parts")
        assertContains(refused(good + ("xl/_rels/workbook.xml.rels" to relationships(Triple("rId1", "worksheet", "../../../etc/passwd")))), "outside")
    }

    @Test
    fun `refuses values that do not fit their type and says where`() {
        val bad = listOf(
            """<c r="B1"><v>1,5</v></c>""", """<c r="B1"><v>NaN</v></c>""", """<c r="B1"><v>1E999999999</v></c>""", """<c r="B1"><v>${"9".repeat(401)}</v></c>""",
            """<c r="B1" t="s"><v>5</v></c>""", """<c r="B1" t="s"><v>-1</v></c>""", """<c r="B1" t="?"><v>1</v></c>""",
        )
        bad.forEach { assertContains(refused(parts("""<row r="1">$it</row>""")), "'Data' B1") }
        refused(parts("""<row r="1"><c r="B1" t="b"><v>yes</v></c></row>"""))
    }

    @Test
    fun `refuses positions beyond the size of a sheet`() {
        listOf("""<row r="1048577"/>""", """<row r="0"/>""", """<row r="x"/>""", """<row r="1"><c r="XFE1"/></row>""", """<row r="1"><c r="A0"/></row>""", """<row r="1"><c r="AAAA1"/></row>""",
            """<row r="1048576"/><row/>""", """<row r="1"><c r="XFD1"/><c/></row>""", """<row r="99999999999"/>""").forEach { refused(parts(it)) }
    }

    @Test
    fun `stops at each limit`() {
        val rows = "<row>${"<c><v>1</v></c>".repeat(100)}</row>"
        assertContains(refused(parts(rows + " ".repeat(5_000_000)), Xlsx.Limits(part = 1_000_000)), "sheet1.xml' unzips to more")
        val spread = parts(rows) + (1..10).associate { "xl/media/image$it.png" to "0".repeat(500_000) }
        assertContains(refused(spread, Xlsx.Limits(part = 1_000_000, total = 3_000_000)), "unzips to more")
        assertContains(refused(parts(rows), Xlsx.Limits(parts = 6)), "6 parts")
        assertContains(refused(parts(rows), Xlsx.Limits(cells = 99)), "99 cells")
        assertContains(refused(parts("<row/>", "<si><t>a</t></si>".repeat(100)), Xlsx.Limits(cells = 99)), "99 cells")
        val exact = parts(rows)
        assertEquals(100, Xlsx.read(zip(exact), Xlsx.Limits(exact.values.maxOf { it.toByteArray().size }, exact.values.sumOf { it.toByteArray().size }, 7, 100)).sheets.single().rows.single().cells.size)
        assertContains(refused(parts("") + ("xl/worksheets/sheet1.xml" to "<worksheet>" + "<a>".repeat(100_000))), "nested")
    }

    @Test
    fun `gives the same result each time`() {
        val bytes = zip(parts("""<row><c><v>1.50</v></c><c t="s"><v>0</v></c></row>""", "<si><t>a</t></si>"))
        assertEquals(Xlsx.read(bytes).sheets.single().rows.single().cells, Xlsx.read(bytes).sheets.single().rows.single().cells)
    }

    private fun streamed(bytes: ByteArray, limits: Xlsx.StreamLimits = Xlsx.StreamLimits()) =
        Xlsx.stream(Archive.open(BytesContent(bytes)), limits).let { book -> book.sheets.associate { sheet -> sheet.name to buildList { book.rows(sheet.name, ::add) } } }

    @Test
    fun `row by row gives the same cells as the whole`() {
        val rows = """<row r="1"><c r="A1" t="s"><v>0</v></c><c r="C1" s="1"><v>45000.5</v></c></row><row r="2"/><row r="7"><c t="b"><v>1</v></c><c t="e"><v>#N/A</v></c><c t="inlineStr"><is><t>x</t></is></c></row>"""
        val bytes = zip(parts(rows, "<si><r><t>a</t></r><r><t>b</t></r></si>", """<cellXfs><xf numFmtId="0"/><xf numFmtId="14"/></cellXfs>""", """<workbookPr date1904="1"/>"""))
        val whole = Xlsx.read(bytes).sheets.single()
        val stream = streamed(bytes).getValue("Data")
        assertEquals(whole.rows.map { it.index to it.cells }, stream.map { it.index to it.cells })
        assertTrue(Xlsx.stream(Archive.open(BytesContent(bytes))).date1904)
    }

    @Test
    fun `row by row refuses what it cannot sort or hold, and lets the caller's own failure through`() {
        val apart = zip(parts("""<row r="2"><c><v>1</v></c></row><row r="1"><c><v>1</v></c></row>"""))
        assertEquals(2, Xlsx.read(apart).sheets.single().rows.size)
        assertContains(assertFailsWith<UnreadableWorkbook> { streamed(apart) }.message!!, "after row 2")
        val texts = zip(parts("", "<si><t>abcde</t></si>".repeat(10)))
        streamed(texts, Xlsx.StreamLimits(10, 50))
        assertFailsWith<UnreadableWorkbook> { streamed(texts, Xlsx.StreamLimits(9, 50)) }
        assertFailsWith<UnreadableWorkbook> { streamed(texts, Xlsx.StreamLimits(10, 49)) }
        val cut = zip(parts("""<row r="1"><c><v>1</v></c></row>""").mapValues { (name, text) -> if ("sheet1" in name) text.dropLast(20) else text })
        assertFailsWith<UnreadableWorkbook> { streamed(cut) }
        val book = Xlsx.stream(Archive.open(BytesContent(zip(parts("""<row r="1"><c><v>1</v></c></row>""")))))
        assertContains(assertFailsWith<IllegalStateException> { book.rows("Data") { error("mine") } }.message!!, "mine")
    }

    @Test
    fun `describes archives, workbooks inside them, and texts`() {
        val book = zip(parts("""<row r="1"><c t="str"><v>Título</v></c></row><row r="3"><c t="str"><v>Mês</v></c><c t="str"><v>Valor</v></c></row>"""))
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            mapOf("tabelas.xlsx" to book, "dados.csv" to "mês;valor\n1;2\n".toByteArray(Charsets.ISO_8859_1), "x.bin" to ByteArray(9)).forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
            }
        }
        val said = describe(BytesContent(out.toByteArray()), Scratch.MEMORY)
        listOf(
            "Archive of 3 entries", "Workbook of 1 sheets", "'Data': 2 rows with something, to row 3, 3 cells", "first row: row 1, Título", "most labels near the top: row 3, Mês | Valor",
            "Text, windows-1252, 2 lines, starting mês;valor", "Not a text: 9 bytes",
        ).forEach { assertContains(said, it) }
        assertContains(describe(BytesContent("a,b\n1,2".toByteArray()), Scratch.MEMORY), "Text, UTF-8, 2 lines, starting a,b")
    }
}
