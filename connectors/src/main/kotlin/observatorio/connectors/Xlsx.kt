package observatorio.connectors

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.util.BitSet
import java.util.zip.ZipInputStream
import javax.xml.XMLConstants
import javax.xml.stream.XMLInputFactory
import javax.xml.stream.XMLStreamConstants
import javax.xml.stream.XMLStreamException
import javax.xml.stream.XMLStreamReader
import observatorio.source.Archive

/** The bytes are not a workbook we can read in full. Nothing is returned in part, since a gap would look like an empty cell. */
internal class UnreadableWorkbook(message: String, cause: Throwable? = null) : IllegalArgumentException(message, cause)

private fun unreadable(message: String): Nothing = throw UnreadableWorkbook(message)

/**
 * Reads the cells of an XLSX workbook with nothing but the JDK, from memory to memory.
 *
 * Gives what the file stores: formulas are never evaluated, only their last stored result is read. A formula without
 * one looks like an empty cell. Styles are read only to tell dates from other numbers.
 */
internal object Xlsx {
    /** The files are downloads, so a small one must not be able to exhaust memory. [part] and [total] are bytes once unzipped. */
    data class Limits(
        val part: Int = 128 shl 20,
        val total: Int = 256 shl 20,
        /** Zip entries of any kind. */
        val parts: Int = 10_000,
        /** Cells in all sheets, plus shared strings and merged ranges. Each takes some 140 bytes, and the largest workbook known to us has 380,000. */
        val cells: Int = 2_000_000,
    )

    /** @throws UnreadableWorkbook for anything else than a whole workbook within [limits]. */
    fun read(bytes: ByteArray, limits: Limits = Limits()): Workbook = guarded { WorkbookReader(Unzipped(unzip(bytes, limits)), limits).read() }

    /** What a workbook read row by row may keep in memory: its texts, which most cells only point to. The rest is limited by the archive. */
    data class StreamLimits(val strings: Int = 1_000_000, val characters: Long = 64L shl 20)

    /**
     * Opens a workbook too large to hold. Its rows come one at a time from [StreamedWorkbook.rows], and hold the same cells
     * as [read] gives. Unlike [read], refuses a sheet whose rows are not in order, since they cannot be sorted without holding them.
     */
    fun stream(archive: Archive, limits: StreamLimits = StreamLimits()): StreamedWorkbook = guarded { StreamedWorkbook(WorkbookReader(Packed(archive), limits)) }

    internal inline fun <T> guarded(action: () -> T): T = try {
        action()
    } catch (e: UnreadableWorkbook) {
        throw e
    } catch (e: XMLStreamException) {
        throw UnreadableWorkbook("Malformed XML: ${e.message}", e)
    } catch (e: IOException) {
        throw UnreadableWorkbook("Damaged zip: ${e.message}", e)
    } catch (e: RuntimeException) {
        // The JDK's zip and XML readers also report bad input with unchecked exceptions, some of internal types.
        throw UnreadableWorkbook("Unreadable content: ${e.message}", e)
    }

    /** `A` is 1, as rows also start at 1. */
    fun columnIndex(letters: String): Int {
        require(letters.length in 1..3 && letters.all { it in 'A'..'Z' }) { "Not a column: '$letters'" }
        return letters.fold(0) { index, letter -> index * 26 + (letter - 'A' + 1) }
    }

    fun columnLetters(index: Int): String {
        require(index >= 1) { "Not a column: $index" }
        return generateSequence(index) { (it - 1) / 26 }.takeWhile { it > 0 }.map { 'A' + (it - 1) % 26 }.joinToString("").reversed()
    }
}

/** Sheets in the order of the tabs, as in [Workbook]. */
internal class StreamedWorkbook(private val reader: WorkbookReader) {
    class Tab(val name: String, val hidden: Boolean)

    val sheets: List<Tab> = reader.listed.map { Tab(it.name, it.hidden) }
    val date1904: Boolean get() = reader.date1904

    /**
     * Calls [action] with each row that holds something, from top to bottom. A sheet that turns out damaged throws
     * [UnreadableWorkbook] when the damage is reached, so nothing [action] was given counts until this returns.
     */
    fun rows(sheet: String, action: (Row) -> Unit) {
        val listed = requireNotNull(reader.listed.find { it.name == sheet }) { "No sheet '$sheet'" }
        // What the caller throws is the caller's, and not a damaged workbook.
        var thrown: Throwable? = null
        try {
            Xlsx.guarded {
                var last = 0
                reader.rows(listed, {}) {
                    if (it.index <= last) unreadable("'$sheet' has row ${it.index} after row $last")
                    last = it.index
                    try {
                        action(it)
                    } catch (e: Throwable) {
                        thrown = e
                        throw e
                    }
                }
            }
        } catch (e: UnreadableWorkbook) {
            throw thrown ?: e
        }
    }
}

/** A place in a sheet. Both numbers start at 1, so `B7` is row 7, column 2. */
internal data class Position(val row: Int, val column: Int) {
    override fun toString() = Xlsx.columnLetters(column) + row

    companion object {
        /** The size of a sheet in Excel. Nothing can be stored beyond it. */
        const val MAX_ROW = 1_048_576
        const val MAX_COLUMN = 16_384

        /** Null unless [ref] is a plain reference such as `B7`, within the size of a sheet. */
        fun parse(ref: String): Position? {
            val letters = ref.takeWhile { it in 'A'..'Z' }
            val digits = ref.substring(letters.length)
            if (letters.length !in 1..3 || digits.length !in 1..7 || digits[0] == '0' || !digits.all { it in '0'..'9' }) return null
            return Position(digits.toInt(), Xlsx.columnIndex(letters)).takeIf { it.row <= MAX_ROW && it.column <= MAX_COLUMN }
        }
    }
}

/** A rectangle, with both corners in it. */
internal data class CellRange(val first: Position, val last: Position) {
    operator fun contains(at: Position) = at.row in first.row..last.row && at.column in first.column..last.column

    override fun toString() = "$first:$last"
}

/** A cell that holds something. Empty ones, even if formatted, do not exist. */
internal sealed interface Cell {
    val row: Int
    val column: Int

    /** Where it is within its sheet, such as `B7`. */
    val ref: String get() = Position(row, column).toString()

    /** Also a date stored as ISO 8601 text (`t="d"`), exactly as written. */
    data class Text(override val row: Int, override val column: Int, val value: String) : Cell

    /** [value] is exactly the decimal in [raw], the text in the file. [isDate] says it is formatted as a date or time. */
    data class Number(override val row: Int, override val column: Int, val value: BigDecimal, val raw: String, val isDate: Boolean) : Cell

    data class Bool(override val row: Int, override val column: Int, val value: Boolean) : Cell

    /** An error shown in the cell, such as `#N/A`. */
    data class Error(override val row: Int, override val column: Int, val code: String) : Cell
}

/** A row that holds something, with its cells from left to right. */
internal class Row(val index: Int, val cells: List<Cell>) {
    operator fun get(column: Int): Cell? = cells.binarySearchBy(column) { it.column }.let { if (it >= 0) cells[it] else null }
}

/** [rows] go from top to bottom and leave out the empty ones. A merged range keeps its value in its first cell only. */
internal class Sheet(val name: String, val hidden: Boolean, val rows: List<Row>, val mergedRanges: List<CellRange>) {
    fun row(index: Int): Row? = rows.binarySearchBy(index) { it.index }.let { if (it >= 0) rows[it] else null }

    operator fun get(row: Int, column: Int): Cell? = row(row)?.get(column)

    operator fun get(ref: String): Cell? = requireNotNull(Position.parse(ref)) { "Not a cell reference: '$ref'" }.let { get(it.row, it.column) }
}

/** [sheets] are in the order of the tabs, hidden ones included. Chart sheets have no cells and are left out. */
internal class Workbook(val sheets: List<Sheet>, val date1904: Boolean) {
    fun sheet(name: String): Sheet? = sheets.find { it.name == name }

    /**
     * The day a number stands for, without its time. Whether it is meant as a date is up to the caller, as some are not formatted so.
     *
     * Null if it is no day: out of range, a time alone, or serial 60, which Excel shows as 29 February 1900, a day that never was.
     */
    fun date(serial: BigDecimal): LocalDate? {
        if (serial.signum() < 0 || serial >= BigDecimal(3_000_000)) return null
        val day = serial.setScale(0, RoundingMode.DOWN).toLong()
        return when {
            date1904 -> LocalDate.of(1904, 1, 1).plusDays(day)
            day == 0L || day == 60L -> null
            day < 60 -> LocalDate.of(1899, 12, 31).plusDays(day)
            else -> LocalDate.of(1899, 12, 30).plusDays(day)
        }.takeIf { it == null || it.year <= 9999 }
    }
}

/** The XML parts by lower-case name, as the format ignores case in them. Everything is unzipped, so everything counts. */
private fun unzip(bytes: ByteArray, limits: Xlsx.Limits): MutableMap<String, ByteArray> {
    if (bytes.size >= 4 && int(bytes, 0) == OLE_SIGNATURE) unreadable("An old .xls or an encrypted workbook, not an .xlsx")
    val listed = listedEntries(bytes) ?: unreadable("Not a zip, or cut short")
    val parts = mutableMapOf<String, ByteArray>()
    var count = 0
    var left = limits.total
    ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
        while (true) {
            val entry = zip.nextEntry ?: break
            if (++count > limits.parts) unreadable("More than ${limits.parts} parts")
            val allowed = minOf(limits.part, left)
            // The size in the header is only a claim, so count what comes out.
            val content = zip.readNBytes(allowed)
            if (zip.read() >= 0) unreadable("'${entry.name}' unzips to more than the $allowed bytes allowed")
            left -= content.size
            val name = entry.name.replace('\\', '/').removePrefix("/").lowercase()
            if (!name.endsWith(".xml") && !name.endsWith(".rels")) continue
            if (parts.put(name, content) != null) unreadable("Two parts named '$name'")
        }
    }
    // The stream stops quietly at anything that is not an entry.
    if (listed != count && listed != 0xFFFF) unreadable("The zip lists $listed parts, but $count can be read")
    return parts
}

private const val OLE_SIGNATURE = 0xE011CFD0.toInt()
private const val END_OF_ZIP = 0x06054B50

private fun int(bytes: ByteArray, at: Int) = (0..3).fold(0) { value, i -> value or (bytes[at + i].toInt() and 0xFF shl 8 * i) }

/** How many entries the record that ends every zip lists (0xFFFF if too many to say there), or null without such a record. */
private fun listedEntries(bytes: ByteArray): Int? =
    (bytes.size - 22 downTo maxOf(0, bytes.size - 22 - 0xFFFF)).firstOrNull { int(bytes, it) == END_OF_ZIP }?.let { int(bytes, it + 10) and 0xFFFF }

private class Relationship(val type: String, val part: String)

/** The XML parts of a workbook, by lower-case name. */
internal interface Parts {
    operator fun contains(part: String): Boolean

    fun open(part: String): InputStream
}

/** Lets go of each part once it is asked for: none is read twice. */
private class Unzipped(private val parts: MutableMap<String, ByteArray>) : Parts {
    override fun contains(part: String) = part in parts

    override fun open(part: String) = ByteArrayInputStream(parts.remove(part) ?: unreadable("'$part' is missing"))
}

private class Packed(private val archive: Archive) : Parts {
    private val names = archive.entries.filter { !it.directory }.groupBy { it.name.lowercase() }
        .mapValues { (name, same) -> same.singleOrNull()?.name ?: unreadable("Two parts named '$name'") }

    override fun contains(part: String) = part in names

    override fun open(part: String) = archive.open(names[part] ?: unreadable("'$part' is missing"))
}

internal class ListedSheet(val name: String, val hidden: Boolean, val part: String)

internal class WorkbookReader private constructor(private val parts: Parts, private val countCells: Boolean, private val most: Int, private val characters: Long) {
    constructor(parts: Parts, limits: Xlsx.Limits) : this(parts, true, limits.cells, Long.MAX_VALUE)

    constructor(parts: Parts, limits: Xlsx.StreamLimits) : this(parts, false, limits.strings, limits.characters)

    private var left = most
    private var strings: List<String> = emptyList()
    private var dateStyles = BitSet()
    var date1904 = false
        private set
    val listed: List<ListedSheet> = list()

    fun read() = Workbook(listed.map(::sheet), date1904)

    private fun list(): List<ListedSheet> {
        val workbook = relationships("").values.firstOrNull { it.type == "officeDocument" }?.part ?: "xl/workbook.xml"
        val related = relationships(workbook)
        related.values.firstOrNull { it.type == "sharedStrings" }?.let { strings = sharedStrings(it.part) }
        related.values.firstOrNull { it.type == "styles" }?.let { dateStyles = dateStyles(it.part) }

        val listed = mutableListOf<ListedSheet>()
        parse(workbook, "workbook") { xml ->
            xml.children { element ->
                when (element) {
                    "workbookPr" -> date1904 = xml["date1904"]?.let(::boolean) ?: false
                    "sheets" -> xml.children("sheet") {
                        val name = xml["name"] ?: unreadable("A sheet has no name")
                        val target = related[xml["id"]] ?: unreadable("Nothing says where sheet '$name' is")
                        if (target.type !in OTHER_SHEETS) listed += ListedSheet(name, xml["state"].let { it == "hidden" || it == "veryHidden" }, target.part)
                    }
                }
            }
        }
        if (listed.isEmpty()) unreadable("No sheets")
        listed.groupBy { it.name }.forEach { (name, same) -> if (same.size > 1) unreadable("Two sheets named '$name'") }
        listed.groupBy { it.part }.forEach { (part, same) -> if (same.size > 1) unreadable("Two sheets share '$part'") }
        return listed
    }

    /** What [source] refers to, by id. The empty name stands for the package itself. */
    private fun relationships(source: String): Map<String, Relationship> {
        val folder = source.substringBeforeLast('/', "")
        val part = "$folder/_rels/${source.substringAfterLast('/')}.rels".removePrefix("/")
        if (part !in parts) return emptyMap()
        val found = mutableMapOf<String, Relationship>()
        parse(part, "Relationships") { xml ->
            xml.children("Relationship") {
                val id = xml["Id"]
                val target = xml["Target"]
                if (id != null && target != null && xml["TargetMode"] != "External") {
                    // The last word is the same in the transitional and the strict format.
                    found[id] = Relationship(xml["Type"].orEmpty().substringAfterLast('/'), resolve(folder, target))
                }
            }
        }
        return found
    }

    private fun resolve(folder: String, target: String): String {
        val path = ArrayDeque<String>()
        (if (target.startsWith("/")) target else "$folder/$target").lowercase().split('/').forEach {
            when (it) {
                "", "." -> Unit
                ".." -> path.removeLastOrNull() ?: unreadable("'$target' is outside the workbook")
                else -> path += it
            }
        }
        return path.joinToString("/")
    }

    private fun sharedStrings(part: String): List<String> {
        val found = ArrayList<String>()
        var length = 0L
        parse(part, "sst") { xml ->
            xml.children("si") {
                spend()
                found += richText(xml)
                length += found.last().length
                if (length > characters) unreadable("Texts of more than $characters characters")
            }
        }
        return found
    }

    /** The text of all runs. Phonetic hints (`rPh`) are not part of it. */
    private fun richText(xml: Xml): String {
        val text = StringBuilder()
        xml.children { element ->
            when (element) {
                "t" -> text.append(xml.spacedText())
                "r" -> xml.children("t") { text.append(xml.spacedText()) }
            }
        }
        return unescape(text.toString())
    }

    /** Which cell styles show a date or time. */
    private fun dateStyles(part: String): BitSet {
        val custom = mutableMapOf<String, Boolean>()
        val formats = mutableListOf<String?>()
        parse(part, "styleSheet") { xml ->
            xml.children { element ->
                when (element) {
                    "numFmts" -> xml.children("numFmt") { custom[xml["numFmtId"].orEmpty()] = showsDate(xml["formatCode"].orEmpty()) }
                    "cellXfs" -> xml.children("xf") { formats += xml["numFmtId"] }
                }
            }
        }
        val dates = BitSet()
        formats.forEachIndexed { style, format -> dates[style] = custom[format] ?: (format?.toIntOrNull() in BUILT_IN_DATES) }
        return dates
    }

    private fun sheet(listed: ListedSheet): Sheet {
        val rows = ArrayList<Row>()
        val merged = mutableListOf<CellRange>()
        rows(listed, {
            spend()
            merged += it
        }) { rows += it }
        return Sheet(listed.name, listed.hidden, ordered(rows, { it.index }) { "'${listed.name}' has row $it twice" }, merged)
    }

    /** Every row that holds something, and every merged range, in the order of the file. */
    fun rows(listed: ListedSheet, onMerged: (CellRange) -> Unit, onRow: (Row) -> Unit) {
        val name = listed.name
        parse(listed.part, "worksheet") { xml ->
            xml.children { element ->
                when (element) {
                    "sheetData" -> {
                        var last = 0
                        xml.children("row") {
                            last = xml["r"]?.let { it.toIntOrNull() ?: unreadable("'$name' has a row '$it'") } ?: (last + 1)
                            if (last !in 1..Position.MAX_ROW) unreadable("'$name' has a row $last")
                            val cells = row(xml, name, last)
                            if (cells.isNotEmpty()) onRow(Row(last, cells))
                        }
                    }
                    "mergeCells" -> xml.children("mergeCell") {
                        onMerged(range(xml["ref"].orEmpty()) ?: unreadable("'$name' merges '${xml["ref"]}'"))
                    }
                }
            }
        }
    }

    private fun row(xml: Xml, sheet: String, row: Int): List<Cell> {
        val cells = ArrayList<Cell>()
        var last = 0
        xml.children("c") {
            val ref = xml["r"]
            if (ref == null) {
                if (++last > Position.MAX_COLUMN) unreadable("'$sheet' row $row is too long")
            } else {
                last = Position.parse(ref)?.takeIf { it.row == row }?.column ?: unreadable("'$sheet' has a cell '$ref' in row $row")
            }
            cell(xml, sheet, row, last)?.let {
                if (countCells) spend()
                cells += it
            }
        }
        cells.trimToSize()
        return ordered(cells, { it.column }) { "'$sheet' has ${Position(row, it)} twice" }
    }

    private fun cell(xml: Xml, sheet: String, row: Int, column: Int): Cell? {
        val type = xml["t"] ?: "n"
        val style = xml["s"]?.toIntOrNull() ?: 0
        var value: String? = null
        var inline: String? = null
        xml.children { element ->
            when (element) {
                "v" -> value = xml.text()
                "is" -> inline = richText(xml)
            }
        }
        if (type == "inlineStr") return inline?.let { Cell.Text(row, column, it) }
        val raw = value ?: return null
        // A formula may well give an empty text. An empty anything else is an empty cell.
        if (type == "str") return Cell.Text(row, column, unescape(raw))
        val trimmed = raw.trim().ifEmpty { return null }
        fun bad(): Nothing = unreadable("'$sheet' ${Position(row, column)} holds '${raw.take(50)}', which does not fit type '$type'")
        return when (type) {
            "n" -> {
                if (trimmed.length > MAX_DIGITS || !NUMBER.matches(trimmed)) bad()
                Cell.Number(row, column, BigDecimal(trimmed), raw, style >= 0 && dateStyles[style])
            }
            "s" -> Cell.Text(row, column, trimmed.toIntOrNull()?.let(strings::getOrNull) ?: bad())
            "b" -> Cell.Bool(row, column, boolean(trimmed))
            "e" -> Cell.Error(row, column, trimmed)
            "d" -> Cell.Text(row, column, trimmed)
            else -> bad()
        }
    }

    private fun range(ref: String): CellRange? {
        val first = Position.parse(ref.substringBefore(':')) ?: return null
        val last = Position.parse(ref.substringAfter(':')) ?: return null
        return CellRange(first, last).takeIf { first.row <= last.row && first.column <= last.column }
    }

    /** Files should be in order already. One that says two things about the same place cannot be trusted. */
    private inline fun <T> ordered(items: List<T>, crossinline key: (T) -> Int, twice: (Int) -> String): List<T> {
        if ((1 until items.size).all { key(items[it - 1]) < key(items[it]) }) return items
        val sorted = items.sortedBy { key(it) }
        (1 until sorted.size).firstOrNull { key(sorted[it - 1]) == key(sorted[it]) }?.let { unreadable(twice(key(sorted[it]))) }
        return sorted
    }

    private fun boolean(text: String) = when (text) {
        "1", "true" -> true
        "0", "false" -> false
        else -> unreadable("'${text.take(50)}' is neither true nor false")
    }

    private fun spend() {
        if (--left < 0) unreadable("More than $most ${if (countCells) "cells, strings and merged ranges" else "texts"}")
    }

    /** Reads [part] to its end, so that one cut short is noticed. */
    private fun parse(part: String, root: String, action: (Xml) -> Unit) {
        parts.open(part).use { bytes -> parse(XML.createXMLStreamReader(bytes), part, root, action) }
    }

    private fun parse(reader: XMLStreamReader, part: String, root: String, action: (Xml) -> Unit) {
        try {
            val xml = Xml(reader)
            while (xml.next() != XMLStreamConstants.START_ELEMENT) Unit
            if (reader.localName != root) unreadable("'$part' holds '${reader.localName}', not '$root'")
            action(xml)
            while (reader.hasNext()) xml.next()
        } catch (e: XMLStreamException) {
            throw UnreadableWorkbook("Malformed XML in '$part': ${e.message}", e)
        } finally {
            reader.close()
        }
    }

    private companion object {
        val OTHER_SHEETS = setOf("chartsheet", "dialogsheet", "xlMacrosheet", "xlIntlMacrosheet")

        /** Excel writes at most 17 digits, but others write more. Neither may write an exponent of thousands, which would explode in plain notation. */
        val NUMBER = Regex("""[+-]?([0-9]+\.?[0-9]*|\.[0-9]+)([eE][+-]?[0-9]{1,3})?""")
        const val MAX_DIGITS = 400

        /** The JDK's own, whatever else is on the classpath. Nothing outside the bytes can be reached. */
        val XML: XMLInputFactory = XMLInputFactory.newDefaultFactory().apply {
            setProperty(XMLInputFactory.SUPPORT_DTD, false)
            setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false)
            setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "")
            setXMLResolver { _, _, _, _ -> throw XMLStreamException("External entities are refused") }
        }
    }
}

/** Walks down the elements we know and skips all others. Names are compared without namespace, so the strict format works too. */
private class Xml(private val reader: XMLStreamReader) {
    private var depth = 0
    private val preserved = BitSet()

    operator fun get(attribute: String): String? = reader.getAttributeValue(null, attribute)

    fun next(): Int {
        val event = reader.next()
        when (event) {
            XMLStreamConstants.START_ELEMENT -> {
                if (++depth > MAX_DEPTH) unreadable("Elements nested deeper than $MAX_DEPTH")
                preserved[depth] = reader.getAttributeValue(XMLConstants.XML_NS_URI, "space")?.let { it == "preserve" } ?: preserved[depth - 1]
            }
            XMLStreamConstants.END_ELEMENT -> depth--
            // No spreadsheet program writes one, and entities are the usual way to attack an XML reader.
            XMLStreamConstants.DTD, XMLStreamConstants.ENTITY_REFERENCE -> unreadable("A document type or an entity, which no workbook needs")
        }
        return event
    }

    /** Calls [action] at each child of the current element, and ends after that element. What [action] does not read is skipped. */
    inline fun children(action: (String) -> Unit) {
        val level = depth
        while (true) {
            next()
            if (depth < level) return
            if (depth > level) {
                action(reader.localName)
                while (depth > level) next()
            }
        }
    }

    inline fun children(name: String, action: () -> Unit) = children { if (it == name) action() }

    /** The text directly in the current element. */
    fun text(): String {
        val level = depth
        var first: String? = null
        var all: StringBuilder? = null
        while (true) {
            val event = next()
            if (depth < level) return all?.toString() ?: first.orEmpty()
            if (depth > level || (event != XMLStreamConstants.CHARACTERS && event != XMLStreamConstants.CDATA && event != XMLStreamConstants.SPACE)) continue
            // Nearly always in one piece.
            if (first == null) first = reader.text else all = (all ?: StringBuilder(first)).append(reader.text)
        }
    }

    /** Like Excel, drops spaces around the text unless told to keep them. */
    fun spacedText(): String {
        val keep = preserved[depth]
        return text().let { text -> if (keep) text else text.trim { it == ' ' || it == '\t' || it == '\n' || it == '\r' } }
    }

    private companion object {
        const val MAX_DEPTH = 256
    }
}

private val ESCAPE = Regex("_x([0-9A-Fa-f]{4})_")

/** `_x000D_` stands for a character XML cannot hold, and `_x005F_` for an underscore that would otherwise start such a code. */
private fun unescape(text: String): String =
    if ("_x" !in text) text else ESCAPE.replace(text) { it.groupValues[1].toInt(16).toChar().toString() }

/** The numbers of the formats Excel knows without a format code. 27 to 36 and 50 to 58 are dates in East Asian versions. */
internal val BUILT_IN_DATES = (14..22) + (27..36) + (45..47) + (50..58)

/** Whether a format code has a day, month, year or time in it, apart from literal text, colours, currencies and conditions. */
internal fun showsDate(code: String) = LITERAL.replace(code, "").any { it in "ymdhsYMDHS" }

private val LITERAL = Regex(""""[^"]*"?|\\.|_.|\*.|\[[^\]]*]?""")
