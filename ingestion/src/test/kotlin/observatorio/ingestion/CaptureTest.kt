package observatorio.ingestion

import java.io.IOException
import java.net.URI
import java.nio.file.Files
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.time.Instant
import javax.net.ssl.SSLHandshakeException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import observatorio.knowledge.Dataset
import observatorio.knowledge.Distribution
import observatorio.knowledge.Source
import observatorio.memory.InMemoryKnowledgeStore
import observatorio.source.SourceRequest
import observatorio.source.TestClock

class CaptureTest {
    private val clock = TestClock("2026-12-30T04:00:00Z")
    private val files = Distribution("bulletin-files", "bulletin", "Monthly files")
    private val store = InMemoryKnowledgeStore().also {
        runBlocking { it.register(CatalogEntries(listOf(Source("office", "O", "Office")), listOf(Dataset("bulletin", "B", "Bulletin", "office")), listOf(files))) }
    }
    private val blobs = mutableMapOf<String, ByteArray>()
    private val artifacts = object : ArtifactStore {
        override suspend fun put(bytes: ByteArray) =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }.also { blobs[it] = bytes }

        override suspend fun get(sha256: String) = blobs[sha256]

        override suspend fun adopt(file: java.nio.file.Path, sha256: String) {
            blobs[sha256] = java.nio.file.Files.readAllBytes(file)
        }

        override suspend fun content(sha256: String) = blobs[sha256]?.let { observatorio.source.BytesContent(it) }

        override suspend fun check(sha256: String) = if (sha256 in blobs) ArtifactCondition.INTACT else ArtifactCondition.MISSING
    }
    private val inbox = Files.createTempDirectory("inbox")
    private var served: (SourceRequest) -> FetchResult = { FetchResult.Answer(200, "edition 1".toByteArray(), mapOf("content-type" to "application/x", "last-modified" to "yesterday", "set-cookie" to "secret")) }
    private val capture = Capture(store, artifacts, RoutingFetcher({ served(it) }, FileFetcher(inbox)), clock)

    private fun run(vararg requests: CaptureRequest) = runBlocking { capture.run(files, "agent:test", requests.toList()) }

    @Test
    fun `keeps a download as it was served, with how it was found, and reads nothing`() = runBlocking {
        val url = URI("https://example.org/files/2026-10.xlsx")
        val kept = assertIs<CaptureResult.Kept>(run(CaptureRequest(url, sourcePage = "https://example.org/page", note = "October")).single())
        assertFalse(kept.seenBefore)
        assertContentEquals("edition 1".toByteArray(), artifacts.get(kept.retrieval.contentSha256))
        assertEquals(mapOf("last-modified" to "yesterday"), kept.retrieval.responseHeaders)
        assertEquals(200, kept.retrieval.httpStatus)

        val held = store.acquired("bulletin").single()
        assertEquals(kept.retrieval, held.retrieval)
        assertFalse(held.claimed)
        assertEquals(Acquisition(kept.retrieval.id, "agent:test", clock.instant(), "https://example.org/page", null, "2026-10.xlsx", "October"), held.acquisition)
        assertEquals(emptyList(), store.groups("bulletin"))
        assertEquals(0L, store.head("bulletin"))

        // The same bytes later are another sighting, and a changed file is a new edition.
        clock.advance(java.time.Duration.ofDays(30))
        assertTrue(assertIs<CaptureResult.Kept>(run(CaptureRequest(url)).single()).seenBefore)
        served = { FetchResult.Answer(200, "edition 2".toByteArray()) }
        assertFalse(assertIs<CaptureResult.Kept>(run(CaptureRequest(url)).single()).seenBefore)
        assertEquals(3, store.acquired("bulletin").size)
    }

    @Test
    fun `keeps a file someone downloaded, with where and when they got it`() = runBlocking {
        val file = Files.write(inbox.resolve("report.xlsx"), "by hand".toByteArray())
        val got = Instant.parse("2026-12-30T03:00:00Z")
        val kept = assertIs<CaptureResult.Kept>(
            run(CaptureRequest(file.toUri(), "https://example.org/page", originUrl = "https://example.org/report.xlsx", acquiredAt = got)).single(),
        )
        assertNull(kept.retrieval.httpStatus)
        assertEquals(file.toUri().toString(), kept.retrieval.requestUrl)
        val how = store.acquired("bulletin").single().acquisition
        assertEquals(listOf("https://example.org/report.xlsx", "report.xlsx", got), listOf(how.originUrl, how.fileName, how.acquiredAt))
    }

    @Test
    fun `one failure does not stop the rest, and nothing outside the inbox is read`() = runBlocking {
        val outside = Files.write(Files.createTempFile("outside", ".txt"), "private".toByteArray())
        val link = Files.createSymbolicLink(inbox.resolve("link.txt"), outside)
        served = { if (it.uri.path.endsWith("gone")) FetchResult.Failure("HTTP 404", permanent = true) else FetchResult.Answer(200, ByteArray(1)) }
        val results = run(
            CaptureRequest(URI("https://example.org/gone")), CaptureRequest(outside.toUri()), CaptureRequest(link.toUri()),
            CaptureRequest(inbox.resolve("missing.txt").toUri()), CaptureRequest(URI("https://example.org/there")),
            // A claim to have had the file after we recorded it is refused, not corrected.
            CaptureRequest(Files.write(inbox.resolve("late.txt"), ByteArray(1)).toUri(), acquiredAt = Instant.parse("2027-01-01T00:00:00Z")),
        )
        assertEquals(listOf(false, false, false, false, true, false), results.map { it is CaptureResult.Kept })
        assertEquals(1, store.acquired("bulletin").size)
    }

    @Test
    fun `waits for a running ingestion`() = runBlocking<Unit> {
        store.exclusively { kotlin.test.assertFailsWith<AnotherWriter> { capture.run(files, "agent:test", emptyList()) } }
    }

    @Test
    fun `a certificate that cannot be verified is a lasting failure, a lost connection is not`() {
        assertTrue(isCertificateFailure(SSLHandshakeException("PKIX path building failed").apply { initCause(CertificateException("unable to find valid certification path")) }))
        assertTrue(isCertificateFailure(IOException(SSLHandshakeException("x").apply { initCause(java.security.cert.CertPathValidatorException("expired")) })))
        assertFalse(isCertificateFailure(SSLHandshakeException("Remote host terminated the handshake")))
        assertFalse(isCertificateFailure(IOException("Connection reset")))
    }
}
