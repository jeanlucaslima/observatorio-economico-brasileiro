package observatorio

import com.sun.net.httpserver.HttpServer
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.time.LocalDate
import java.util.concurrent.TimeUnit
import kotlin.io.path.exists
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import observatorio.connectors.Portfolio
import observatorio.ingestion.AnotherWriter
import observatorio.ingestion.FetchLimits
import observatorio.ingestion.IngestionStore
import observatorio.knowledge.ObservationQuery
import observatorio.postgres.PostgresKnowledgeStore
import observatorio.postgres.TestDatabase

private val FROM = LocalDate.parse("2026-11-01")
private val TO = LocalDate.parse("2026-12-29")
private val LIMITS = FetchLimits(pause = Duration.ZERO, backoff = Duration.ofMillis(10))

// This test checks kill/resume mechanics across two sources, not the size of the live catalog. It pins the
// two canonical series so adding more series to the Portfolio cannot change its request and group counts.
private val CANON = setOf("bcb-sgs-11", "ibge-sidra-1737-2265")

/** One ingestion, in a process that stops at a chosen point and waits there to be killed. */
object StoppingIngestion {
    @JvmStatic
    fun main(args: Array<String>) {
        val (url, schema, home, sources, point) = args
        val (method, moment) = point.split(":")
        val real = PostgresKnowledgeStore.open(url, schema)
        fun stop() {
            Files.createFile(Path.of(home, "stopped"))
            Thread.sleep(Long.MAX_VALUE)
        }
        val store = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(IngestionStore::class.java)) { _, called, arguments ->
            if (called.name == method && moment == "before") stop()
            // The store works on other threads, so what is "after" for the caller comes with the next call.
            if (moment == "after" && reached) stop()
            if (called.name == method) reached = true
            try {
                called.invoke(real, *arguments.orEmpty())
            } catch (e: InvocationTargetException) {
                throw e.targetException
            }
        } as IngestionStore
        runBlocking { Observatory(store, Path.of(home), Portfolio(sources, sources), LIMITS).ingest(series = CANON, from = FROM, to = TO) }
    }

    @Volatile
    private var reached = false
}

/** Kills real processes with SIGKILL and checks that the next run ends with the same history as one never interrupted. */
class KilledProcessTest {
    private val database = TestDatabase()
    private val home = Files.createTempDirectory("observatorio-test")
    private var requests = 0
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { exchange ->
            requests++
            val body = if ("sgs" in exchange.requestURI.path) {
                """[{"data":"27/11/2026","valor":"0.050788"},{"data":"30/11/2026","valor":"0.050788"}]"""
            } else {
                """[{"V":"Valor","MN":"Unidade de Medida","D1C":"Brasil (Código)","D2C":"Variável (Código)","D3C":"Mês (Código)"},{"V":"4.82","MN":"%","D1C":"1","D2C":"2265","D3C":"202611"}]"""
            }.toByteArray()
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        start()
    }
    private val sources = "http://127.0.0.1:${server.address.port}"
    private val store = database.open()
    private val observatory = Observatory(store, home, Portfolio(sources, sources), LIMITS)

    @AfterTest
    fun cleanUp() {
        server.stop(0)
        database.close()
        home.toFile().deleteRecursively()
    }

    private fun stoppedAt(point: String): Process {
        val process = ProcessBuilder(
            Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-cp", System.getProperty("java.class.path"),
            "observatorio.StoppingIngestion", database.url, database.schema, home.toString(), sources, point,
        ).redirectErrorStream(true).redirectOutput(home.resolve("output").toFile()).start()
        val limit = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        while (!home.resolve("stopped").exists()) {
            check(process.isAlive && System.nanoTime() < limit) { process.destroyForcibly(); "Never got to $point: ${Files.readString(home.resolve("output"))}" }
            Thread.sleep(20)
        }
        return process
    }

    private fun kill(process: Process) {
        process.destroyForcibly()
        assertTrue(process.waitFor(10, TimeUnit.SECONDS))
        assertEquals(128 + 9, process.exitValue(), "killed, not ended")
        // PostgreSQL notices that the connection is gone a moment later.
        for (i in 1..50) if (runBlocking { runCatching { store.exclusively { } }.isSuccess }) return else Thread.sleep(50)
    }

    private fun killedThenRun(point: String, waiting: Int, published: Int) = runBlocking {
        kill(stoppedAt(point))
        assertEquals(waiting, store.uninterpretedGroups("bcb-sgs").size, "waiting after $point")
        assertEquals(published, store.logs("bcb-sgs-11").size, "published after $point")
        val before = requests
        val run = observatory.ingest(series = CANON, from = FROM, to = TO)
        assertEquals(emptyList(), run.missing)
        assertHistory()
        assertEquals(emptyList(), store.executions().drop(1).mapNotNull { it.finishedAt }, "the killed run shows as interrupted")
        assertEquals(emptyList(), observatory.verify().second)
        run.counts to requests - before
    }

    private suspend fun assertHistory() {
        val selic = store.observations(ObservationQuery("bcb-sgs-11", limit = 10)).observations
        assertEquals(listOf("2026-11-27" to 1, "2026-11-30" to 1), selic.map { it.period.start.toString() to it.revisions.size })
        assertEquals(1, store.observations(ObservationQuery("ibge-sidra-1737-2265", limit = 10)).observations.single().revisions.size)
        assertEquals(0, store.uninterpretedGroups("bcb-sgs").size + store.uninterpretedGroups("ibge-sidra-1737").size)
    }

    @Test
    fun `killed after an artifact was stored, before its group was closed`() {
        val (counts, requested) = killedThenRun("close:before", waiting = 0, published = 0)
        assertEquals(1, counts["artifacts reused"])
        assertEquals(1, requested, "only the other source is asked")
    }

    @Test
    fun `killed after capture, before the commit`() {
        assertEquals(1, killedThenRun("commit:before", waiting = 1, published = 0).first["groups resumed"])
    }

    @Test
    fun `killed after the commit, before anything else was recorded`() {
        val counts = killedThenRun("commit:after", waiting = 0, published = 2).first
        assertEquals(2, counts["unchanged"], "nothing is published twice")
    }

    @Test
    fun `a second process is turned away while one is running`() = runBlocking {
        val process = stoppedAt("commit:before")
        val refusal = runCatching { observatory.ingest(series = CANON, from = FROM, to = TO) }.exceptionOrNull()
        kill(process)
        assertTrue(refusal is AnotherWriter, "got $refusal")
        assertNotEquals(null, observatory.ingest(series = CANON, from = FROM, to = TO).outcome)
        assertHistory()
    }

    @Test
    fun `the graph answers from PostgreSQL, down to the artifact`() = runBlocking {
        observatory.ingest(series = CANON, from = FROM, to = TO)
        val response = KnowledgeRuntime(store, store, store).execute(
            "{ economy { policyRate { effective { observation(periodStart: \"2026-11-30\") { value revision { evidence { claim retrieval { httpStatus retained contentSha256 } } } } } } } }",
        )
        assertEquals(null, response["errors"])
        val table = "{ economy { policyRate { effective { observations%s { recordedBy values } } } } }"
        val now = KnowledgeRuntime(store, store, store).execute(table.format(""))
        val recordedBy = Regex("recordedBy=([^,}]+)").find(now.toString())!!.groupValues[1]
        assertEquals(now, KnowledgeRuntime(store, store, store).execute(table.format("(recordedBy: \"$recordedBy\")")), "an answer can be repeated")
        assertTrue("0.050788" in response.toString() && "httpStatus=200" in response.toString(), response.toString())
    }
}
