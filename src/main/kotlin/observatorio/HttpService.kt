package observatorio

import com.fasterxml.jackson.core.JacksonException
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.ObjectMapper
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.file.Path
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.Deflater
import java.util.zip.GZIPOutputStream
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/** Runs one GraphQL operation and gives the spec-shaped response. */
typealias Execute = suspend (query: String, variables: Map<String, Any?>, operationName: String?) -> Map<String, Any?>

data class HttpLimits(
    val maxBodyBytes: Int = 256 * 1024,
    val running: Int = 8,
    val queued: Int = 16,
    /** The sum of the estimated costs running at once: what the answers being built may take of the heap. */
    val runningCost: Long = 2 * QueryLimits.MAX_COST,
    val queueWait: Duration = 5.seconds,
    val execution: Duration = 15.seconds,
    /** Of one answer to an operation, before compression. */
    val maxAnswerBytes: Int = 32 * 1024 * 1024,
    /** Of all answers that are written out and not yet taken by their clients. */
    val maxUnsentBytes: Int = 128 * 1024 * 1024,
)

/**
 * The GraphQL endpoint and the browser client, on the loopback address only.
 *
 * An operation that exceeds [HttpLimits.execution] is answered with `TIMEOUT` and its coroutine is cancelled, so no
 * further resolver starts. Cancelling interrupts no JDBC statement: each runs until it ends, or until the sessions'
 * `statement_timeout` ends it. That bounds one statement, not one store call: a call that runs statement after
 * statement stops between them only where it checks for cancellation, and otherwise runs them all. The operation
 * keeps its slot until its last call has returned, however long that takes.
 */
class HttpService(
    port: Int,
    web: Path,
    private val execute: Execute,
    private val limits: HttpLimits = HttpLimits(),
    log: (String) -> Unit = System.err::println,
) : AutoCloseable {
    private val json = ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
    private val errors = SafeErrors(log)
    private val files = StaticFiles(web)
    private val slots = Semaphore(limits.running, true)
    private val waiting = AtomicInteger()
    /** What is left of [HttpLimits.runningCost], in thousands. */
    private val budget = Semaphore(thousands(limits.runningCost), true)
    /** Room for answers on their way out, in KiB. */
    private val unsent = Semaphore(limits.maxUnsentBytes / 1024)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val threads = Executors.newVirtualThreadPerTaskExecutor()
    private val server: HttpServer

    init {
        // Read once by the JDK's server, when its first instance is created. Times are in seconds.
        for ((name, value) in SERVER_PROPERTIES) if (System.getProperty(name) == null) System.setProperty(name, value)
        server = HttpServer.create(InetSocketAddress(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), port), 0)
        server.executor = threads
        server.createContext("/") { handle(it) }
    }

    val port: Int get() = server.address.port

    fun start() = server.start()

    override fun close() {
        server.stop(1)
        scope.cancel()
        threads.shutdownNow()
    }

    private fun handle(exchange: HttpExchange) {
        try {
            exchange.responseHeaders.apply {
                set("X-Content-Type-Options", "nosniff")
                set("Referrer-Policy", "no-referrer")
                set("Content-Security-Policy", CONTENT_SECURITY_POLICY)
                set("Cache-Control", "no-store")
            }
            val path = exchange.requestURI.path.orEmpty()
            when {
                !isOurHost(exchange.requestHeaders["Host"]) -> exchange.fail(403, "This server answers only to 127.0.0.1, localhost and [::1], on its own port")
                path == "/graphql" -> graphql(exchange)
                path == "/health" -> health(exchange)
                else -> files.serve(exchange)
            }
        } catch (_: IOException) {
            // The client went away.
        } catch (e: Throwable) {
            val error = errors.unexpected(e)
            runCatching { exchange.reply(500, mapOf("errors" to listOf(error))) }
        } finally {
            exchange.close()
        }
    }

    /** A page elsewhere whose name was made to resolve to this machine still sends its own name. */
    private fun isOurHost(hosts: List<String>?): Boolean {
        val host = hosts?.singleOrNull()?.lowercase() ?: return false
        return host in setOf("127.0.0.1:$port", "localhost:$port", "[::1]:$port")
    }

    private fun health(exchange: HttpExchange) {
        if (exchange.requestMethod != "GET" && exchange.requestMethod != "HEAD") {
            exchange.responseHeaders.set("Allow", "GET, HEAD")
            return exchange.fail(405, "Method not allowed")
        }
        exchange.reply(200, mapOf("status" to "ok"))
    }

    private fun graphql(exchange: HttpExchange) {
        if (exchange.requestMethod != "POST") {
            exchange.responseHeaders.set("Allow", "POST")
            return exchange.fail(405, "Send operations with POST")
        }
        val origins = exchange.requestHeaders["Origin"]
        if (origins != null && !(origins.size == 1 && LOOPBACK_ORIGIN.matches(origins.single()))) return exchange.fail(403, "Origin not allowed")
        val type = exchange.requestHeaders.getFirst("Content-Type")?.substringBefore(';')?.trim()
        if (!type.equals("application/json", ignoreCase = true)) return exchange.fail(415, "Content-Type must be application/json")
        val declared = exchange.requestHeaders.getFirst("Content-Length")?.toLongOrNull() ?: 0
        val body = if (declared > limits.maxBodyBytes) null else exchange.requestBody.readNBytes(limits.maxBodyBytes + 1).takeIf { it.size <= limits.maxBodyBytes }
        if (body == null) {
            exchange.responseHeaders.set("Connection", "close")
            return exchange.fail(413, "The request body may have at most ${limits.maxBodyBytes} bytes")
        }

        val request = try {
            json.readValue(body, Any::class.java) as? Map<*, *>
        } catch (_: JacksonException) {
            null
        } ?: return exchange.fail(400, "The body must be a JSON object")
        val query = request["query"] as? String ?: return exchange.fail(400, "'query' must be a string")
        val variables = request["variables"]
        if (variables != null && variables !is Map<*, *>) return exchange.fail(400, "'variables' must be an object or null")
        val operationName = request["operationName"]
        if (operationName != null && operationName !is String) return exchange.fail(400, "'operationName' must be a string or null")

        @Suppress("UNCHECKED_CAST") // Keys of a JSON object are strings.
        val bound = (variables ?: emptyMap<String, Any?>()) as Map<String, Any?>
        val cost = try {
            QueryLimits.check(query, bound, operationName as String?)
        } catch (e: Refusal) {
            return exchange.reply(200, refused(e.message.orEmpty(), e.code, e.classification))
        }

        // An operation dearer than the whole budget runs alone, not never.
        val weight = minOf(thousands(cost), thousands(limits.runningCost))
        if (!admit(weight)) {
            exchange.responseHeaders.set("Retry-After", "2")
            return exchange.fail(503, "Too many operations are running. Try again")
        }
        val running = scope.async { execute(query, bound, operationName as String?) }
        val answer = try {
            answer(running)
        } finally {
            // The slot is free only when the work has really ended, which may be after the answer.
            running.invokeOnCompletion {
                budget.release(weight)
                slots.release()
            }
        }
        // A client that reads slowly holds no slot, so what waits for such clients is bounded by itself.
        val room = answer.size / 1024
        if (!unsent.tryAcquire(room)) {
            exchange.responseHeaders.set("Retry-After", "2")
            return exchange.fail(503, "Too many answers are waiting to be read. Try again")
        }
        try {
            exchange.send(200, JSON, answer)
        } finally {
            unsent.release(room)
        }
    }

    /** The body for what [running] gives, or for why it gave nothing. */
    private fun answer(running: Deferred<Map<String, Any?>>): ByteArray {
        val response = try {
            val done = runBlocking { withTimeoutOrNull(limits.execution) { running.await() } }
            if (done == null) {
                running.cancel()
                refused("The operation took longer than ${limits.execution} and was stopped. Ask for less at once.", "TIMEOUT")
            } else {
                errors.clean(done)
            }
        } catch (e: Throwable) {
            mapOf("data" to null, "errors" to listOf(errors.unexpected(e)))
        }
        return try {
            Bounded(limits.maxAnswerBytes).also { json.writeValue(it, response) }.toByteArray()
        } catch (_: TooLarge) {
            val message = "The answer is larger than ${limits.maxAnswerBytes} bytes. Ask for fewer series, rows or columns."
            json.writeValueAsBytes(refused(message, QueryLimits.TOO_COMPLEX))
        }
    }

    private class TooLarge : IOException()

    /** Keeps at most [limit] bytes, and fails on the first write beyond them. */
    private class Bounded(private val limit: Int) : ByteArrayOutputStream() {
        override fun write(b: Int) {
            if (count >= limit) throw TooLarge()
            super.write(b)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (len > limit - count) throw TooLarge()
            super.write(b, off, len)
        }
    }

    private fun thousands(cost: Long) = maxOf(1, (cost / 1000).toInt())

    /** Takes a slot and [weight] of the budget, waiting a short while for both together, or takes neither. */
    private fun admit(weight: Int): Boolean {
        if (slots.tryAcquire(0, TimeUnit.SECONDS)) {
            if (budget.tryAcquire(weight, 0, TimeUnit.SECONDS)) return true
            slots.release()
        }
        if (waiting.incrementAndGet() > limits.queued) {
            waiting.decrementAndGet()
            return false
        }
        return try {
            val deadline = System.nanoTime() + limits.queueWait.inWholeNanoseconds
            slots.tryAcquire(limits.queueWait.inWholeNanoseconds, TimeUnit.NANOSECONDS) &&
                budget.tryAcquire(weight, deadline - System.nanoTime(), TimeUnit.NANOSECONDS).also { if (!it) slots.release() }
        } finally {
            waiting.decrementAndGet()
        }
    }

    private fun refused(message: String, code: String?, classification: String = ""): Map<String, Any?> {
        val extensions = if (code == null) mapOf("classification" to classification) else mapOf("code" to code)
        return mapOf("data" to null, "errors" to listOf(mapOf("message" to message, "extensions" to extensions)))
    }

    private fun HttpExchange.fail(status: Int, message: String) = reply(status, mapOf("errors" to listOf(mapOf("message" to message))))

    private fun HttpExchange.reply(status: Int, body: Any) = send(status, JSON, json.writeValueAsBytes(body))

    private companion object {
        const val JSON = "application/json; charset=utf-8"
        const val CONTENT_SECURITY_POLICY = "default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; " +
            "img-src 'self' data:; font-src 'self' data:; worker-src 'self' blob:; connect-src 'self'; object-src 'none'; " +
            "base-uri 'self'; form-action 'self'; frame-ancestors 'none'"
        val LOOPBACK_ORIGIN = Regex("""http://(127\.0\.0\.1|localhost|\[::1])(:\d{1,5})?""")

        /** A client gets 10 s to send a request and 60 s to take the answer; idle connections are few and short. */
        val SERVER_PROPERTIES = mapOf(
            "sun.net.httpserver.maxReqTime" to "10",
            "sun.net.httpserver.maxRspTime" to "60",
            "sun.net.httpserver.idleInterval" to "30",
            "sun.net.httpserver.maxReqHeaders" to "64",
            "sun.net.httpserver.maxReqHeaderSize" to "16384",
            "jdk.httpserver.maxConnections" to "128",
            // Without it, small answers wait for the delayed acknowledgement of the previous one.
            "sun.net.httpserver.nodelay" to "true",
        )
    }
}

internal fun HttpExchange.text(status: Int, message: String) = send(status, "text/plain; charset=utf-8", "$message\n".toByteArray())

/** Sends [body] whole, compressed when the client takes gzip and it is worth it. A HEAD request gets the headers only. */
internal fun HttpExchange.send(status: Int, type: String, body: ByteArray) {
    responseHeaders.set("Content-Type", type)
    var bytes = body
    if (body.size > 1024 && COMPRESSIBLE.containsMatchIn(type)) {
        responseHeaders.set("Vary", "Accept-Encoding")
        if (takesGzip(requestHeaders["Accept-Encoding"])) {
            val compressed = ByteArrayOutputStream(body.size / 4)
            object : GZIPOutputStream(compressed) {
                init {
                    def.setLevel(Deflater.BEST_SPEED)
                }
            }.use { it.write(body) }
            bytes = compressed.toByteArray()
            responseHeaders.set("Content-Encoding", "gzip")
        }
    }
    if (requestMethod == "HEAD") {
        responseHeaders.set("Content-Length", bytes.size.toString())
        sendResponseHeaders(status, -1)
    } else {
        sendResponseHeaders(status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
        responseBody.write(bytes)
    }
}

private val COMPRESSIBLE = Regex("^(text/|application/(json|wasm)|image/svg)")

private fun takesGzip(accepted: List<String>?) = accepted.orEmpty().flatMap { it.split(',') }.any { entry ->
    val parts = entry.split(';').map { it.trim().lowercase() }
    parts.first() == "gzip" && parts.drop(1).none { it.startsWith("q=") && it.removePrefix("q=").toDoubleOrNull() == 0.0 }
}

/**
 * [url] with sessions that cannot write and whose statements end after [statementTimeout].
 *
 * The settings go after any `options` the URL already has, so they win. The sessions name themselves
 * `observatorio-serve`, so they can be told apart in `pg_stat_activity`.
 */
fun readOnlyUrl(url: String, statementTimeout: Duration): String {
    val base = url.substringBefore('?')
    val (options, others) = url.substringAfter('?', "").split('&').filter { it.isNotEmpty() }.partition { it.startsWith("options=") }
    val settings = options.map { URLDecoder.decode(it.removePrefix("options="), Charsets.UTF_8) } +
        "-c default_transaction_read_only=on -c statement_timeout=${statementTimeout.inWholeMilliseconds}"
    val encoded = URLEncoder.encode(settings.joinToString(" "), Charsets.UTF_8).replace("+", "%20")
    return "$base?${(others.filterNot { it.startsWith("ApplicationName=") } + "options=$encoded" + "ApplicationName=observatorio-serve").joinToString("&")}"
}
