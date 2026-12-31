package observatorio.connectors

import java.io.ByteArrayOutputStream
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

private fun u16(vararg values: Int) = ByteArray(values.size * 2) { (values[it / 2] shr (8 * (it % 2))).toByte() }
private fun i32(vararg values: Int) = ByteArray(values.size * 4) { (values[it / 4] shr (8 * (it % 4))).toByte() }
private fun f64(value: Double) = value.toRawBits().let { bits -> ByteArray(8) { (bits shr (8 * it)).toByte() } }
private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

private fun record(type: Int, data: ByteArray = ByteArray(0)) = u16(type, data.size) + data

private fun latin(text: String) = bytes(0) + text.toByteArray(Charsets.ISO_8859_1)
private fun wide(text: String) = bytes(1) + text.toByteArray(Charsets.UTF_16LE)

private fun at(ref: String) = Position.parse(ref)!!.let { u16(it.row - 1, it.column - 1) }
private fun label(ref: String, index: Int) = record(0xFD, at(ref) + u16(0) + i32(index))
private fun formula(ref: String, result: ByteArray) = record(0x06, at(ref) + u16(0) + result + ByteArray(8))

internal fun xlsNumber(ref: String, value: Double, style: Int = 0) = record(0x203, at(ref) + u16(style) + f64(value))

internal fun xlsText(ref: String, text: String) = record(0x204, at(ref) + u16(0, text.length) + wide(text))

internal class XlsSheet(val name: String, val records: List<ByteArray>, val state: Int = 0, val kind: Int = 0)

private const val GLOBALS = 0x0005
private const val SHEET = 0x0010

private fun part(kind: Int, records: List<ByteArray>, version: Int = 0x0600) = ByteArrayOutputStream().also { out ->
    out.write(record(0x809, u16(version, kind) + ByteArray(12)))
    records.forEach(out::write)
    out.write(record(0x0A))
}.toByteArray()

/** The stream of a workbook: the records of the whole book, then those of each sheet. */
private fun book(sheets: List<XlsSheet>, globals: List<ByteArray> = emptyList(), version: Int = 0x0600): ByteArray {
    val parts = sheets.map { part(SHEET, it.records) }
    fun first(starts: List<Int>) = part(
        GLOBALS, globals + sheets.mapIndexed { i, it -> record(0x85, i32(starts[i]) + bytes(it.state, it.kind, it.name.length) + latin(it.name)) }, version,
    )
    val size = first(sheets.map { 0 }).size
    return parts.fold(first(sheets.indices.map { i -> size + parts.take(i).sumOf { it.size } }), ByteArray::plus)
}

private const val SECTOR = 512
private const val FREE = -1
private const val END = -2
private const val FAT = -3
private const val DIFAT = -4

private fun ByteArray.padded(to: Int) = copyOf((size + to - 1) / to * to)

private fun entry(name: String, type: Int, start: Int, size: Int, child: Int = FREE, right: Int = FREE) =
    name.toByteArray(Charsets.UTF_16LE).copyOf(64) + u16(name.length * 2 + 2) + bytes(type, 1) + i32(FREE, right, child) + ByteArray(36) + i32(start, size, 0)

/** The container around [stream]. One under 4,096 bytes goes to the small streams, as the format wants. [links] changes the table. */
private fun ole(stream: ByteArray, name: String = "Workbook", also: String? = null, links: (IntArray) -> Unit = {}): ByteArray {
    val small = stream.size < 4096
    val pieces = stream.padded(64).size / 64
    val content = stream.padded(SECTOR)
    val count = content.size / SECTOR
    // The directory, the table of small links if needed, the content, the links, and the list of links beyond 109.
    val start = if (small) 2 else 1
    val used = start + count
    fun lists(fats: Int) = if (fats > 109) (fats - 109 + 126) / 127 else 0
    val fats = generateSequence(1) { it + 1 }.first { used + it + lists(it) <= it * 128 }
    val lists = lists(fats)
    val table = IntArray(fats * 128) { FREE }
    table[0] = END
    if (small) table[1] = END
    for (i in 0 until count) table[start + i] = if (i == count - 1) END else start + i + 1
    for (i in 0 until fats) table[used + i] = FAT
    for (i in 0 until lists) table[used + fats + i] = DIFAT
    links(table)
    val entries = listOf(
        entry("Root Entry", 5, if (small) start else END, if (small) content.size else 0, child = 1),
        entry(name, 2, if (small) 0 else start, stream.size, right = if (also == null) FREE else 2),
    ) + listOfNotNull(also?.let { entry(it, 2, END, 0) })
    val listed = (0 until fats).map { used + it }
    val out = ByteArrayOutputStream()
    out.write(i32(0xE011CFD0.toInt(), 0xE11AB1A1.toInt()) + ByteArray(16) + u16(0x3E, 3, 0xFFFE, 9, 6) + ByteArray(6))
    out.write(i32(0, fats, 0, 0, 4096, if (small) 1 else END, if (small) 1 else 0, if (lists > 0) used + fats else END, lists))
    out.write(i32(*IntArray(109) { listed.getOrElse(it) { FREE } }))
    // An entry that is not used links nowhere.
    out.write((entries + List(4 - entries.size) { entry("", 0, 0, 0) }).reduce(ByteArray::plus))
    if (small) out.write(i32(*IntArray(128) { if (it >= pieces) FREE else if (it == pieces - 1) END else it + 1 }))
    out.write(content)
    out.write(i32(*table))
    listed.drop(109).chunked(127).forEachIndexed { i, more -> out.write(i32(*IntArray(127) { more.getOrElse(it) { FREE } }, if (i == lists - 1) END else used + fats + i + 1)) }
    return out.toByteArray()
}

/** A whole `.xls` file, as a test of a service would need it. */
internal fun xls(vararg sheets: XlsSheet) = ole(book(sheets.toList()))

private fun file(vararg records: ByteArray, globals: List<ByteArray> = emptyList()) = ole(book(listOf(XlsSheet("Data", records.toList())), globals))

private fun data(vararg records: ByteArray, globals: List<ByteArray> = emptyList()): Sheet = Xls.read(file(*records, globals = globals)).sheets.single()

private fun refused(bytes: ByteArray, limits: Xls.Limits = Xls.Limits()) = assertFailsWith<UnreadableWorkbook> { Xls.read(bytes, limits) }.message!!

private fun Sheet.numbers() = rows.flatMap { it.cells }.map { "${it.ref} ${(it as Cell.Number).raw}" }

class XlsTest {
    @Test
    fun `reads numbers in the ways they are stored`() {
        val sheet = data(
            xlsNumber("A1", 4664675213.05), xlsNumber("B1", 0.1), xlsNumber("C1", -0.0), xlsNumber("D1", 1e20),
            // RK: a whole number, one over 100, a negative one, and the upper bits of 1.5, alone and over 100.
            record(0x27E, at("A2") + u16(0) + i32(1234 shl 2 or 2)), record(0x27E, at("B2") + u16(0) + i32(1234 shl 2 or 3)), record(0x27E, at("C2") + u16(0) + i32(-7 shl 2 or 2)),
            record(0x27E, at("D2") + u16(0) + i32(0x3FF80000)), record(0x27E, at("E2") + u16(0) + i32(0x3FF80001)),
            record(0xBD, at("B3") + u16(0) + i32(5 shl 2 or 2) + u16(0) + i32(6 shl 2 or 2) + u16(2)),
        )
        assertEquals(
            listOf("A1 4664675213.05", "B1 0.1", "C1 0", "D1 100000000000000000000", "A2 1234", "B2 12.34", "C2 -7", "D2 1.5", "E2 0.015", "B3 5", "C3 6"), sheet.numbers(),
        )
    }

    @Test
    fun `reads the last results of formulas, truths and errors, and leaves out empty cells`() {
        fun special(kind: Int, value: Int = 0) = bytes(kind, 0, value, 0, 0, 0, 0xFF, 0xFF)
        val sheet = data(
            formula("A1", f64(42.5)), formula("B1", special(0)), record(0x4BC, ByteArray(4)), record(0x207, u16(3) + latin("São")), formula("C1", special(1, 1)),
            formula("D1", special(2, 0x2A)), formula("E1", special(3)), record(0x205, at("A2") + u16(0) + bytes(0, 0)), record(0x205, at("B2") + u16(0) + bytes(7, 1)),
            record(0x201, at("C2") + u16(0)), record(0xBE, at("D2") + u16(0, 0, 4)), record(0xE5, u16(1, 0, 1, 0, 3)),
        )
        assertEquals(
            listOf(Cell.Text(1, 2, "São"), Cell.Bool(1, 3, true), Cell.Error(1, 4, "#N/A"), Cell.Text(1, 5, "")), sheet.row(1)!!.cells.drop(1),
        )
        assertEquals("42.5", (sheet["A1"] as Cell.Number).raw)
        assertEquals(listOf(Cell.Bool(2, 1, false), Cell.Error(2, 2, "#DIV/0!")), sheet.row(2)!!.cells)
        assertEquals(listOf("A1:D2"), sheet.mergedRanges.map { it.toString() })
        assertContains(refused(file(formula("A1", special(0)), xlsNumber("B1", 1.0))), "without its text")
    }

    @Test
    fun `reads shared texts across records, with a change of width, formatting and phonetics`() {
        // The first text goes on in two bytes a character. The second is rich and has a phonetic part, both cut by the end of the record.
        val texts = record(0xFC, i32(4, 4) + u16(5) + latin("ab")) +
            record(0x3C, wide("cçd") + u16(2) + bytes(0x0C) + u16(1) + i32(6) + "xy".toByteArray() + bytes(9, 9)) +
            record(0x3C, bytes(9, 9, 8, 8, 8, 8, 8, 8) + u16(0) + bytes(0) + u16(1) + wide("€"))
        val sheet = data(label("A1", 0), label("B1", 1), label("C1", 2), label("D1", 3), xlsText("E1", "Acre"), globals = listOf(texts))
        assertEquals(listOf("abcçd", "xy", "", "€", "Acre"), sheet.row(1)!!.cells.map { (it as Cell.Text).value })
        assertContains(refused(file(label("A1", 9), globals = listOf(texts))), "points to no text")
    }

    @Test
    fun `tells dates by their format and reads both calendars`() {
        fun style(format: Int) = record(0xE0, u16(0, format) + ByteArray(16))
        val globals = listOf(record(0x41E, u16(164, 10) + latin("dd/mm/yyyy")), record(0x41E, u16(165, 4) + latin("0.00")), style(0), style(164), style(165), style(17))
        val sheet = data(xlsNumber("A1", 35431.0), xlsNumber("B1", 35431.0, 1), xlsNumber("C1", 35431.0, 2), xlsNumber("D1", 35431.0, 3), globals = globals)
        assertEquals(listOf(false, true, false, true), sheet.row(1)!!.cells.map { (it as Cell.Number).isDate })
        val day = 35431.toBigDecimal()
        assertEquals(LocalDate.of(1997, 1, 1), Xls.read(file(xlsNumber("A1", 1.0))).date(day))
        assertEquals(LocalDate.of(2001, 1, 2), Xls.read(file(xlsNumber("A1", 1.0), globals = listOf(record(0x22, u16(1))))).date(day))
    }

    @Test
    fun `lists sheets in order, says which are hidden, and leaves out charts and what is inside a sheet`() {
        val chart = part(0x20, listOf(xlsNumber("A1", 99.0)))
        val book = Xls.read(
            xls(XlsSheet("Um", listOf(xlsNumber("B2", 1.0), chart, xlsNumber("A1", 2.0))), XlsSheet("Gráfico", emptyList(), kind = 2), XlsSheet("Dois", emptyList(), state = 1)),
        )
        assertEquals(listOf("Um" to false, "Dois" to true), book.sheets.map { it.name to it.hidden })
        // Rows are put in order, and a missing cell is missing.
        assertEquals(listOf("A1 2", "B2 1"), book.sheets.first().numbers())
        assertNull(book.sheets.first()["B1"])
    }

    @Test
    fun `reads small and large containers`() {
        // Over 4,096 bytes the stream has sectors of its own, and over 7 MB the list of links no longer fits the header.
        listOf(1, 500, 520_000).forEach { count ->
            val sheet = data(*Array(count) { record(0x203, u16(it % 65_000, it / 65_000, 0) + f64(it.toDouble())) })
            assertEquals(count, sheet.rows.sumOf { it.cells.size })
            val last = count - 1
            assertEquals("$last", (sheet[last % 65_000 + 1, last / 65_000 + 1] as Cell.Number).raw)
        }
    }

    @Test
    fun `refuses what is encrypted, old, damaged or not a workbook`() {
        val one = listOf(XlsSheet("Data", listOf(xlsNumber("A1", 1.0))))
        val book = book(one)
        assertContains(refused(ole(book(one, listOf(record(0x2F, ByteArray(6)))))), "encrypted")
        assertContains(refused(ole(book, also = "EncryptedPackage")), "encrypted")
        assertContains(refused(ole(book(one, version = 0x0500))), "older than Excel 97")
        assertContains(refused(ole(book, name = "Book")), "older than Excel 97")
        assertContains(refused(ole(book, name = "WordDocument")), "No workbook")
        assertContains(refused("<html></html>".toByteArray()), "no OLE2 header")
        assertContains(refused(ByteArray(0)), "no OLE2 header")
        assertContains(refused(ole(book).let { it.copyOf(it.size - 100) }), "cut short")
        assertContains(refused(ole(book.copyOf(book.size - 4))), "cut short")
        assertContains(refused(ole(book(one + one))), "Two sheets named")
        assertContains(refused(file(xlsNumber("A1", 1.0), xlsNumber("A1", 2.0))), "twice")
        assertContains(refused(file(xlsNumber("A1", Double.NaN))), "not a number")
        assertContains(refused(file(record(0xD6, ByteArray(10)))), "before Excel 97")
    }

    @Test
    fun `refuses a chain that goes round, leaves the file or ends early`() {
        val large = book(listOf(XlsSheet("Data", (1..600).map { xlsNumber("A$it", 1.0) })))
        assertContains(refused(ole(large) { it[3] = 1 }), "circle")
        assertContains(refused(ole(large) { it[3] = 100_000 }), "broken")
        assertContains(refused(ole(large) { it[3] = FREE }), "broken")
        assertContains(refused(ole(large) { it[3] = END }), "cut short")
        assertContains(refused(ole(large) { it[0] = 0 }), "circle")
    }

    @Test
    fun `keeps within its limits`() {
        val texts = record(0xFC, i32(2, 2) + u16(3) + latin("abc") + u16(3) + latin("def"))
        val book = file(*Array(5) { xlsNumber("A${it + 1}", 1.0) }, globals = listOf(texts))
        Xls.read(book, Xls.Limits(cells = 7, characters = 6, sheets = 1))
        assertContains(refused(book, Xls.Limits(cells = 6)), "More than 6 cells")
        assertContains(refused(book, Xls.Limits(characters = 5)), "more than 5 characters")
        assertContains(refused(book, Xls.Limits(sheets = 0)), "More than 0 sheets")
        assertContains(refused(book, Xls.Limits(bytes = 1000)), "More than 1000 bytes")
        // A count of texts far beyond what is there ends where the records do.
        assertContains(refused(file(globals = listOf(record(0xFC, i32(1, 1_000_000) + u16(1) + latin("a"))))), "cut short")
    }
}
