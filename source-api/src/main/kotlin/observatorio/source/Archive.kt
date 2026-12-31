package observatorio.source

import java.io.EOFException
import java.io.FilterInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.SeekableByteChannel
import java.nio.charset.Charset
import java.util.zip.CRC32
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream
import java.util.zip.ZipException

/** The archive breaks a rule of ours or of the format. Nothing read from it so far may be used. */
class UnsafeArchive(message: String) : ZipException(message)

private fun refuse(message: String): Nothing = throw UnsafeArchive(message)

/** Everything is counted while it unpacks, since a header is only a claim. */
data class ArchiveLimits(
    val entries: Int = 10_000,
    /** Bytes of one entry, once unpacked. */
    val entry: Long = 2L shl 30,
    /** Bytes of everything unpacked from this archive and those inside it. Reading an entry twice counts twice. */
    val total: Long = 8L shl 30,
    /** Unpacked against packed bytes of an entry, beyond its first [RATIO_FREE] bytes. Deflate can reach some 1,030. */
    val ratio: Int = 200,
    /** How many levels of archives inside archives may be opened. */
    val nested: Int = 0,
) {
    companion object {
        const val RATIO_FREE: Long = 1L shl 20
    }
}

/** [name] uses `/` and is relative, with no step up. [size] is what the archive claims, and is checked at the end of reading. */
data class ArchiveEntry(val name: String, val size: Long, val packed: Long, val directory: Boolean)

/**
 * A zip read from its own index, one entry at a time and never whole.
 *
 * Refuses, before anything is unpacked, whatever a data file has no use for: encrypted entries, links, names that are
 * absolute or step up, two entries of one name, entries that overlap. No name is ever used as a path on this machine.
 * An entry that is itself an archive can be opened only through [nested], and only as deep as the limits say.
 */
class Archive private constructor(private val content: Content, private val limits: ArchiveLimits, private val budget: Budget) {
    private class Budget(var left: Long)

    private class Indexed(val entry: ArchiveEntry, val method: Int, val crc: Long, val offset: Long, val rawName: ByteArray)

    private val index: Map<String, Indexed> = content.channel().use(::readIndex)

    /** In the order of the index. */
    val entries: List<ArchiveEntry> = index.values.map { it.entry }

    operator fun contains(name: String) = name in index

    /** What the entry unpacks to. Throws [UnsafeArchive] while being read as soon as a limit is passed, and at its end if its size or checksum is not as stated. */
    fun open(name: String): InputStream = open(name, asArchive = false)

    /** The archive that the entry [name] is, unpacked into [scratch] and gone from there after [use]. */
    fun <T> nested(name: String, scratch: Scratch, use: (Archive) -> T): T {
        if (limits.nested < 1) refuse("'$name' would be an archive inside an archive, which is not expected here")
        return open(name, asArchive = true).use { packed -> scratch.hold(packed, limits.entry) }.use { held ->
            use(Archive(held, limits.copy(nested = limits.nested - 1), budget))
        }
    }

    private fun open(name: String, asArchive: Boolean): InputStream {
        val found = index[name] ?: refuse("No entry '$name'")
        if (found.entry.directory) refuse("'$name' is a directory")
        val channel = content.channel()
        try {
            val header = channel.take(found.offset, LOCAL_HEADER)
            if (header.getInt(0) != LOCAL_SIGNATURE) refuse("'$name' is not where the index says")
            val nameLength = header.u16(26)
            if (!channel.take(found.offset + LOCAL_HEADER, nameLength).array().contentEquals(found.rawName)) refuse("'$name' has another name where it is stored")
            channel.position(found.offset + LOCAL_HEADER + nameLength + header.u16(28))
            val packed = Portion(java.nio.channels.Channels.newInputStream(channel), found.entry.packed)
            val inflater = Inflater(true)
            val unpacked = if (found.method == STORED) packed else object : InflaterInputStream(packed, inflater, 64 * 1024) {
                // Raw deflate data may need one more byte than there is, by the class's own documentation.
                private var padded = false

                override fun fill() {
                    len = `in`.read(buf, 0, buf.size)
                    if (len < 0) {
                        if (padded) throw EOFException("'$name' is cut short")
                        padded = true
                        buf[0] = 0
                        len = 1
                    }
                    inf.setInput(buf, 0, len)
                }

                override fun close() {
                    super.close()
                    inflater.end()
                }
            }
            return Counted(unpacked, found, asArchive)
        } catch (e: Throwable) {
            channel.close()
            throw e
        }
    }

    /** Counts, compares and checks what comes out. */
    private inner class Counted(source: InputStream, private val found: Indexed, private val asArchive: Boolean) : FilterInputStream(source) {
        private val crc = CRC32()
        private val start = ByteArray(4)
        private var count = 0L
        private var ended = false

        override fun read(): Int = ByteArray(1).let { if (read(it, 0, 1) < 0) -1 else it[0].toInt() and 0xFF }

        override fun read(target: ByteArray, offset: Int, length: Int): Int {
            if (ended) return -1
            if (length == 0) return 0
            val got = super.read(target, offset, length)
            val name = found.entry.name
            if (got < 0) {
                ended = true
                if (count != found.entry.size) refuse("'$name' unpacks to $count bytes, not the ${found.entry.size} stated")
                if (crc.value != found.crc) refuse("'$name' does not match its checksum")
                return -1
            }
            for (i in 0 until got) if (count + i < 4) start[(count + i).toInt()] = target[offset + i] else break
            crc.update(target, offset, got)
            count += got
            budget.left -= got
            if (count > limits.entry) refuse("'$name' unpacks to more than ${limits.entry} bytes")
            if (budget.left < 0) refuse("The archive unpacks to more than ${limits.total} bytes")
            if (count > ArchiveLimits.RATIO_FREE && count > limits.ratio * maxOf(found.entry.packed, 1)) refuse("'$name' unpacks to over ${limits.ratio} times its size")
            if (!asArchive && count >= 4 && isZip(start)) refuse("'$name' is an archive inside an archive")
            return got
        }

        override fun skip(n: Long): Long {
            val buffer = ByteArray(minOf(n, 8192L).coerceAtLeast(1).toInt())
            return if (n <= 0) 0 else maxOf(0, read(buffer, 0, buffer.size)).toLong()
        }

        override fun markSupported() = false
    }

    private fun readIndex(channel: SeekableByteChannel): Map<String, Indexed> {
        val size = channel.size()
        if (size < END_RECORD) refuse("Not a zip, or cut short")
        val tail = channel.take(maxOf(0, size - END_RECORD - 0xFFFF), minOf(size, END_RECORD + 0xFFFFL).toInt())
        // The record's own comment must reach the end exactly, or something inside a comment could pass for it.
        val at = (tail.capacity() - END_RECORD downTo 0).firstOrNull { tail.getInt(it) == END_SIGNATURE && it + END_RECORD + tail.u16(it + 20) == tail.capacity() }
            ?: refuse("Not a zip, or cut short")
        val endAt = size - tail.capacity() + at
        if (tail.u16(at + 4) != 0 || tail.u16(at + 6) != 0) refuse("A zip in several parts")
        var count = tail.u16(at + 10).toLong()
        var length = tail.u32(at + 12)
        var start = tail.u32(at + 16)
        if (count == 0xFFFFL || length == U32 || start == U32) {
            if (endAt >= ZIP64_LOCATOR) {
                val locator = channel.take(endAt - ZIP64_LOCATOR, ZIP64_LOCATOR)
                if (locator.getInt(0) == ZIP64_LOCATOR_SIGNATURE) {
                    val record = channel.take(locator.getLong(8), ZIP64_RECORD)
                    if (record.getInt(0) != ZIP64_SIGNATURE) refuse("The index is not where the zip says")
                    count = record.getLong(32)
                    length = record.getLong(40)
                    start = record.getLong(48)
                }
            }
        }
        if (count !in 0..limits.entries) refuse("More than ${limits.entries} entries")
        if (start < 0 || length < 0 || start > endAt || length > endAt - start) refuse("The index is not where the zip says")
        if (length > MAX_INDEX) refuse("The index takes $length bytes")

        val table = channel.take(start, length.toInt())
        val found = LinkedHashMap<String, Indexed>()
        var position = 0
        repeat(count.toInt()) {
            if (position + CENTRAL_HEADER > table.capacity() || table.getInt(position) != CENTRAL_SIGNATURE) refuse("The index lists $count entries, but $it can be read")
            val nameLength = table.u16(position + 28)
            val extraLength = table.u16(position + 30)
            val next = position + CENTRAL_HEADER + nameLength + extraLength + table.u16(position + 32)
            if (next > table.capacity()) refuse("The index is cut short")
            val entry = indexed(table, position, nameLength, extraLength)
            if (found.put(entry.entry.name, entry) != null) refuse("Two entries named '${entry.entry.name}'")
            position = next
        }
        if (position != table.capacity()) refuse("The index holds more than the $count entries it lists")
        // Entries that share bytes are the way to a bomb that no single ratio shows.
        found.values.sortedBy { it.offset }.let { sorted ->
            sorted.forEachIndexed { i, one ->
                val end = sorted.getOrNull(i + 1)?.offset ?: start
                if (one.offset < 0 || one.entry.packed < 0 || one.entry.size < 0 || one.offset + LOCAL_HEADER + one.rawName.size > end - one.entry.packed) {
                    refuse("'${one.entry.name}' overlaps what follows it")
                }
            }
        }
        return found
    }

    private fun indexed(table: ByteBuffer, at: Int, nameLength: Int, extraLength: Int): Indexed {
        val flags = table.u16(at + 8)
        val method = table.u16(at + 10)
        val raw = ByteArray(nameLength) { table.get(at + CENTRAL_HEADER + it) }
        val stored = raw.toString(if (flags and UTF8_NAME != 0) Charsets.UTF_8 else OLD_NAMES).replace('\\', '/')
        val directory = stored.endsWith("/")
        val name = stored.removeSuffix("/")
        if (name.isEmpty() || name.startsWith("/") || DRIVE.containsMatchIn(name) || name.split('/').any { it == ".." || it == "." || it.isEmpty() } || name.any { it.isISOControl() }) {
            refuse("An entry with an unsafe name: '${stored.filterNot { it.isISOControl() }.take(100)}'")
        }
        if (flags and ENCRYPTED != 0 || method == AES) refuse("'$name' is encrypted")
        if (method != STORED && method != DEFLATED) refuse("'$name' is packed in a way we do not read ($method)")
        // Only Unix and macOS keep the kind of a file here.
        val mode = if (table.u16(at + 4) shr 8 in UNIX_HOSTS) (table.u32(at + 38) shr 16).toInt() and 0xF000 else 0
        if (mode != 0 && mode != REGULAR && mode != DIRECTORY) refuse("'$name' is a link or a special file")

        var packed = table.u32(at + 20)
        var size = table.u32(at + 24)
        var offset = table.u32(at + 42)
        if (packed == U32 || size == U32 || offset == U32) {
            var extra = at + CENTRAL_HEADER + nameLength
            val end = extra + extraLength
            while (extra + 4 <= end) {
                val length = table.u16(extra + 2)
                val fieldEnd = extra + 4 + length
                if (fieldEnd > end) refuse("'$name' has a damaged header")
                if (table.u16(extra) == ZIP64_FIELD) {
                    var field = extra + 4
                    fun long(): Long {
                        if (field + 8 > fieldEnd) refuse("'$name' has a damaged header")
                        return table.getLong(field).also { field += 8 }
                    }
                    // Only those that did not fit are there, in this order.
                    if (size == U32) size = long()
                    if (packed == U32) packed = long()
                    if (offset == U32) offset = long()
                    break
                }
                extra = fieldEnd
            }
        }
        return Indexed(ArchiveEntry(name, size, packed, directory), method, table.u32(at + 16), offset, raw)
    }

    companion object {
        /** Reads the index, and nothing else yet. */
        fun open(content: Content, limits: ArchiveLimits = ArchiveLimits()) = Archive(content, limits, Budget(limits.total))

        /** Whether [start], the first bytes of a file, are those of a zip. */
        fun isZip(start: ByteArray) = start.size >= 4 && start[0] == 'P'.code.toByte() && start[1] == 'K'.code.toByte() &&
            (start[2].toInt() == 3 && start[3].toInt() == 4 || start[2].toInt() == 5 && start[3].toInt() == 6)

        private const val LOCAL_SIGNATURE = 0x04034B50
        private const val CENTRAL_SIGNATURE = 0x02014B50
        private const val END_SIGNATURE = 0x06054B50
        private const val ZIP64_SIGNATURE = 0x06064B50
        private const val ZIP64_LOCATOR_SIGNATURE = 0x07064B50
        private const val LOCAL_HEADER = 30
        private const val CENTRAL_HEADER = 46
        private const val END_RECORD = 22
        private const val ZIP64_LOCATOR = 20
        private const val ZIP64_RECORD = 56
        private const val ZIP64_FIELD = 1
        private const val U32 = 0xFFFFFFFFL
        private const val MAX_INDEX = 16L shl 20
        private const val STORED = 0
        private const val DEFLATED = 8
        private const val AES = 99
        private const val UTF8_NAME = 1 shl 11
        private const val ENCRYPTED = 1 or (1 shl 6) or (1 shl 13)
        private const val REGULAR = 0x8000
        private const val DIRECTORY = 0x4000
        private val UNIX_HOSTS = setOf(3, 19)
        private val DRIVE = Regex("^[A-Za-z]:")
        private val OLD_NAMES: Charset = if (Charset.isSupported("IBM437")) Charset.forName("IBM437") else Charsets.ISO_8859_1
    }
}

/** The next [left] bytes of [source], which is closed with it. */
private class Portion(source: InputStream, private var left: Long) : FilterInputStream(source) {
    override fun read(): Int = if (left <= 0) -1 else super.read().also { if (it >= 0) left-- else throw EOFException("The archive is cut short") }

    override fun read(target: ByteArray, offset: Int, length: Int): Int {
        if (left <= 0) return -1
        val got = super.read(target, offset, minOf(length.toLong(), left).toInt())
        if (got < 0) throw EOFException("The archive is cut short")
        left -= got
        return got
    }

    override fun skip(n: Long): Long = super.skip(minOf(n, left)).also { left -= it }

    override fun available() = minOf(super.available().toLong(), left).toInt()

    override fun markSupported() = false
}

private fun SeekableByteChannel.take(at: Long, length: Int): ByteBuffer {
    if (at < 0 || at + length > size()) refuse("Not a zip, or cut short")
    val buffer = ByteBuffer.allocate(length).order(ByteOrder.LITTLE_ENDIAN)
    position(at)
    while (buffer.hasRemaining()) if (read(buffer) < 0) refuse("Not a zip, or cut short")
    return buffer
}

private fun ByteBuffer.u16(at: Int) = getShort(at).toInt() and 0xFFFF

private fun ByteBuffer.u32(at: Int) = getInt(at).toLong() and 0xFFFFFFFFL
