package observatorio.artifacts

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import observatorio.ingestion.ArtifactCondition
import observatorio.ingestion.Capture
import observatorio.ingestion.CaptureRequest
import observatorio.ingestion.CaptureResult
import observatorio.ingestion.CatalogEntries
import observatorio.ingestion.HttpFetcher
import observatorio.ingestion.Spool
import observatorio.knowledge.Dataset
import observatorio.knowledge.Distribution
import observatorio.knowledge.Source
import observatorio.memory.InMemoryKnowledgeStore
import observatorio.source.Allowance
import org.junit.jupiter.api.io.TempDir

private const val MIB = 1 shl 20
private const val SIZE = 200L * MIB
private val FILES = Distribution("files", "d", "Files")

private class Machine(home: Path) {
    val store = InMemoryKnowledgeStore().also {
        runBlocking { it.register(CatalogEntries(listOf(Source("s", "S", "S")), listOf(Dataset("d", "D", "D", "s")), listOf(FILES))) }
    }
    val spool = Spool(home.resolve("incoming"), keepFree = 0)
    val artifacts = FileArtifactStore(home.resolve("artifacts"))
    private val capture = Capture(store, artifacts, HttpFetcher(Duration.ofSeconds(20), spool = spool))

    fun capture(address: String, allowance: Allowance = Allowance(SIZE, SIZE)) = runBlocking { capture.run(FILES, "test", listOf(CaptureRequest(URI(address))), allowance).single() }
}

/** One capture and the check of what it kept, in a process with little memory. */
object SmallProcess {
    @JvmStatic
    fun main(args: Array<String>) {
        val machine = Machine(Path.of(args[0]))
        val kept = machine.capture(args[1])
        check(kept is CaptureResult.Kept) { kept }
        check(runBlocking { machine.artifacts.check(kept.retrieval.contentSha256) } == ArtifactCondition.INTACT)
        println("kept ${kept.retrieval.contentSha256} ${kept.retrieval.byteCount}")
    }
}

class LargeCaptureTest {
    @TempDir
    lateinit var home: Path

    /** Bytes that differ from place to place, so a piece put in the wrong place shows. */
    private fun piece(index: Int) = ByteArray(MIB) { (it * 31 + index * 7 + (it shr 12)).toByte() }

    @Volatile
    private var stopAfter = Int.MAX_VALUE

    @Volatile
    private var lastRange: String? = null
    private val threads = java.util.concurrent.Executors.newCachedThreadPool()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = threads
        createContext("/") { exchange ->
            runCatching {
                exchange.use {
                    lastRange = it.requestHeaders.getFirst("Range")
                    val from = lastRange?.removePrefix("bytes=")?.removeSuffix("-")?.toLong() ?: 0
                    it.responseHeaders.add("ETag", "\"large\"")
                    if (from > 0) it.responseHeaders.add("Content-Range", "bytes $from-${SIZE - 1}/$SIZE")
                    it.sendResponseHeaders(if (from > 0) 206 else 200, SIZE - from)
                    for (index in (from / MIB).toInt() until (SIZE / MIB).toInt()) {
                        if (index >= stopAfter) Thread.sleep(60_000)
                        val skip = if (index.toLong() == from / MIB) (from % MIB).toInt() else 0
                        it.responseBody.write(piece(index), skip, MIB - skip)
                    }
                }
            }
        }
        start()
    }
    private val address = "http://127.0.0.1:${server.address.port}/large.zip"
    private val expected = java.security.MessageDigest.getInstance("SHA-256").let { digest ->
        repeat((SIZE / MIB).toInt()) { digest.update(piece(it)) }
        digest.digest().joinToString("") { "%02x".format(it) }
    }

    @AfterTest
    fun stop() {
        server.stop(0)
        threads.shutdownNow()
    }

    private fun process() = ProcessBuilder(
        Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-Xmx48m", "-cp", System.getProperty("java.class.path"), "observatorio.artifacts.SmallProcess", home.toString(), address,
    ).redirectErrorStream(true).redirectOutput(home.resolve("output").toFile()).start()

    @Test
    fun `keeps a file of 200 MiB with a heap of 48`() {
        val process = process()
        assertTrue(process.waitFor(60, TimeUnit.SECONDS))
        assertContains(Files.readString(home.resolve("output")), "kept $expected $SIZE")
        assertEquals(emptyList(), Machine(home).spool.leftovers())
    }

    @Test
    fun `killed while it downloads, and the next run asks only for the rest`() {
        stopAfter = 100
        val process = process()
        val limit = System.nanoTime() + TimeUnit.SECONDS.toNanos(60)
        val machine = Machine(home)
        while ((machine.spool.leftovers().singleOrNull()?.bytes ?: 0) < 90L * MIB) {
            check(process.isAlive && System.nanoTime() < limit) { Files.readString(home.resolve("output")) }
            Thread.sleep(20)
        }
        assertTrue(machine.spool.leftovers().single().inUse, "its lock shows in another process")
        assertContains(assertIs<CaptureResult.NotKept>(machine.capture(address)).reason, "already downloading")
        process.destroyForcibly()
        assertTrue(process.waitFor(10, TimeUnit.SECONDS))
        assertFalse(machine.spool.leftovers().single().inUse, "the lock ended with the process")
        assertFalse(Files.exists(home.resolve("artifacts")), "nothing half done is an artifact")

        stopAfter = Int.MAX_VALUE
        val kept = assertIs<CaptureResult.Kept>(machine.capture(address))
        assertEquals(expected to SIZE, kept.retrieval.contentSha256 to kept.retrieval.byteCount)
        assertTrue(lastRange!!.removePrefix("bytes=").removeSuffix("-").toLong() >= 80L * MIB, "$lastRange")
        assertEquals(emptyList(), machine.spool.leftovers())
        assertEquals(1, runBlocking { machine.store.acquired("d") }.size)
    }

    @Test
    fun `another writer does not wait for the download, nor lose it`() = runBlocking<Unit> {
        val machine = Machine(home)
        val refused = machine.store.exclusively { assertIs<CaptureResult.NotKept>(machine.capture(address)) }
        assertContains(refused.reason, "Downloaded, but not recorded")
        assertEquals(emptyList(), machine.store.acquired("d"))
        val kept = assertIs<CaptureResult.Kept>(machine.capture(address))
        assertEquals("bytes=${SIZE - 1}-", lastRange)
        assertEquals(expected, kept.retrieval.contentSha256)
        // All the files of a distribution together have a limit as well.
        assertContains(assertIs<CaptureResult.NotKept>(machine.capture(address)).reason, "already take")
    }
}
