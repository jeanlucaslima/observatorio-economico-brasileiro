package observatorio.ingestion

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import observatorio.source.BytesContent
import observatorio.source.SourceRequest
import observatorio.source.TestClock
import org.junit.jupiter.api.io.TempDir

class LargeFilesTest {
    @TempDir
    lateinit var root: Path

    private val directory get() = root.resolve("incoming")
    private val body = Random(1).nextBytes(100_000)
    private val hash = sha256(BytesContent(body))
    private var free = 1L shl 40
    private val clock = TestClock("2026-12-31T04:00:00Z")
    private val spool get() = Spool(directory, keepFree = 1_000_000, clock = clock, checkpoint = 10_000) { free }

    private val asked = mutableListOf<Pair<String?, String?>>()
    private var handle: (HttpExchange) -> Unit = { it.serve() }
    private val threads = Executors.newCachedThreadPool()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = threads
        createContext("/") {
            asked += it.requestHeaders.getFirst("Range") to it.requestHeaders.getFirst("If-Range")
            it.use { exchange -> runCatching { handle(exchange) } }
        }
        start()
    }

    @AfterTest
    fun stop() {
        server.stop(0)
        threads.shutdownNow()
    }

    /** As a file server does: the rest, if what the client has the start of is still the same. */
    private fun HttpExchange.serve(content: ByteArray = body, tag: String? = "\"1\"", upTo: Int = content.size) {
        tag?.let { responseHeaders.add("ETag", it) }
        val from = requestHeaders.getFirst("Range")?.takeIf { requestHeaders.getFirst("If-Range") == tag }?.removePrefix("bytes=")?.removeSuffix("-")?.toInt()
        if (from != null) responseHeaders.add("Content-Range", "bytes $from-${content.size - 1}/${content.size}")
        sendResponseHeaders(if (from == null) 200 else 206, (content.size - (from ?: 0)).toLong())
        responseBody.write(content, from ?: 0, upTo - (from ?: 0))
        responseBody.flush()
    }

    private fun request(maxBytes: Long = 200_000, sha256: String? = null, uri: URI = URI("http://127.0.0.1:${server.address.port}/f.zip")) =
        SourceRequest("d", uri, maxBytes = maxBytes, sha256 = sha256)

    private fun fetch(request: SourceRequest = request(), fetcher: Fetcher = HttpFetcher(Duration.ofSeconds(5), spool = spool)) = runBlocking { fetcher.fetch(request) }

    private fun left() = if (Files.exists(directory)) Files.list(directory).use { all -> all.map { it.fileName.toString() }.filter { it != "in-use" }.toList() } else emptyList()

    private fun FetchResult.intact() = assertIs<FetchResult.Spooled>(this, (this as? FetchResult.Failure)?.message).also {
        assertEquals(hash, it.file.sha256)
        assertContentEquals(body, Files.readAllBytes(it.file.path))
    }

    private fun FetchResult.failure(says: String) = assertIs<FetchResult.Failure>(this).also { assertContains(it.message, says) }

    @Test
    fun `a large answer goes to disk whole, and is gone from here once discarded`() {
        val answer = fetch(request(sha256 = hash)).intact()
        assertEquals(200 to "\"1\"", answer.status to answer.headers["etag"])
        assertEquals(100_000L, answer.size)
        answer.file.discard()
        assertEquals(emptyList(), left())
        // An answer that is not the file stays small and in memory.
        handle = { it.sendResponseHeaders(404, 4); it.responseBody.write("none".toByteArray()) }
        fetch().failure("HTTP 404")
        assertEquals(emptyList(), left().filter { it.endsWith(".meta") })
    }

    @Test
    fun `one byte over is refused, whether the length is declared or not`() {
        fetch(request(maxBytes = 100_000)).intact().file.discard()
        fetch(request(maxBytes = 99_999)).failure("larger than 99999").also { assertTrue(it.permanent) }
        handle = { it.sendResponseHeaders(200, 0); it.responseBody.write(body) }
        fetch(request(maxBytes = 100_000)).intact().file.discard()
        fetch(request(maxBytes = 99_999)).failure("larger than 99999")
        assertEquals(emptyList(), left())
    }

    @Test
    fun `a download cut half way goes on from there, and the hash is of the whole file`() {
        handle = { it.serve(upTo = 60_000) }
        assertEquals(false, assertIs<FetchResult.Failure>(fetch()).permanent)
        val waiting = spool.leftovers().single()
        assertEquals(listOf(100_000L, false, request().uri.toString()), listOf(waiting.total, waiting.inUse, waiting.address))
        assertTrue(waiting.bytes in 1..60_000)
        handle = { it.serve() }
        assertEquals(206, fetch().intact().also { it.file.discard() }.status)
        assertEquals("bytes=${waiting.bytes}-" to "\"1\"", asked.last())
        assertEquals(emptyList(), left())
    }

    @Test
    fun `a complete file that was never recorded costs one byte more`() {
        fetch().intact().file.close()
        fetch().intact().file.discard()
        assertEquals("bytes=99999-", asked.last().first)
    }

    @Test
    fun `starts over when the source has another file, and never joins two`() {
        handle = { it.serve(Random(2).nextBytes(100_000), "\"0\"", upTo = 60_000) }
        fetch()
        handle = { it.serve() }
        assertEquals(200, fetch().intact().also { it.file.discard() }.status)
        assertEquals("\"0\"", asked.last().second)

        // A server that sends a part of another file, or another part, is not believed.
        listOf("bytes 7-99999/100000", "bytes 0-9/*", null).forEach { range ->
            handle = { it.serve(upTo = 60_000) }
            fetch()
            handle = {
                range?.let { text -> it.responseHeaders.add("Content-Range", text) }
                it.sendResponseHeaders(206, 10)
                it.responseBody.write(ByteArray(10))
            }
            assertEquals(false, fetch().failure("The source").permanent)
            assertEquals(emptyList(), left())
        }
        handle = { it.serve(upTo = 60_000) }
        fetch()
        handle = { it.sendResponseHeaders(416, -1) }
        fetch().failure("starts over")
        assertEquals(emptyList(), left())
    }

    @Test
    fun `does not go on without a way to tell that the file is the same`() {
        // Too close to the answer's own date: the file may change again within the same second.
        val justNow = DateTimeFormatter.RFC_1123_DATE_TIME.format(Instant.now().atOffset(ZoneOffset.UTC))
        listOf<Map<String, String>>(emptyMap(), mapOf("ETag" to "W/\"1\""), mapOf("Last-Modified" to justNow)).forEach { headers ->
            handle = { headers.forEach { (name, value) -> it.responseHeaders.add(name, value) }; it.serve(tag = null, upTo = 60_000) }
            fetch()
            fetch()
            assertEquals(null to null, asked.last(), "$headers")
        }
        // The test server dates its answers now, and this is long before.
        handle = { it.responseHeaders.add("Last-Modified", "Fri, 25 Dec 2020 02:34:35 GMT"); it.serve(tag = null, upTo = 60_000) }
        fetch()
        fetch()
        assertEquals("Fri, 25 Dec 2020 02:34:35 GMT", asked.last().second)
    }

    @Test
    fun `a file that does not hash as expected is not kept`() {
        fetch(request(sha256 = "0".repeat(64))).failure("hashes to $hash").also { assertTrue(it.permanent) }
        assertEquals(emptyList(), left())
    }

    @Test
    fun `leaves the disk the space it must, counting what is still to come`() {
        free = 1_099_999
        fetch().failure("free").also { assertTrue(it.permanent) }
        free = 1_100_000
        fetch().intact().file.discard()
        // Another program fills the disk meanwhile.
        handle = {
            it.responseHeaders.add("ETag", "\"1\"")
            it.sendResponseHeaders(200, 100_000)
            it.responseBody.write(body, 0, 50_000)
            it.responseBody.flush()
            Thread.sleep(200)
            free = 1_000_001
            it.responseBody.write(body, 50_000, 50_000)
        }
        fetch().failure("free")
        assertTrue(spool.leftovers().single().bytes >= 50_000, "what arrived waits for room")
        assertFailsWith<NoRoom> { spool.hold(ByteArray(20_000).inputStream(), 50_000).also { free = 0 }; spool.hold(ByteArray(20_000).inputStream(), 50_000) }
    }

    @Test
    fun `gives up on a source that stops or crawls, and keeps what came`() {
        handle = { it.responseHeaders.add("ETag", "\"1\""); it.sendResponseHeaders(200, 100_000); it.responseBody.write(body, 0, 50_000); it.responseBody.flush(); Thread.sleep(5000) }
        fetch(fetcher = HttpFetcher(Duration.ofSeconds(5), spool = spool, stall = Duration.ofMillis(500))).failure("Nothing arrived")
        assertTrue(spool.leftovers().single().bytes > 0)
        handle = { it.sendResponseHeaders(200, 100_000); repeat(100) { i -> it.responseBody.write(body, i * 10, 10); it.responseBody.flush(); Thread.sleep(50) } }
        fetch(fetcher = HttpFetcher(Duration.ofMillis(500), spool = spool, slowest = 10_000)).failure("Slower than")
    }

    @Test
    fun `only one process writes a file, and what nobody writes is cleared in time`() {
        val part = spool.begin(request().key, "a", 10)
        assertFailsWith<PartInUse> { spool.begin(request().key, "a", 10) }
        assertTrue(spool.leftovers().single().inUse)
        val file = directory.resolve("${request().key}.part")
        Files.setLastModifiedTime(file, FileTime.from(clock.instant() - Duration.ofDays(8)))
        assertEquals(emptyList(), spool.discardStale(), "not while it is written")
        part.close()
        Files.setLastModifiedTime(file, FileTime.from(clock.instant() - Duration.ofDays(6)))
        val scratch = spool.hold("abc".byteInputStream(), 3)
        Files.write(directory.resolve("left.scratch"), ByteArray(1))
        assertEquals(listOf("left.scratch"), spool.discardStale(), "what a dead process unpacked goes at once")
        assertContentEquals("abc".toByteArray(), scratch.open().use { it.readBytes() })
        scratch.close()
        Files.setLastModifiedTime(file, FileTime.from(clock.instant() - Duration.ofDays(7)))
        assertEquals(listOf(file.fileName.toString()), spool.discardStale())
        assertEquals(emptyList(), left())
        assertFailsWith<TooLarge> { spool.hold("abcd".byteInputStream(), 3) }
        assertEquals(emptyList(), left())
    }

    @Test
    fun `damaged notes only cost a fresh start`() {
        handle = { it.serve(upTo = 60_000) }
        fetch()
        val notes = directory.resolve("${request().key}.meta")
        // As after a power cut: the file is shorter than what was noted.
        Files.newByteChannel(directory.resolve("${request().key}.part"), java.nio.file.StandardOpenOption.WRITE).use { it.truncate(5) }
        handle = { it.serve() }
        fetch().intact().file.discard()
        assertEquals(null, asked.last().first)
        handle = { it.serve(upTo = 60_000) }
        fetch()
        Files.writeString(notes, "safe=\\uZZZZ")
        handle = { it.serve() }
        fetch().intact()
        assertEquals(null, asked.last().first)
    }

    @Test
    fun `a large file from the inbox is copied within the same limits, and stays there`() {
        val inbox = Files.createDirectories(root.resolve("inbox"))
        val there = Files.write(inbox.resolve("f.zip"), body)
        val fetcher = FileFetcher(inbox, 1000, spool)
        val wanted = request(sha256 = hash, uri = there.toUri())
        fetch(wanted, fetcher).intact().file.discard()
        assertTrue(Files.exists(there))
        fetch(wanted.copy(maxBytes = 99_999), fetcher).failure("99999")
        fetch(wanted.copy(sha256 = "0".repeat(64)), fetcher).failure("hashes to")
        fetch(wanted.copy(maxBytes = null, sha256 = null), fetcher).failure("larger than 1000")
        free = 0
        fetch(wanted, fetcher).failure("free")
        assertEquals(emptyList(), left())
    }

    @Test
    fun `a run takes only so many bytes of large files`() = runBlocking {
        val run = BoundedFetcher(HttpFetcher(Duration.ofSeconds(5), spool = spool), FetchLimits(pause = Duration.ZERO, largeBytes = 150_000), clock)
        assertIs<FetchResult.Spooled>(run.fetch(request())).file.discard()
        run.fetch(request()).failure("larger than 50000").let { }
        val small = BoundedFetcher(HttpFetcher(Duration.ofSeconds(5), spool = spool), FetchLimits(pause = Duration.ZERO, largeBytes = 100_000), clock)
        assertIs<FetchResult.Spooled>(small.fetch(request())).file.discard()
        small.fetch(request()).failure("used up").let { }
        assertIs<FetchResult.Answer>(small.fetch(request().copy(maxBytes = null)))
        Unit
    }
}
