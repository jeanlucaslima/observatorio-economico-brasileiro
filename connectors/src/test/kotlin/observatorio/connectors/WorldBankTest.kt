package observatorio.connectors

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.LocalDate
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import observatorio.knowledge.Dimension
import observatorio.knowledge.Retrieval
import observatorio.knowledge.Severity
import observatorio.source.Artifact
import observatorio.source.NeedReason
import observatorio.source.SourceRequest
import observatorio.source.SourceService
import observatorio.source.SourceServiceContract
import observatorio.source.SyncNeed

/** Synthetic sheets laid out as the Pink Sheet's monthly workbook of December 2026, with three months. */
class PinkSheetServiceTest : SourceServiceContract() {
    override val service: SourceService = Portfolio().services.filterIsInstance<PinkSheetService>().single()
    override val need = SyncNeed("world-bank-pink-sheet", "world-bank-pink-sheet-files", listOf("wb-commodity-soybeans"), LocalDate.parse("1960-01-01"), LocalDate.parse("2026-12-30"), setOf(NeedReason.REQUESTED))
    override val retrievedAt: Instant = Instant.parse("2026-12-30T04:00:00Z")
    private val book = pinkSheet()
    private val columns = WORLD_BANK_SHEETS.sumOf { it.columns.size }

    override fun answer(request: SourceRequest) = book

    private fun read(bytes: ByteArray) = service.interpret(listOf(Artifact(Retrieval("r", "world-bank-pink-sheet", "world-bank-pink-sheet-files", retrievedAt, "https://thedocs.worldbank.org/x.xlsx", "h"), bytes)))

    @Test
    fun `asks for the one workbook, for every series`() {
        val group = service.plan(need).single()
        assertEquals(87, columns)
        assertEquals(columns, group.seriesIds.size)
        assertEquals(
            "https://thedocs.worldbank.org/en/doc/74e8be41ceb20fa0da750cda2f6b9e4e-0050012026/related/CMO-Historical-Data-Monthly.xlsx",
            group.requests.single().uri.toString(),
        )
    }

    @Test
    fun `no series has a geography`() {
        val part = worldBank()
        assertEquals(emptyList(), part.series.filter { series -> series.dimensions.any { it.dimension == Dimension.GEOGRAPHY } })
        val beans = part.series.single { it.id == "wb-commodity-soybeans" }
        assertEquals(listOf(Dimension("market", "world-bank-commodity", "soybeans", "Soybeans")), beans.dimensions)
        assertEquals("$/mt", beans.unit.symbol)
    }

    @Test
    fun `reads each month exactly as stored, and says where`() {
        val result = read(book)
        assertEquals(emptyList(), result.problems)
        assertEquals(columns, result.covers.size)
        val first = result.candidates.filter { it.seriesId == "wb-commodity-crude-oil-average" }
        assertEquals(listOf("1960-01-01", "1960-02-01", "1960-03-01"), first.map { "${it.period.start}" })
        assertEquals("1960-02-29", "${first[1].period.end}")
        assertEquals("0.14000000000000001", first.first().value!!.toPlainString())
        assertEquals("Monthly Prices!B7", first.first().evidence.single().locator)
        val index = result.candidates.filter { it.seriesId == "wb-commodity-index-energy" }
        assertEquals("Monthly Indices!C12", index.last().evidence.single().locator)
    }

    @Test
    fun `a marker of no data or an empty cell is no value`() {
        val result = read(pinkSheet { sheet, ref, xml ->
            when {
                sheet != "Monthly Prices" -> xml
                ref == "B7" -> text(ref, "…")
                ref == "C8" -> text(ref, "...")
                ref == "D9" -> ""
                else -> xml
            }
        })
        assertEquals(emptyList(), result.problems)
        fun months(slug: String) = result.candidates.filter { it.seriesId == "wb-commodity-$slug" }.map { it.period.start.monthValue }
        assertEquals(listOf(2, 3), months("crude-oil-average"))
        assertEquals(listOf(1, 3), months("crude-oil-brent"))
        assertEquals(listOf(1, 2), months("crude-oil-dubai"))
        assertEquals(LocalDate.parse("1960-02-01"), result.covers.single { it.seriesId == "wb-commodity-crude-oil-average" }.from)
    }

    @Test
    fun `an Excel error is a warning, other text an error, and neither a value`() {
        val error = read(pinkSheet { sheet, ref, xml -> if (sheet == "Monthly Prices" && ref == "B8") """<c r="B8" t="e"><v>#VALUE!</v></c>""" else xml })
        val other = read(pinkSheet { sheet, ref, xml -> if (sheet == "Monthly Prices" && ref == "B8") text(ref, "n.a.") else xml })
        listOf(error to Severity.WARNING, other to Severity.ERROR).forEach { (result, severity) ->
            val problem = result.problems.single()
            assertEquals(Triple("world-bank.value", severity, "wb-commodity-crude-oil-average"), Triple(problem.ruleId, problem.severity, problem.seriesId))
            assertEquals(LocalDate.parse("1960-02-01"), problem.periodStart)
            assertEquals(2, result.candidates.count { it.seriesId == "wb-commodity-crude-oil-average" })
        }
    }

    @Test
    fun `refuses a column with another label or unit, and reads the others`() {
        listOf(
            Triple("Monthly Prices", "C5", "Crude oil, North Sea"),
            Triple("Monthly Prices", "C6", "(\$/mt)"),
            Triple("Monthly Prices", "D5", "Crude oil, Brent"),
        ).forEach { (at, cell, value) ->
            val result = read(pinkSheet { sheet, ref, xml -> if (sheet == at && ref == cell) text(ref, value) else xml })
            val refused = result.problems.map { it.seriesId!! }
            assertEquals(true, "wb-commodity-crude-oil-brent" in refused)
            assertEquals(true, result.problems.all { it.ruleId == "world-bank.column" && it.severity == Severity.ERROR })
            assertEquals(columns - refused.size, result.covers.size)
            assertEquals(0, result.candidates.count { it.seriesId in refused })
        }
    }

    @Test
    fun `a moved column is found by its label`() {
        val result = read(pinkSheet { sheet, ref, xml ->
            if (sheet != "Monthly Prices" || ref.dropLastWhile { it.isDigit() } != "B") xml else xml.replace("r=\"B", "r=\"ZZ")
        })
        assertEquals(emptyList(), result.problems)
        assertEquals("Monthly Prices!ZZ7", result.candidates.first { it.seriesId == "wb-commodity-crude-oil-average" }.evidence.single().locator)
    }

    @Test
    fun `refuses a sheet whose months or title are not as known, and reads the other`() {
        listOf("A8" to "1960M03", "A8" to "Feb 1960", "A2" to "monthly prices in real US dollars").forEach { (cell, value) ->
            val result = read(pinkSheet { sheet, ref, xml -> if (sheet == "Monthly Prices" && ref == cell) text(ref, value) else xml })
            assertEquals(listOf("world-bank.layout" to Severity.ERROR), result.problems.map { it.ruleId to it.severity })
            assertEquals(WORLD_BANK_SHEETS[1].columns.map { it.seriesId }, result.covers.map { it.seriesId })
        }
        assertEquals(listOf(Severity.ERROR), read("<html>".toByteArray()).problems.map { it.severity })
    }
}

/** Every column of both sheets over January to March 1960, each value `0.14000000000000001`. [edit] may replace the XML of any cell. */
private fun pinkSheet(edit: (String, String, String) -> String = { _, _, xml -> xml }): ByteArray {
    val sheets = WORLD_BANK_SHEETS.map { sheet ->
        val rows = sortedMapOf<Int, MutableList<String>>()
        fun put(column: Int, row: Int, xml: (String) -> String) {
            val ref = "${Position(row, column)}"
            rows.getOrPut(row) { mutableListOf() } += edit(sheet.name, ref, xml(ref))
        }
        put(1, 1) { text(it, "World Bank Commodity Price Data (The Pink Sheet)") }
        put(1, 2) { text(it, sheet.title) }
        sheet.columns.forEachIndexed { i, column ->
            // As in the file, a label may end in a space, and an index's label may be in any of the header rows.
            put(i + 2, sheet.labelRows.first + i % sheet.labelRows.count()) { text(it, "${column.label} ") }
            sheet.unitRow?.let { row -> put(i + 2, row) { text(it, "(${column.unit.symbol})") } }
        }
        (0..2).forEach { month ->
            val row = sheet.firstRow + month
            put(1, row) { text(it, "1960M0${month + 1}") }
            sheet.columns.indices.forEach { i -> put(i + 2, row) { number(it, "0.14000000000000001") } }
        }
        sheet.name to rows.entries.joinToString("") { (row, cells) -> """<row r="$row">${cells.joinToString("")}</row>""" }
    }
    return twoSheets(sheets)
}

/** [sheetWorkbook] with a second sheet added. */
private fun twoSheets(sheets: List<Pair<String, String>>): ByteArray {
    val (first, second) = sheets
    val parts = linkedMapOf<String, String>()
    ZipInputStream(ByteArrayInputStream(sheetWorkbook(first.first, first.second))).use { zip ->
        generateSequence { zip.nextEntry }.forEach { parts[it.name] = zip.readBytes().decodeToString() }
    }
    parts["xl/worksheets/sheet2.xml"] = parts.getValue("xl/worksheets/sheet1.xml").replace(Regex("<sheetData>.*</sheetData>", RegexOption.DOT_MATCHES_ALL)) { "<sheetData>${second.second}</sheetData>" }
    parts.computeIfPresent("xl/workbook.xml") { _, xml -> xml.replace("</sheets>", """<sheet name="${second.first}" sheetId="2" r:id="sheet2"/></sheets>""") }
    parts.computeIfPresent("xl/_rels/workbook.xml.rels") { _, xml ->
        xml.replace("</Relationships>", """<Relationship Id="sheet2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet2.xml"/></Relationships>""")
    }
    return ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { zip -> parts.forEach { (name, content) -> zip.putNextEntry(ZipEntry(name)); zip.write(content.toByteArray()) } }
    }.toByteArray()
}
