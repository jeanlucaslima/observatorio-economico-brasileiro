package observatorio.source

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import java.nio.charset.CharacterCodingException
import java.nio.file.FileSystems
import java.nio.file.Files
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull

private fun zip(vararg entries: Pair<String, ByteArray>, method: Int = ZipEntry.DEFLATED): ByteArray = ByteArrayOutputStream().also { out ->
    ZipOutputStream(out).use { zip ->
        entries.forEach { (name, bytes) ->
            val entry = ZipEntry(name)
            if (method == ZipEntry.STORED) {
                entry.method = method
                entry.size = bytes.size.toLong()
                entry.crc = CRC32().apply { update(bytes) }.value
            }
            zip.putNextEntry(entry)
            zip.write(bytes)
            zip.closeEntry()
        }
    }
}.toByteArray()

class ArchiveTest {
    private val text = "mês;valor\n".repeat(500).toByteArray()

    private fun open(bytes: ByteArray, limits: ArchiveLimits = ArchiveLimits()) = Archive.open(BytesContent(bytes), limits)

    private fun Archive.bytes(name: String) = open(name).use { it.readBytes() }

    private fun refused(says: String, bytes: ByteArray, limits: ArchiveLimits = ArchiveLimits()) {
        val refusal = assertFailsWith<UnsafeArchive>(says) { open(bytes, limits).run { entries.filter { !it.directory }.forEach { bytes(it.name) } } }
        assertContains(assertNotNull(refusal.message), says)
    }

    /** Changes the index record of the only entry, [at] bytes into it. */
    private fun indexed(bytes: ByteArray, at: Int, vararg values: Int) = bytes.copyOf().also { copy ->
        val index = (0..copy.size - 4).last { copy[it].toInt() == 0x50 && copy[it + 1].toInt() == 0x4B && copy[it + 2].toInt() == 1 && copy[it + 3].toInt() == 2 }
        values.forEachIndexed { i, value -> copy[index + at + i] = value.toByte() }
    }

    @Test
    fun `reads what other tools write, compressed or not, large index or small`() {
        listOf(ZipEntry.DEFLATED, ZipEntry.STORED).forEach { method ->
            val archive = open(zip("a.csv" to text, "folder/b.bin" to ByteArray(0), method = method))
            assertEquals(listOf("a.csv", "folder/b.bin"), archive.entries.map { it.name })
            assertEquals(text.size.toLong(), archive.entries.first().size)
            // In any order, and more than once.
            assertEquals(0, archive.bytes("folder/b.bin").size)
            repeat(2) { assertContentEquals(text, archive.bytes("a.csv")) }
        }
        val file = Files.createTempDirectory("zip").resolve("long.zip")
        FileSystems.newFileSystem(URI("jar:${file.toUri()}"), mapOf("create" to "true", "forceZIP64End" to "true")).use { Files.write(it.getPath("a.csv"), text) }
        assertContentEquals(text, Archive.open(FileContent(file)).bytes("a.csv"))
    }

    @Test
    fun `refuses names that could be paths elsewhere, and two entries of one name`() {
        listOf("../a", "a/../../b", "/etc/x", "C:/x", "..\\a", "a//b", "a\u0000b").forEach { refused("unsafe name", zip(it to text)) }
        refused("Two entries", zip("a/b" to text, "a\\b" to text))
    }

    @Test
    fun `refuses what a data file has no use for`() {
        val plain = zip("a.csv" to text)
        refused("encrypted", indexed(plain, 8, 1))
        refused("in a way we do not read (9)", indexed(plain, 10, 9, 0))
        // Made on Unix, with the mode of a symbolic link.
        refused("link", indexed(indexed(plain, 5, 3), 38, 0, 0, 0xFF, 0xA1))
        assertContentEquals(text, open(indexed(indexed(plain, 5, 3), 38, 0, 0, 0xA4, 0x81)).bytes("a.csv"))
    }

    @Test
    fun `does not believe the index`() {
        val plain = zip("a.csv" to text)
        refused("not the 7 stated", indexed(plain, 24, 7, 0, 0, 0))
        refused("checksum", indexed(plain, 16, 1, 2, 3, 4))
        refused("not where the index says", indexed(indexed(plain, 42, 1, 0, 0, 0), 20, 1, 0, 0, 0))
        // Two entries that are the same bytes: a bomb without a suspicious ratio.
        val two = zip("a.csv" to text, "b.csv" to text)
        refused("overlaps", indexed(two, 42, 0, 0, 0, 0))
        plain.indices.forEach { size -> assertFailsWith<IOException>("cut at $size") { open(plain.copyOf(size)).bytes("a.csv") } }
        refused("cut short", "<html>not a zip</html>".toByteArray())
    }

    @Test
    fun `stops a bomb while it unpacks`() {
        val bomb = zip("a.csv" to ByteArray(50_000_000))
        refused("over 200 times", bomb)
        refused("more than 2000000 bytes", bomb, ArchiveLimits(entry = 2_000_000, ratio = 2000))
        refused("The archive unpacks to more than 6000 bytes", zip("a" to text, "b" to text), ArchiveLimits(total = 6000))
        refused("More than 1 entries", zip("a" to text, "b" to text), ArchiveLimits(entries = 1))
    }

    @Test
    fun `opens an archive inside an archive only where that is expected, and one level deep`() {
        val twice = zip("in.zip" to zip("a.csv" to text))
        refused("an archive inside an archive", twice)
        assertFailsWith<UnsafeArchive> { open(twice).nested("in.zip", Scratch.MEMORY) { } }
        val one = ArchiveLimits(nested = 1)
        assertContentEquals(text, open(twice, one).nested("in.zip", Scratch.MEMORY) { it.bytes("a.csv") })
        assertFailsWith<UnsafeArchive> { open(zip("out.zip" to twice), one).nested("out.zip", Scratch.MEMORY) { it.nested("in.zip", Scratch.MEMORY) { } } }
        // What is unpacked inside counts too.
        assertFailsWith<UnsafeArchive> { open(twice, one.copy(total = 3000)).nested("in.zip", Scratch.MEMORY) { it.bytes("a.csv") } }
    }
}

class BoundedLinesTest {
    private fun lines(text: ByteArray, limit: Int = 100) = boundedLines(ByteArrayInputStream(text), limit = limit).toList()

    @Test
    fun `gives lines however they end, without the byte order mark`() {
        assertEquals(listOf("mês", "", "b", "c", "d"), lines("\uFEFFmês\r\n\nb\rc\nd".toByteArray()))
        assertEquals(emptyList(), lines(ByteArray(0)))
        val long = (1..5000).map { "$it;é" }
        assertEquals(long, lines(long.joinToString("\r\n", postfix = "\r\n").toByteArray()))
    }

    @Test
    fun `refuses a line that never ends, and bytes that are no text`() {
        assertEquals(listOf("a".repeat(100)), lines("a".repeat(100).toByteArray()))
        assertContains(assertFailsWith<LineTooLong> { lines(("x\n" + "a".repeat(101)).toByteArray()) }.message!!, "Line 2")
        assertFailsWith<CharacterCodingException> { lines("mês".toByteArray(Charsets.ISO_8859_1)) }
    }
}

class AllowanceTest {
    @Test
    fun `no distribution may be allowed more than the ceiling`() {
        Allowance(512L shl 20, 3L shl 30)
        assertFailsWith<IllegalArgumentException> { Allowance((512L shl 20) + 1, 3L shl 30) }
        assertFailsWith<IllegalArgumentException> { SourceRequest("d", URI("https://a.example/"), maxBytes = (512L shl 20) + 1) }
        assertEquals(SourceRequest("d", URI("https://a.example/")).key, SourceRequest("d", URI("https://a.example/"), maxBytes = 5, sha256 = "0".repeat(64)).key)
    }
}
