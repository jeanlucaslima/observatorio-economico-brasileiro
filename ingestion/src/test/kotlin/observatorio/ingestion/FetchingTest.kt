package observatorio.ingestion

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.URI
import java.time.Duration
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlinx.coroutines.runBlocking
import observatorio.source.CredentialRef
import observatorio.source.SourceRequest
import observatorio.source.TestClock

class BoundedFetcherTest {
    private val clock = TestClock("2026-12-30T00:00:00Z")
    private val waits = mutableListOf<Duration>()
    private var calls = 0
    private val limits = FetchLimits(pause = Duration.ofSeconds(1))

    private fun fetcher(limits: FetchLimits = this.limits, answer: (Int) -> FetchResult) =
        BoundedFetcher({ answer(++calls) }, limits, clock, sleep = { waits += it; clock.advance(it) })

    private fun request(host: String = "a.example") = SourceRequest("d", URI("https://$host/x"))

    private val ok = FetchResult.Answer(200, ByteArray(0))
    private val down = FetchResult.Failure("down")

    @Test
    fun `retries what may work later, a limited number of times`() = runBlocking {
        assertEquals(ok, fetcher { if (it < 3) down else ok }.fetch(request()))
        assertEquals(3, calls)
        calls = 0
        assertEquals(down, fetcher { down }.fetch(request()))
        assertEquals(3, calls)
        calls = 0
        assertIs<FetchResult.Failure>(fetcher { throw IllegalStateException("bug") }.fetch(request()))
        assertEquals(3, calls)
    }

    @Test
    fun `does not retry what cannot work`() = runBlocking {
        val refused = FetchResult.Failure("no", permanent = true)
        assertEquals(refused, fetcher { refused }.fetch(request()))
        assertEquals(1, calls)
    }

    @Test
    fun `waits as long as the server asks, unless that is too long`() = runBlocking {
        fetcher { if (it == 1) down.copy(retryAfter = Duration.ofSeconds(30)) else ok }.fetch(request())
        assertEquals(listOf(Duration.ofSeconds(30)), waits)
        calls = 0
        val later = down.copy(retryAfter = Duration.ofHours(1))
        assertEquals(later, fetcher { later }.fetch(request()))
        assertEquals(1, calls)
    }

    @Test
    fun `pauses between requests to one host`() = runBlocking {
        val fetcher = fetcher { ok }
        listOf("a.example", "b.example", "a.example").forEach { fetcher.fetch(request(it)) }
        assertEquals(listOf(Duration.ofSeconds(1)), waits)
    }

    @Test
    fun `gives up on a host that keeps failing, but not on others`() = runBlocking<Unit> {
        val fetcher = fetcher(limits.copy(attempts = 1, failuresPerHost = 2)) { down }
        repeat(5) { fetcher.fetch(request()) }
        assertEquals(2, calls)
        fetcher.fetch(request("b.example"))
        assertEquals(3, calls)
    }

    @Test
    fun `stops at the budget of requests and of time`() = runBlocking {
        val few = fetcher(limits.copy(requests = 2)) { ok }
        repeat(4) { few.fetch(request()) }
        assertEquals(2, calls)
        val short = fetcher(limits.copy(runTime = Duration.ofMinutes(1))) { ok }
        clock.advance(Duration.ofMinutes(2))
        assertContains(assertIs<FetchResult.Failure>(short.fetch(request())).message, "time")
    }
}

class HttpFetcherTest {
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply { start() }
    private val fetcher = HttpFetcher(timeout = Duration.ofSeconds(1), maxBytes = 1000)

    @AfterTest
    fun stop() = server.stop(0)

    private fun fetch(answers: Set<Int> = setOf(200), handle: (HttpExchange) -> Unit): FetchResult = runBlocking {
        server.createContext("/", handle)
        fetcher.fetch(SourceRequest("d", URI("http://127.0.0.1:${server.address.port}/"), answers = answers))
    }

    private fun HttpExchange.reply(status: Int, body: String) {
        sendResponseHeaders(status, body.length.toLong())
        responseBody.use { it.write(body.toByteArray()) }
    }

    @Test
    fun `gives status, headers and bytes`() {
        val answer = assertIs<FetchResult.Answer>(fetch { it.responseHeaders.add("ETag", "abc"); it.reply(200, "hello") })
        assertEquals("hello", answer.bytes.decodeToString())
        assertEquals("abc", answer.headers["etag"])
    }

    @Test
    fun `an error status is an answer only if the request says so`() {
        assertEquals(404, assertIs<FetchResult.Answer>(fetch(setOf(200, 404)) { it.reply(404, "nothing") }).status)
    }

    @Test
    fun `tells lasting refusals from passing trouble`() {
        assertEquals(true, assertIs<FetchResult.Failure>(fetch { it.reply(406, "window too long") }).permanent)
    }

    @Test
    fun `passes on when to come back`() {
        val busy = assertIs<FetchResult.Failure>(fetch { it.responseHeaders.add("Retry-After", "120"); it.reply(429, "") })
        assertEquals(false to Duration.ofSeconds(120), busy.permanent to busy.retryAfter)
    }

    @Test
    fun `a connection lost halfway is a failure, not a short answer`() {
        val cut = fetch { it.sendResponseHeaders(200, 500); it.responseBody.write("partial".toByteArray()); it.responseBody.flush(); it.close() }
        assertEquals(false, assertIs<FetchResult.Failure>(cut).permanent)
    }

    @Test
    fun `refuses more than it was told to accept`() {
        val large = assertIs<FetchResult.Failure>(fetch { it.sendResponseHeaders(200, 0); runCatching { repeat(100) { _ -> it.responseBody.write(ByteArray(1000)) } }; it.close() })
        assertContains(large.message, "larger")
    }

    @Test
    fun `gives up on a body that never ends`() {
        val slow = fetch { it.sendResponseHeaders(200, 500); it.responseBody.write(1); it.responseBody.flush(); Thread.sleep(3000); it.close() }
        assertContains(assertIs<FetchResult.Failure>(slow).message, "within")
    }

    @Test
    fun `never sends anything unencrypted, nor a request whose credential it cannot supply`() = runBlocking {
        listOf(
            SourceRequest("d", URI("http://example.org/")),
            SourceRequest("d", URI("https://example.org/"), credential = CredentialRef("x")),
        ).forEach { assertEquals(true, assertIs<FetchResult.Failure>(fetcher.fetch(it)).permanent) }
    }

    @Test
    fun `an unreachable server is passing trouble`() = runBlocking {
        val port = server.address.port.also { server.stop(0) }
        assertEquals(false, assertIs<FetchResult.Failure>(fetcher.fetch(SourceRequest("d", URI("http://127.0.0.1:$port/")))).permanent)
    }
}
