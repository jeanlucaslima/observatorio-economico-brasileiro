package observatorio

import com.fasterxml.jackson.databind.ObjectMapper
import graphql.introspection.IntrospectionQuery
import java.io.ByteArrayInputStream
import java.net.Socket
import java.nio.file.Files
import java.nio.file.Path
import java.sql.SQLException
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.GZIPInputStream
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import observatorio.knowledge.ObservationPage
import observatorio.knowledge.ObservationQuery
import observatorio.knowledge.ObservationReader
import observatorio.memory.InMemoryKnowledgeStore
import observatorio.memory.SampleKnowledge

/** The transport over real sockets, on the built-in sample. */
class HttpServiceTest {
    private val directory = Files.createTempDirectory(Files.createDirectories(Path.of("build/tmp")), "http-test")
    private val web = Files.createDirectories(directory.resolve("web"))
    private val store = InMemoryKnowledgeStore(SampleKnowledge.data)
    private val log = CopyOnWriteArrayList<String>()
    private val services = mutableListOf<HttpService>()

    @AfterTest
    fun close() {
        services.forEach(HttpService::close)
        directory.toFile().deleteRecursively()
    }

    private fun serve(observations: ObservationReader = store, limits: HttpLimits = HttpLimits()): HttpService {
        val runtime = KnowledgeRuntime(store, observations, store)
        return serving({ query, variables, name -> runtime.execute(query, variables, name) }, limits)
    }

    private fun serving(execute: Execute, limits: HttpLimits = HttpLimits()) =
        HttpService(0, web, execute, limits, log::add).also { services += it; it.start() }

    private class Response(val status: Int, val headers: Map<String, String>, val bytes: ByteArray) {
        val text get() = String(if (headers["content-encoding"] == "gzip") GZIPInputStream(ByteArrayInputStream(bytes)).readBytes() else bytes)
        val json get() = ObjectMapper().readValue(text, Any::class.java)
        val errors get() = (json.at("errors") as List<*>)
        val message get() = errors.first().at("message") as String
    }

    /** Sends exactly these bytes' worth of request, so that `Host` and lengths are the test's to choose. */
    private fun HttpService.send(
        method: String,
        path: String,
        body: String? = null,
        headers: Map<String, String> = emptyMap(),
        chunked: Boolean = false,
    ): Response {
        val all = LinkedHashMap<String, String>()
        all["Host"] = "127.0.0.1:$port"
        all["Connection"] = "close"
        if (method == "POST") all["Content-Type"] = "application/json"
        all.putAll(headers)
        val bytes = body?.toByteArray()
        if (chunked) all["Transfer-Encoding"] = "chunked" else if (bytes != null) all["Content-Length"] = bytes.size.toString()
        Socket("127.0.0.1", port).use { socket ->
            socket.soTimeout = 30_000
            val out = socket.getOutputStream()
            out.write(("$method $path HTTP/1.1\r\n" + all.entries.joinToString("") { "${it.key}: ${it.value}\r\n" } + "\r\n").toByteArray())
            // The server may answer and close before it has read everything.
            runCatching {
                if (chunked) {
                    out.write("${bytes!!.size.toString(16)}\r\n".toByteArray())
                    out.write(bytes)
                    out.write("\r\n0\r\n\r\n".toByteArray())
                } else if (bytes != null) {
                    out.write(bytes)
                }
                out.flush()
            }
            val input = socket.getInputStream()
            fun line() = StringBuilder().apply {
                while (true) {
                    val c = input.read()
                    if (c < 0 || c == '\n'.code) break
                    if (c != '\r'.code) append(c.toChar())
                }
            }.toString()
            val status = line().split(' ')[1].toInt()
            val received = generateSequence { line().takeIf { it.isNotEmpty() } }
                .associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
            val length = if (method == "HEAD") 0 else received["content-length"]?.toInt() ?: 0
            return Response(status, received, input.readNBytes(length))
        }
    }

    private fun HttpService.ask(query: String, variables: Map<String, Any?>? = null) =
        send("POST", "/graphql", ObjectMapper().writeValueAsString(mapOf("query" to query, "variables" to variables)))

    private fun id(value: String) = Base64.getEncoder().encodeToString(value.toByteArray())

    @Test
    fun `answers operations`() {
        val service = serve()
        val response = service.ask("query(\$n: Int!) { catalog { series(limit: \$n) { title } } }", mapOf("n" to 2))
        assertEquals(200, response.status)
        assertEquals("application/json; charset=utf-8", response.headers["content-type"])
        assertEquals("no-store", response.headers["cache-control"])
        assertNull(response.headers["access-control-allow-origin"])
        assertEquals(2, (response.json.at("data", "catalog", "series") as List<*>).size)

        val named = service.send("POST", "/graphql", """{"query":"query A{__typename} query B{catalog{__typename}}","operationName":"B"}""")
        assertEquals("Catalog", named.json.at("data", "catalog", "__typename"))

        val compressed = service.send("POST", "/graphql", ObjectMapper().writeValueAsString(mapOf("query" to IntrospectionQuery.INTROSPECTION_QUERY)), mapOf("Accept-Encoding" to "br, gzip"))
        assertEquals("gzip", compressed.headers["content-encoding"])
        assertNotNull(compressed.json.at("data"))

        assertEquals("""{"status":"ok"}""", service.send("GET", "/health").text)
    }

    @Test
    fun `refuses malformed requests`() {
        val service = serve()
        listOf("", "[]", "{", """{"query":1}""", """{"query":"{__typename}","variables":[]}""", """{"query":"{__typename}","operationName":1}""", """{"query":"{__typename}"} x""")
            .forEach { assertEquals(400, service.send("POST", "/graphql", it).status, it) }
        assertEquals(415, service.send("POST", "/graphql", "{}", mapOf("Content-Type" to "text/plain")).status)
        val get = service.send("GET", "/graphql")
        assertEquals(405 to "POST", get.status to get.headers["allow"])
        assertEquals(405, service.send("OPTIONS", "/graphql").status)
        val large = " ".repeat(256 * 1024 + 1)
        assertEquals(413, service.send("POST", "/graphql", large).status)
        assertEquals(413, service.send("POST", "/graphql", large, chunked = true).status)
    }

    @Test
    fun `answers only to loopback names and origins`() {
        val service = serve()
        val port = service.port
        listOf("127.0.0.1:$port", "localhost:$port", "[::1]:$port").forEach {
            assertEquals(200, service.send("GET", "/health", headers = mapOf("Host" to it)).status, it)
        }
        listOf("evil.example:$port", "127.0.0.1:${port + 1}", "localhost", "127.0.0.1.evil.example:$port").forEach {
            assertEquals(403, service.send("GET", "/health", headers = mapOf("Host" to it)).status, it)
            assertEquals(403, service.send("POST", "/graphql", """{"query":"{__typename}"}""", mapOf("Host" to it)).status, it)
        }
        val query = """{"query":"{__typename}"}"""
        assertEquals(200, service.send("POST", "/graphql", query, mapOf("Origin" to "http://localhost:5173")).status)
        listOf("http://evil.example", "http://localhost.evil.example", "https://localhost", "null").forEach {
            assertEquals(403, service.send("POST", "/graphql", query, mapOf("Origin" to it)).status, it)
        }
    }

    @Test
    fun `serves the built client and nothing else`() {
        val service = serve()
        assertEquals(503, service.send("GET", "/").status)
        assertContains(service.send("GET", "/").text, "not built")

        Files.writeString(web.resolve("index.html"), "<!doctype html>app")
        Files.writeString(Files.createDirectories(web.resolve("assets")).resolve("app-1a2b.js"), "js")
        Files.writeString(web.resolve(".env"), "hidden")
        val secret = Files.writeString(directory.resolve("secret.txt"), "secret")
        Files.createSymbolicLink(web.resolve("link.txt"), secret.toAbsolutePath())
        Files.createSymbolicLink(web.resolve("out"), directory.toAbsolutePath())

        val index = service.send("GET", "/")
        assertEquals("<!doctype html>app", index.text)
        assertEquals("no-cache", index.headers["cache-control"])
        assertEquals("text/html; charset=utf-8", index.headers["content-type"])
        assertEquals("nosniff", index.headers["x-content-type-options"])
        assertEquals("no-referrer", index.headers["referrer-policy"])
        assertContains(index.headers.getValue("content-security-policy"), "frame-ancestors 'none'")
        assertEquals(index.text, service.send("GET", "/series/some-page?x=1").text)

        val asset = service.send("GET", "/assets/app-1a2b.js")
        assertContains(asset.headers.getValue("cache-control"), "immutable")
        assertEquals("text/javascript; charset=utf-8", asset.headers["content-type"])
        val head = service.send("HEAD", "/assets/app-1a2b.js")
        assertEquals(Triple(200, "2", 0), Triple(head.status, head.headers["content-length"], head.bytes.size))

        listOf(
            "/../secret.txt", "/%2e%2e/secret.txt", "/..%2fsecret.txt", "/assets/..%2f..%2fsecret.txt", "/%5c..%5csecret.txt",
            "/link.txt", "/out/secret.txt", "/.env", "/missing.js", "/%00.js",
        ).forEach {
            val response = service.send("GET", it)
            assertFalse("secret" in response.text || "hidden" in response.text, it)
            assertEquals(404, response.status, it)
        }
        assertEquals(405, service.send("POST", "/index.html", "x").status)
    }

    @Test
    fun `lets research queries through and stops expensive ones`() {
        fun refused(query: String, variables: Map<String, Any?> = emptyMap()) = runCatching { QueryLimits.check(query, variables) }.exceptionOrNull() as Refusal?
        fun passes(query: String, variables: Map<String, Any?> = emptyMap()) = assertNull(refused(query, variables)?.message, query.take(80))
        fun stops(query: String, variables: Map<String, Any?> = emptyMap()) = assertEquals(QueryLimits.TOO_COMPLEX, refused(query, variables)?.code, query.take(80))

        val columns = "count truncated asOf recordedBy periodStarts periodEnds startTimes values kinds stages knownFrom missingReasons revisionCounts"
        passes((1..12).joinToString("", "{", "}") { "s$it: node(id: \"x\") { ... on Series { title observations(limit: 10000) { $columns } } }" })
        passes(
            """{ catalog { search(text: "a", limit: 100) { total series { id externalCode title frequency transformation unit { code name symbol }
            dimensions { dimension scheme code label } indicator { code name } dataset { code title publisher { code name } }
            latest { value period { start end } revision { knownFrom } }
            coverage { firstPeriodStart lastPeriodStart periodCount missingCount lastRecordedAt lastCheckedAt freshness { status reason } } } } } }""",
        )
        passes("""{ catalog { indicators(search: "PIB") { series { title observations { values } } } } }""")
        passes(IntrospectionQuery.INTROSPECTION_QUERY)

        stops("{ catalog { series(limit: 500) { observations(limit: 10000) { values } } } }")
        val variable = "query(\$n: Int!, \$m: Int = 10000) { catalog { series(limit: \$n) { observations(limit: \$m) { values } } } }"
        stops(variable, mapOf("n" to 500))
        passes(variable, mapOf("n" to 5))
        stops("query(\$n: Int = 500) { catalog { series(limit: \$n) { observations(last: 10000) { values } } } }")
        stops("query(\$ids: [ID!]!) { nodes(ids: \$ids) { ... on Series { observations(limit: 10000) { values } } } }", mapOf("ids" to List(100) { "x" }))
        stops("{ catalog { series(limit: 500) { observationDetails(limit: 200) { revisions { evidence { claim } } } } } }")
        stops("{ catalog { series(limit: 1) { " + "dataset { series(limit: 1) { ".repeat(6) + "title" + " } }".repeat(6) + " } } }")
        stops((1..300).joinToString(" ", "{", "}") { "a$it: __typename" })
        stops("{" + " __typename".repeat(1_500) + "}")
        stops("{" + " a".repeat(20_000) + "}")
        stops("{ __schema { types { fields { type { fields { type { fields { name } } } } } } } }")

        // Each fragment spreads the next twice: 2^40 fields if it were expanded.
        val doubling = (0 until 40).joinToString(" ") { "fragment F$it on Query { ...F${it + 1} ...F${it + 1} }" }
        stops("{ ...F0 } $doubling fragment F40 on Query { __typename }")
        assertContains(refused("{ ...A } fragment A on Query { ...B } fragment B on Query { ...A }")!!.message!!, "spreads itself")
        assertContains(refused("{ __typename } fragment A on Query { ...A }")!!.message!!, "spreads itself")

        val named = "query A { catalog { series(limit: 500) { observations(limit: 10000) { values } } } }"
        listOf(null, "A", "", "B").forEach { name ->
            assertEquals(QueryLimits.TOO_COMPLEX, (runCatching { QueryLimits.check(named, operationName = name) }.exceptionOrNull() as Refusal?)?.code, "$name")
        }

        val service = serve()
        val response = service.ask("{ catalog { series(limit: 500) { observations(limit: 10000) { values } } } }")
        assertEquals(200, response.status)
        assertEquals("QUERY_TOO_COMPLEX", response.errors.single().at("extensions", "code"))
    }

    private fun costly(query: String, variables: Map<String, Any?>) =
        assertEquals(QueryLimits.TOO_COMPLEX, (runCatching { QueryLimits.check(query, variables) }.exceptionOrNull() as Refusal?)?.code, "$variables $query")

    @Test
    fun `costs a number given as a string, which the engine accepts for Int`() {
        val both = "query(\$a: Int!, \$b: Int!) { catalog { series(limit: \$a) { observations(limit: \$b) { count } } } }"
        costly(both, mapOf("a" to "500", "b" to "10000"))
        costly(both, mapOf("a" to "5e2", "b" to "1e4"))
        costly(both, mapOf("a" to "500.0", "b" to 10000.0))
        // What cannot be read as a number is charged as the most that could be asked.
        listOf(true, listOf(1), mapOf("a" to 1), "many", "1e999999999").forEach { costly(both, mapOf("a" to 500, "b" to it)) }
        QueryLimits.check(both, mapOf("a" to "5", "b" to "10"))

        assertEquals(1, (serve().ask("query(\$n: Int!) { catalog { series(limit: \$n) { title } } }", mapOf("n" to "1")).json.at("data", "catalog", "series") as List<*>).size)
    }

    @Test
    fun `does not use a variable's default when the variable is given as null`() {
        // The null applies, so `last` is absent and `limit` rules.
        val query = "query(\$n: Int = 1) { catalog { series(limit: 100) { observations(last: \$n, limit: 10000) { count } } } }"
        costly(query, mapOf("n" to null))
        QueryLimits.check(query)
        QueryLimits.check(query, mapOf("n" to 1))
        // The same for a list of IDs: absent takes the default, null does not.
        val ids = "query(\$i: [ID!] = [\"a\"]) { nodes(ids: \$i) { ... on Series { observations(limit: 10000) { count } } } }"
        QueryLimits.check(ids, mapOf("i" to null))
        costly(ids, mapOf("i" to List(100) { "a" }))
    }

    @Test
    fun `says so when null is given where the engine needs a value`() {
        val response = serve().ask("query(\$n: Int) { catalog { series(limit: \$n) { title } } }", mapOf("n" to null))
        assertEquals(200, response.status)
        assertContains(response.message, "coerced Null value")
        assertEquals("ValidationError", response.errors.single().at("extensions", "classification"))
    }

    @Test
    fun `charges every column of every row, however it is named or spread`() {
        val aliases = (1..99).joinToString(" ") { "a$it: periodStarts" }
        val twelve = "query(\$i: [ID!]!) { nodes(ids: \$i) { ... on Series { observations(limit: 10000) { "
        val ids = mapOf("i" to List(12) { "x" })
        costly("$twelve $aliases } } } }", ids)
        costly("$twelve ...C } } } } fragment C on ObservationTable { $aliases }", ids)
        costly("$twelve ... on ObservationTable { $aliases } } } } }", ids)
        // Every column there is, for twelve long series, is an ordinary request.
        QueryLimits.check(
            "$twelve count truncated asOf recordedBy periodStarts periodEnds startTimes values kinds missingReasons stages knownFrom revisionCounts } } } }",
            ids,
        )
    }

    @Test
    fun `gives no answer above the size limit`() {
        val query = ObjectMapper().writeValueAsString(mapOf("query" to IntrospectionQuery.INTROSPECTION_QUERY))
        val small = serve(limits = HttpLimits(maxAnswerBytes = 10_000))
        val response = small.send("POST", "/graphql", query, mapOf("Accept-Encoding" to "gzip"))
        assertEquals(200, response.status)
        assertEquals("QUERY_TOO_COMPLEX", response.errors.single().at("extensions", "code"))
        assertContains(response.message, "larger than")
        assertTrue(response.bytes.size < 1_000)
        // The slot and the room for unsent answers are given back.
        val one = serve(limits = HttpLimits(running = 1, queued = 0, maxAnswerBytes = 200_000, maxUnsentBytes = 200_000))
        repeat(4) { assertNotNull(one.send("POST", "/graphql", query).json.at("data")) }
    }

    @Test
    fun `lets fewer expensive operations run at once than cheap ones`() {
        val entered = CountDownLatch(1)
        val release = CompletableDeferred<Unit>()
        val service = serving(
            { query, _, _ ->
                if ("observations" in query) {
                    entered.countDown()
                    release.await()
                }
                mapOf("data" to null)
            },
            HttpLimits(runningCost = 15_000, queueWait = 100.milliseconds),
        )
        val dear = "{ catalog { series(limit: 1) { observations(limit: 10000) { values } } } }"
        val first = thread { service.ask(dear) }
        assertTrue(entered.await(10, TimeUnit.SECONDS))
        assertEquals(503, service.ask(dear).status)
        assertEquals(200, service.ask("{ __typename }").status)
        release.complete(Unit)
        first.join()
        assertEquals(200, service.ask(dear).status)
    }

    @Test
    fun `keeps helpful messages and hides what is inside`() {
        val service = serve()
        mapOf(
            "{ node(id: \"${id("Series:does-not-exist")}\") { id ... on Series { title } } }" to "Nothing found with ID 'does-not-exist'",
            "{ node(id: \"bcb-sgs-1\") { id } }" to "Failed to deserialize GlobalID",
            "{ catalog { series(filter: { indicatorId: \"abc\" }) { title } } }" to "Invalid GlobalID",
            "{ catalog { series { observations(from: \"2026-13-01\") { count } } } }" to "not a valid 'Date'",
            "query Q(\$id: ID!) { node(id: \$id) { id } }" to "Variable 'id'",
            "{ catalog { series(limit: 501) { title } } }" to "limit must be between 1 and 500",
            "{ catalog { nope } }" to "Field 'nope' in type 'Catalog' is undefined",
            "{ catalog {" to "Invalid syntax",
        ).forEach { (query, expected) ->
            val response = service.ask(query)
            assertEquals(200, response.status, query)
            assertContains(response.message, expected)
            listOf("java.", "viaduct", "Exception:", "StringValue", "fullyQualified").forEach { assertFalse(it in response.text, "$query: ${response.text}") }
        }
        val failed = service.ask("{ catalog { series(limit: 501) { title } } }").errors.single()
        assertEquals(listOf("catalog", "series"), failed.at("path"))
        assertNotNull(failed.at("locations"))
    }

    @Test
    fun `gives an id for an unexpected failure and logs it`() {
        listOf(
            SQLException("Connection to localhost:5432 refused at /Users/someone SELECT 1") to "The database could not answer",
            IllegalStateException("broken at observatorio.postgres.Secret") to "Internal error",
            IllegalArgumentException("No enum constant observatorio.knowledge.Frequency.X") to "Internal error",
            SQLException("ERROR: canceling statement due to statement timeout") to "The database took too long",
        ).forEach { (failure, expected) ->
            val service = serve(object : ObservationReader by store {
                override suspend fun observations(query: ObservationQuery): ObservationPage = throw failure
            })
            val response = service.ask("{ catalog { series(limit: 1) { observations { count } } } }")
            assertContains(response.message, expected)
            listOf("localhost", "/Users", "SELECT", "observatorio.", "Exception:", "SQLException").forEach { assertFalse(it in response.text, response.text) }
            val errorId = response.errors.single().at("extensions") as Map<*, *>
            if (errorId["code"] == "TIMEOUT") return@forEach
            assertTrue(log.any { errorId["errorId"] as String in it && failure.message!! in it }, log.toString())
        }

        val response = serving({ _, _, _ -> error("secret detail") }).ask("{ __typename }")
        assertContains(response.message, "Internal error")
        assertFalse("secret" in response.text)
        assertTrue(log.any { "secret detail" in it })
    }

    @Test
    fun `stops an operation that takes too long, and starts nothing more`() {
        val started = AtomicInteger()
        val cancelled = AtomicInteger()
        val slow = object : ObservationReader by store {
            override suspend fun observations(query: ObservationQuery): ObservationPage {
                started.incrementAndGet()
                try {
                    delay(10.seconds)
                } finally {
                    cancelled.incrementAndGet()
                }
                return store.observations(query)
            }
        }
        val service = serve(slow, HttpLimits(execution = 500.milliseconds))
        val response = service.ask("{ catalog { series(limit: 2) { observations { count } } } }")
        assertEquals("TIMEOUT", response.errors.single().at("extensions", "code"))
        Thread.sleep(300)
        assertEquals(2 to 2, started.get() to cancelled.get())
    }

    @Test
    fun `keeps the slot of a stopped operation until its blocking work has returned`() {
        val release = CountDownLatch(1)
        val blocking = object : ObservationReader by store {
            override suspend fun observations(query: ObservationQuery): ObservationPage {
                // As a JDBC call is: cancelling does not reach it.
                withContext(Dispatchers.IO) { release.await(10, TimeUnit.SECONDS) }
                return store.observations(query)
            }
        }
        val service = serve(blocking, HttpLimits(running = 1, queued = 0, execution = 300.milliseconds))
        val query = "{ catalog { series(limit: 1) { observations { count } } } }"
        assertEquals("TIMEOUT", service.ask(query).errors.single().at("extensions", "code"))
        assertEquals(503, service.ask("{ __typename }").status)
        release.countDown()
        Thread.sleep(500)
        assertEquals(200, service.ask("{ __typename }").status)
    }

    @Test
    fun `runs a bounded number at once`() {
        val entered = CountDownLatch(1)
        val release = CompletableDeferred<Unit>()
        val service = serving(
            { _, _, _ ->
                entered.countDown()
                release.await()
                mapOf("data" to null)
            },
            HttpLimits(running = 1, queued = 0),
        )
        val first = thread { service.ask("{ __typename }") }
        assertTrue(entered.await(10, TimeUnit.SECONDS))
        val second = service.ask("{ __typename }")
        assertEquals(503, second.status)
        assertContains(second.message, "Too many")
        release.complete(Unit)
        first.join()
        assertEquals(200, service.ask("{ __typename }").status)
    }

    @Test
    fun `makes database sessions read only, keeping the URL's other settings`() {
        val ours = "-c%20default_transaction_read_only%3Don%20-c%20statement_timeout%3D10000"
        assertEquals(
            "jdbc:postgresql://h/db?options=$ours&ApplicationName=observatorio-serve",
            readOnlyUrl("jdbc:postgresql://h/db", 10.seconds),
        )
        assertEquals(
            "jdbc:postgresql://h/db?user=u&options=-c%20work_mem%3D7MB%20$ours&ApplicationName=observatorio-serve",
            readOnlyUrl("jdbc:postgresql://h/db?options=-c%20work_mem%3D7MB&user=u", 10.seconds),
        )
    }
}
