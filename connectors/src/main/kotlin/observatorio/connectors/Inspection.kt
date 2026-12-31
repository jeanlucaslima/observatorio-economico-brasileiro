package observatorio.connectors

import java.io.IOException
import java.io.InputStream
import java.io.PushbackInputStream
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import observatorio.source.Archive
import observatorio.source.ArchiveLimits
import observatorio.source.Content
import observatorio.source.Scratch
import observatorio.source.boundedLines

/**
 * Describes a file in words: the entries of an archive, the sheets of a workbook, the first line and the number of lines of a text.
 *
 * For a person who decides how to read it. Everything is read to its end, so what it describes was also checked.
 * Something it cannot read is said, and does not stop the rest.
 */
fun describe(content: Content, scratch: Scratch): String = buildString {
    val start = content.open().use { it.readNBytes(4) }
    if (Archive.isZip(start)) {
        appendArchive(Archive.open(content, ArchiveLimits(nested = 1)), scratch, "")
    } else {
        append(content.open().use(::describeStream))
    }
}

private fun StringBuilder.appendArchive(archive: Archive, scratch: Scratch, indent: String) {
    if (archive.entries.any { it.name.equals("xl/workbook.xml", ignoreCase = true) }) return appendWorkbook(archive, indent)
    appendLine("${indent}Archive of ${archive.entries.size} entries")
    archive.entries.filter { !it.directory }.forEach { entry ->
        appendLine("$indent  ${entry.name}: ${entry.size} bytes, ${entry.packed} packed")
        try {
            // Whether an entry is an archive is told by its start, not by its name. Only then is it unpacked to a place of its own.
            if (archive.startsAsZip(entry.name)) archive.nested(entry.name, scratch) { appendArchive(it, scratch, "$indent    ") }
            else appendLine("$indent    ${archive.open(entry.name).use(::describeStream)}")
        } catch (e: IOException) {
            appendLine("$indent    Cannot be read: ${e.message}")
        } catch (e: UnreadableWorkbook) {
            appendLine("$indent    Cannot be read: ${e.message}")
        }
    }
}

private fun Archive.startsAsZip(name: String): Boolean = open(name).use { source ->
    // One byte at a time: the reader refuses an archive inside at its fourth.
    val start = ByteArray(4)
    try {
        for (i in 0..2) start[i] = source.read().also { if (it < 0) return false }.toByte()
        source.read()
        false
    } catch (_: IOException) {
        start[0] == 'P'.code.toByte() && start[1] == 'K'.code.toByte()
    }
}

private fun StringBuilder.appendWorkbook(archive: Archive, indent: String) {
    val book = Xlsx.stream(archive)
    appendLine("${indent}Workbook of ${book.sheets.size} sheets")
    book.sheets.forEach { sheet ->
        var rows = 0
        var cells = 0L
        var first: Row? = null
        var last = 0
        var header: Row? = null
        var labels = 0
        try {
            book.rows(sheet.name) { row ->
                rows++
                cells += row.cells.size
                if (first == null) first = row
                // Titles come first and stand alone, so the header is likelier the row near the top with most texts.
                val texts = row.cells.count { it is Cell.Text }
                if (rows <= HEADER_WITHIN && texts > labels) {
                    header = row
                    labels = texts
                }
                last = row.index
            }
            appendLine("$indent  '${sheet.name}'${if (sheet.hidden) ", hidden" else ""}: $rows rows with something, to row $last, $cells cells")
            first?.let { appendLine("$indent    first row: ${it.short()}") }
            header?.takeIf { it !== first }?.let { appendLine("$indent    most labels near the top: ${it.short()}") }
        } catch (e: UnreadableWorkbook) {
            appendLine("$indent  '${sheet.name}': cannot be read: ${e.message}")
        }
    }
}

private const val HEADER_WITHIN = 20

private fun Row.short() = "row $index, " + cells.take(12).joinToString(" | ") {
    when (it) {
        is Cell.Text -> it.value
        is Cell.Number -> it.raw
        is Cell.Bool -> it.value.toString()
        is Cell.Error -> it.code
    }.oneLine(40)
} + if (cells.size > 12) " | … ${cells.size} cells" else ""

private fun String.oneLine(most: Int) = replace(Regex("\\s+"), " ").trim().filterNot { it.isISOControl() }.let { if (it.length > most) it.take(most) + "…" else it }

/** A text if it reads as one throughout, and otherwise just bytes. Reads all of it. */
private fun describeStream(stream: InputStream): String {
    val source = PushbackInputStream(stream, 4096)
    val start = source.readNBytes(4096)
    source.unread(start)
    if (start.isEmpty()) return "Empty"
    if (start.any { it.toInt() in 0..8 }) {
        val size = source.transferTo(java.io.OutputStream.nullOutputStream())
        return "Not a text: $size bytes starting ${start.take(8).joinToString(" ") { "%02x".format(it) }}"
    }
    // Government files in Portuguese are one or the other. Bytes above 7F that do not form UTF-8 soon show it is not.
    val charset = if (reads(start, Charsets.UTF_8)) Charsets.UTF_8 else Charset.forName("windows-1252")
    var lines = 0L
    var header = ""
    try {
        boundedLines(source, charset).forEach {
            if (lines++ == 0L) header = it
        }
    } catch (e: CharacterCodingException) {
        return "Text that stops being $charset at line ${lines + 1}, starting ${header.oneLine(300)}"
    }
    return "Text, $charset, $lines lines, starting ${header.oneLine(300)}"
}

/** Only the start of a file, so a character cut at its end does not count. */
private fun reads(start: ByteArray, charset: Charset) = try {
    (0..3).any { cut -> runCatching { charset.newDecoder().decode(java.nio.ByteBuffer.wrap(start, 0, maxOf(0, start.size - cut))) }.isSuccess }
} catch (_: IllegalArgumentException) {
    false
}
