package observatorio.connectors

import java.math.BigDecimal
import java.util.BitSet
import java.util.TreeMap

private fun unreadable(message: String): Nothing = throw UnreadableWorkbook(message)

private fun ByteArray.u8(at: Int) = this[at].toInt() and 0xFF
private fun ByteArray.u16(at: Int) = u8(at) or (u8(at + 1) shl 8)
private fun ByteArray.i32(at: Int) = u16(at) or (u16(at + 2) shl 16)
private fun ByteArray.i64(at: Int) = (i32(at).toLong() and 0xFFFFFFFFL) or (i32(at + 4).toLong() shl 32)

/**
 * Reads the cells of an old binary workbook (`.xls`, as Excel 97 to 2003 wrote it) with nothing but the JDK.
 *
 * Gives the same [Workbook] as [Xlsx] and follows the same rules: what the file stores and nothing else. No formula is
 * evaluated, only its last stored result is read. An encrypted file, one of an older Excel (BIFF5), and whatever is not
 * understood are refused whole. The format is described in Microsoft's [MS-CFB] (the container) and [MS-XLS].
 */
internal object Xls {
    data class Limits(
        /** Of the whole file. Nothing in it is packed, so this also bounds what is held. */
        val bytes: Int = 64 shl 20,
        val sheets: Int = 1_000,
        /** Cells in all sheets, plus shared strings and merged ranges. */
        val cells: Int = 2_000_000,
        /** In all shared strings and texts of cells. */
        val characters: Int = 64 shl 20,
    )

    /** Whether the bytes start as an OLE2 file does. It may still be another kind of document. */
    fun looksLike(bytes: ByteArray) = bytes.size >= 8 && bytes.i64(0) == OLE_SIGNATURE

    /** @throws UnreadableWorkbook for anything else than a whole workbook within [limits]. */
    fun read(bytes: ByteArray, limits: Limits = Limits()): Workbook = Xlsx.guarded {
        if (bytes.size > limits.bytes) unreadable("More than ${limits.bytes} bytes")
        BinaryWorkbook(CompoundFile(bytes).workbook(), limits).read()
    }

    private val OLE_SIGNATURE = 0xE11AB1A1E011CFD0uL.toLong()
}

/** The container: a small file system of sectors, linked by a table of what follows what (FAT). */
private class CompoundFile(private val bytes: ByteArray) {
    private val sectorSize: Int
    private val sectors: Int
    private val next: IntArray
    private val miniCutoff: Int
    private val directory: ByteArray

    init {
        if (!Xls.looksLike(bytes) || bytes.size < HEADER) unreadable("Not an .xls: no OLE2 header")
        val version = bytes.u16(26)
        sectorSize = 1 shl bytes.u16(30)
        if (bytes.u16(28) != 0xFFFE || bytes.u16(32) != 6 || (version to sectorSize) !in setOf(3 to 512, 4 to 4096)) unreadable("An OLE2 version we do not know: $version")
        if (bytes.size % sectorSize != 0) unreadable("The file is cut short: ${bytes.size} bytes are no whole number of sectors")
        // The header takes the place of the first sector.
        sectors = bytes.size / sectorSize - 1
        miniCutoff = bytes.i32(56)
        if (miniCutoff != MINI_CUTOFF) unreadable("An OLE2 file with small streams up to $miniCutoff bytes")
        next = links()
        directory = chain(bytes.i32(48), "The directory")
    }

    private fun sector(index: Int): ByteArray {
        if (index !in 0 until sectors) unreadable("Sector $index is not in the file")
        val at = (index + 1) * sectorSize
        return bytes.copyOfRange(at, at + sectorSize)
    }

    private fun links(): IntArray {
        val declared = bytes.i32(44)
        if (declared !in 1..sectors) unreadable("$declared sectors of links in a file of $sectors")
        val parts = ArrayList<Int>()
        fun add(sector: Int) {
            if (sector != FREE) parts += sector
        }
        repeat(HEADER_LINKS) { add(bytes.i32(76 + 4 * it)) }
        // Files over 7 MB list the rest in sectors chained by their last number.
        var more = bytes.i32(68)
        repeat(bytes.i32(72).also { if (it !in 0..sectors) unreadable("$it sectors list the links") }) {
            val listed = sector(more)
            for (at in 0 until sectorSize - 4 step 4) add(listed.i32(at))
            more = listed.i32(sectorSize - 4)
        }
        if (more != END && more != FREE) unreadable("The list of links goes on after its end")
        if (parts.size != declared || parts.distinct().size != declared) unreadable("$declared sectors of links are declared, ${parts.size} are listed")
        val perSector = sectorSize / 4
        return IntArray(declared * perSector).also { links ->
            parts.forEachIndexed { i, part -> sector(part).let { s -> for (j in 0 until perSector) links[i * perSector + j] = s.i32(4 * j) } }
        }
    }

    /** Follows [links] from [first] to the end, and refuses a chain that returns to where it was. */
    private fun follow(first: Int, links: IntArray, what: String): List<Int> {
        val seen = BitSet()
        val found = ArrayList<Int>()
        var at = first
        while (at != END) {
            if (at !in links.indices) unreadable("$what is broken: $at does not follow anything")
            if (seen[at]) unreadable("$what goes round in a circle")
            seen.set(at)
            found += at
            at = links[at]
        }
        return found
    }

    private fun chain(first: Int, what: String): ByteArray {
        val found = follow(first, next, what)
        val all = ByteArray(found.size * sectorSize)
        found.forEachIndexed { i, index -> sector(index).copyInto(all, i * sectorSize) }
        return all
    }

    private inner class Entry(index: Int) {
        private val at = index * ENTRY
        val name = directory.u16(at + 64).let { length ->
            if (length !in 0..64 || length % 2 != 0) unreadable("An entry with a name of $length bytes")
            String(directory, at, maxOf(0, length - 2), Charsets.UTF_16LE)
        }
        val type = directory.u8(at + 66)
        val siblings = listOf(directory.i32(at + 68), directory.i32(at + 72))
        val child = directory.i32(at + 76)
        val start = directory.i32(at + 116)

        /** In version 3 the upper half may hold anything. */
        val size = (if (sectorSize == 512) directory.i32(at + 120).toLong() and 0xFFFFFFFFL else directory.i64(at + 120))
            .let { if (it in 0..bytes.size) it.toInt() else unreadable("'$name' takes $it bytes in a file of ${bytes.size}") }
    }

    /** The stream with the workbook, at the top level only: a document embedded in it may have one of its own. */
    fun workbook(): ByteArray {
        val root = Entry(0)
        if (root.type != ROOT) unreadable("The directory has no root")
        val top = mutableMapOf<String, Entry>()
        val pending = ArrayDeque(listOf(root.child))
        val seen = BitSet()
        while (pending.isNotEmpty()) {
            val index = pending.removeLast()
            if (index == FREE) continue
            if (index !in 0 until directory.size / ENTRY || seen[index]) unreadable("The directory is broken")
            seen.set(index)
            val entry = Entry(index)
            if (top.put(entry.name.lowercase(), entry) != null) unreadable("Two entries named '${entry.name}'")
            pending += entry.siblings
        }
        if ("encryptedpackage" in top) unreadable("An encrypted workbook")
        val book = top["workbook"]?.takeIf { it.type == STREAM } ?: unreadable(if ("book" in top) "A workbook older than Excel 97" else "No workbook in it, but ${top.keys}")
        val stream = if (book.size >= miniCutoff) {
            chain(book.start, "The workbook")
        } else {
            // Small streams are cut in pieces of 64 bytes, kept together in a stream of the root.
            val room = chain(root.start, "The small streams")
            val links = chain(bytes.i32(60), "The links of small streams").let { all -> IntArray(all.size / 4) { all.i32(4 * it) } }
            follow(book.start, links, "The workbook").fold(ByteArray(0)) { all, piece ->
                if (piece >= room.size / MINI) unreadable("Small sector $piece is not in the file")
                all + room.copyOfRange(piece * MINI, (piece + 1) * MINI)
            }
        }
        if (stream.size < book.size) unreadable("The workbook is cut short: ${stream.size} of ${book.size} bytes")
        return stream.copyOf(book.size)
    }

    private companion object {
        const val HEADER = 512
        const val HEADER_LINKS = 109
        const val MINI_CUTOFF = 4096
        const val MINI = 64
        const val ENTRY = 128
        const val STREAM = 2
        const val ROOT = 5
        const val FREE = -1
        const val END = -2
    }
}

/** The records of the `Workbook` stream: first those of the whole book, then those of each sheet. */
private class BinaryWorkbook(private val stream: ByteArray, private val limits: Xls.Limits) {
    private class Tab(val name: String, val hidden: Boolean, val at: Int)

    private class Record(val type: Int, val data: ByteArray, val end: Int)

    private var left = limits.cells
    private var characters = limits.characters
    private var strings: List<String> = emptyList()
    private var dateStyles = BitSet()
    private var date1904 = false

    private fun record(at: Int): Record {
        if (at < 0 || at + 4 > stream.size) unreadable("The workbook is cut short at byte $at")
        val end = at + 4 + stream.u16(at + 2)
        if (end > stream.size) unreadable("A record at byte $at goes past the end")
        return Record(stream.u16(at), stream.copyOfRange(at + 4, end), end)
    }

    /** Calls [action] with every record of the part starting at [at], but not with those of a chart inside it. */
    private inline fun records(at: Int, kind: Int, action: (Record) -> Unit) {
        val start = record(at)
        if (start.type != BOF) unreadable("No part of a workbook starts at byte $at")
        if (start.data.u16(0) != BIFF8) unreadable("A workbook older than Excel 97")
        if (start.data.u16(2) != kind) unreadable("A part of kind ${start.data.u16(2)} at byte $at, not $kind")
        var depth = 1
        var next = start.end
        while (true) {
            val record = record(next)
            next = record.end
            when (record.type) {
                BOF -> depth++
                EOF -> if (--depth == 0) return
                else -> if (depth == 1) action(record)
            }
        }
    }

    fun read(): Workbook {
        val tabs = mutableListOf<Tab>()
        val formats = mutableMapOf<Int, Boolean>()
        val styles = mutableListOf<Int>()
        records(0, GLOBALS) {
            val data = it.data
            when (it.type) {
                FILEPASS -> unreadable("An encrypted workbook")
                DATE1904 -> date1904 = data.u16(0) == 1
                FORMAT -> formats[data.u16(0)] = showsDate(Pieces(data, it.end).text(2, wide = true))
                XF -> styles += data.u16(2)
                BOUNDSHEET -> {
                    val name = Pieces(data, it.end).text(6, wide = false)
                    // Charts, macros and Visual Basic modules have no cells we read.
                    if (data.u8(5) == WORKSHEET) tabs += Tab(name, data.u8(4) and 3 != 0, data.i32(0))
                    if (tabs.size > limits.sheets) unreadable("More than ${limits.sheets} sheets")
                }
                SST -> strings = Pieces(data, it.end).shared()
            }
        }
        styles.forEachIndexed { style, format -> dateStyles[style] = formats[format] ?: (format in BUILT_IN_DATES) }
        if (tabs.isEmpty()) unreadable("No sheets")
        tabs.groupBy { it.name }.forEach { (name, same) -> if (same.size > 1) unreadable("Two sheets named '$name'") }
        if (tabs.distinctBy { it.at }.size != tabs.size) unreadable("Two sheets at the same place")
        return Workbook(tabs.map(::sheet), date1904)
    }

    private fun sheet(tab: Tab): Sheet {
        val rows = TreeMap<Int, TreeMap<Int, Cell>>()
        val merged = mutableListOf<CellRange>()
        // A formula that gives a text is followed by a record with it.
        var awaiting: Position? = null
        fun put(cell: Cell) {
            if (cell.column > MAX_COLUMN) unreadable("'${tab.name}' has a column ${cell.column}")
            spend()
            if (rows.getOrPut(cell.row) { TreeMap() }.put(cell.column, cell) != null) unreadable("'${tab.name}' has ${cell.ref} twice")
        }
        records(tab.at, SHEET) { record ->
            val data = record.data
            if (awaiting != null && record.type in CELLS) unreadable("'${tab.name}' $awaiting has a formula without its text")
            fun position() = Position(data.u16(0) + 1, data.u16(2) + 1)
            fun number(at: Position, style: Int, value: Double) = put(numeric(at, value, dateStyles[style]))
            when (record.type) {
                NUMBER -> number(position(), data.u16(4), Double.fromBits(data.i64(6)))
                RK -> number(position(), data.u16(4), rk(data.i32(6)))
                MULRK -> {
                    val first = position()
                    val count = (data.size - 6) / 6
                    if (data.size != 6 + 6 * count || data.u16(data.size - 2) != first.column - 1 + count - 1) unreadable("'${tab.name}' has a damaged row of numbers at $first")
                    repeat(count) { number(first.copy(column = first.column + it), data.u16(4 + 6 * it), rk(data.i32(6 + 6 * it))) }
                }
                LABELSST -> position().let { put(Cell.Text(it.row, it.column, strings.getOrNull(data.i32(6)) ?: unreadable("'${tab.name}' $it points to no text"))) }
                LABEL -> position().let { put(Cell.Text(it.row, it.column, counted(Pieces(data, record.end).text(6, wide = true)))) }
                BOOLERR -> position().let { put(logical(it, data.u8(6), isError = data.u8(7) == 1)) }
                FORMULA -> {
                    val at = position()
                    // A result that is no number is marked by what would be the end of one.
                    if (data.u16(12) != 0xFFFF) {
                        number(at, data.u16(4), Double.fromBits(data.i64(6)))
                    } else when (data.u8(6)) {
                        0 -> awaiting = at
                        1 -> put(logical(at, data.u8(8), isError = false))
                        2 -> put(logical(at, data.u8(8), isError = true))
                        3 -> put(Cell.Text(at.row, at.column, ""))
                        else -> unreadable("'${tab.name}' $at has a result of an unknown kind")
                    }
                }
                STRING -> awaiting?.let {
                    put(Cell.Text(it.row, it.column, counted(Pieces(data, record.end).text(0, wide = true))))
                    awaiting = null
                }
                MERGED -> repeat(data.u16(0)) {
                    val at = 2 + 8 * it
                    spend()
                    merged += CellRange(Position(data.u16(at) + 1, data.u16(at + 4) + 1), Position(data.u16(at + 2) + 1, data.u16(at + 6) + 1))
                }
                RSTRING, in OLD_CELLS -> unreadable("'${tab.name}' has cells written as before Excel 97")
            }
        }
        if (awaiting != null) unreadable("'${tab.name}' $awaiting has a formula without its text")
        return Sheet(tab.name, tab.hidden, rows.map { (index, cells) -> Row(index, cells.values.toList()) }, merged)
    }

    /** The shortest decimal that stands for the stored number, which is also what Excel shows and what an `.xlsx` usually has. */
    private fun numeric(at: Position, value: Double, isDate: Boolean): Cell {
        if (!value.isFinite()) unreadable("$at is not a number")
        val decimal = BigDecimal(value.toString()).stripTrailingZeros().let { if (it.scale() < 0) it.setScale(0) else it }
        return Cell.Number(at.row, at.column, decimal, decimal.toPlainString(), isDate)
    }

    /** Four bytes for a number: 30 bits of a whole number, or the upper 30 of a floating one, and whether to divide by 100. */
    private fun rk(bits: Int): Double {
        val value = if (bits and 2 != 0) (bits shr 2).toDouble() else Double.fromBits((bits and 3.inv()).toLong() shl 32)
        return if (bits and 1 != 0) value / 100 else value
    }

    private fun logical(at: Position, value: Int, isError: Boolean): Cell = when {
        isError -> Cell.Error(at.row, at.column, ERRORS[value] ?: unreadable("$at has an unknown error $value"))
        value in 0..1 -> Cell.Bool(at.row, at.column, value == 1)
        else -> unreadable("$at is neither true nor false")
    }

    private fun counted(text: String): String {
        characters -= text.length
        if (characters < 0) unreadable("Texts of more than ${limits.characters} characters")
        return text
    }

    private fun spend() {
        if (--left < 0) unreadable("More than ${limits.cells} cells, strings and merged ranges")
    }

    /** A record and those that continue it. What runs over the end of one goes on in the next, and a text says again how it is written. */
    private inner class Pieces(private var piece: ByteArray, private var next: Int) {
        private var at = 0

        private fun turn() {
            val record = record(next)
            if (record.type != CONTINUE) unreadable("A text is cut short")
            piece = record.data
            next = record.end
            at = 0
        }

        private fun byte(): Int {
            while (at == piece.size) turn()
            return piece.u8(at++)
        }

        private fun short() = byte() or (byte() shl 8)

        private fun int() = short() or (short() shl 16)

        private fun skip(count: Long) {
            var left = count
            while (left > 0) {
                while (at == piece.size) turn()
                val step = minOf(left, (piece.size - at).toLong()).toInt()
                at += step
                left -= step
            }
        }

        private fun characters(count: Int, flags: Int): String {
            val text = StringBuilder()
            var two = flags and 1 != 0
            while (text.length < count) {
                while (at == piece.size) {
                    turn()
                    two = byte() and 1 != 0
                }
                val width = if (two) 2 else 1
                val step = minOf(count - text.length, (piece.size - at) / width)
                if (step == 0) unreadable("A character is cut in half")
                text.append(String(piece, at, step * width, if (two) Charsets.UTF_16LE else Charsets.ISO_8859_1))
                at += step * width
            }
            return text.toString()
        }

        /** A text on its own, starting at byte [from]. Its length takes two bytes if [wide]. */
        fun text(from: Int, wide: Boolean): String {
            at = from
            val length = if (wide) short() else byte()
            // An empty text may end before its flags.
            if (length == 0) return ""
            return rich(length)
        }

        /** The formatting of its parts and its phonetic reading are skipped. */
        private fun rich(length: Int): String {
            val flags = byte()
            if (flags and 0xF2 != 0) unreadable("A text written in an unknown way ($flags)")
            val runs = if (flags and 8 != 0) short() else 0
            val phonetic = if (flags and 4 != 0) int() else 0
            if (phonetic < 0) unreadable("A text with $phonetic bytes of phonetic reading")
            return characters(length, flags).also { skip(4L * runs + phonetic) }
        }

        fun shared(): List<String> {
            at = 4
            val count = int()
            if (count < 0) unreadable("$count shared strings")
            val found = ArrayList<String>()
            repeat(count) {
                spend()
                found += counted(rich(short()))
            }
            return found
        }
    }

    private companion object {
        const val BIFF8 = 0x0600
        const val GLOBALS = 0x0005
        const val SHEET = 0x0010
        const val WORKSHEET = 0
        const val MAX_COLUMN = 256

        const val BOF = 0x0809
        const val EOF = 0x000A
        const val CONTINUE = 0x003C
        const val FILEPASS = 0x002F
        const val DATE1904 = 0x0022
        const val FORMAT = 0x041E
        const val XF = 0x00E0
        const val BOUNDSHEET = 0x0085
        const val SST = 0x00FC
        const val NUMBER = 0x0203
        const val RK = 0x027E
        const val MULRK = 0x00BD
        const val LABELSST = 0x00FD
        const val LABEL = 0x0204
        const val BOOLERR = 0x0205
        const val FORMULA = 0x0006
        const val STRING = 0x0207
        const val MERGED = 0x00E5
        const val RSTRING = 0x00D6
        const val BLANK = 0x0201
        const val MULBLANK = 0x00BE
        val CELLS = setOf(NUMBER, RK, MULRK, LABELSST, LABEL, BOOLERR, FORMULA, RSTRING, BLANK, MULBLANK)

        /** INTEGER, NUMBER, LABEL, BOOLERR and the formulas of BIFF2 to BIFF4, which no BIFF8 sheet has. */
        val OLD_CELLS = setOf(0x0002, 0x0003, 0x0004, 0x0005, 0x0206, 0x0406)

        val ERRORS = mapOf(0x00 to "#NULL!", 0x07 to "#DIV/0!", 0x0F to "#VALUE!", 0x17 to "#REF!", 0x1D to "#NAME?", 0x24 to "#NUM!", 0x2A to "#N/A")
    }
}
