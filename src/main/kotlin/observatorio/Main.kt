package observatorio

import com.fasterxml.jackson.databind.ObjectMapper
import java.net.URI
import java.nio.file.Path
import java.time.Instant
import java.time.LocalDate
import kotlin.system.exitProcess
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.runBlocking
import observatorio.ingestion.AnotherWriter
import observatorio.ingestion.CaptureRequest
import observatorio.ingestion.CaptureResult
import observatorio.ingestion.ExecutionOutcome
import observatorio.memory.InMemoryKnowledgeStore
import observatorio.memory.SampleKnowledge
import observatorio.postgres.PostgresKnowledgeStore

private const val USAGE = """Commands:
  migrate [--runtime-role ROLE]                   create or update the schema, as its owner, and let ROLE use it
  ingest [series...] [--from DATE] [--to DATE]    fetch and publish; everything up to today by default
  capture DISTRIBUTION --actor WHO [--page URL] [--note TEXT] [--origin URL] [--acquired-at INSTANT] [--sha256 HASH] ADDRESS...
                                                  keep files as they are, unread: https downloads, or files in the inbox
  report                                          what the last run did and what is missing
  verify                                          check every stored artifact against its hash
  inspect SHA256                                  what a kept file holds: entries, sheets, headers and row counts; records nothing
  query GRAPHQL                                   ask the graph, on the database
  sample GRAPHQL                                  ask the graph, on the built-in sample
  serve [--port N] [--web DIR]                    GraphQL over HTTP and the browser client, on 127.0.0.1 only,
                                                  read-only; port 8787 and web/dist by default

Settings, from the environment:
  OBSERVATORIO_DATABASE_URL   JDBC URL without a password, which belongs in ~/.pgpass
  OBSERVATORIO_HOME           directory for artifacts and logs; needed by ingest, capture, report, verify and inspect
Exit status: 0 done, 1 failed, 2 wrong usage, 3 partly done, 4 another ingestion is running"""

fun main(args: Array<String>) {
    // Each read holds a connection of its own and runs on Dispatchers.IO, so this bounds the connections of a
    // server. It is read when coroutines are first used, which `run` does.
    if (args.firstOrNull() == "serve") System.setProperty("kotlinx.coroutines.io.parallelism", "16")
    val status = try {
        run(args.toList())
    } catch (e: AnotherWriter) {
        System.err.println(e.message)
        4
    } catch (e: IllegalArgumentException) {
        System.err.println("${e.message}\n\n$USAGE")
        2
    } catch (e: Exception) {
        System.err.println("Failed: $e")
        1
    }
    exitProcess(status)
}

private fun run(args: List<String>): Int = runBlocking {
    val rest = args.drop(1)
    when (val command = args.firstOrNull()) {
        "migrate" -> {
            require(rest.isEmpty() || rest.size == 2 && rest.first() == "--runtime-role") { "migrate takes only --runtime-role ROLE" }
            PostgresKnowledgeStore.migrate(setting("OBSERVATORIO_DATABASE_URL"), runtimeRole = rest.lastOrNull())
            0
        }
        "ingest" -> {
            val options = rest.dropWhile { !it.startsWith("--") }
            require(options.size % 2 == 0) { "Each option needs a value" }
            val dates = options.chunked(2).associate { (name, value) ->
                require(name == "--from" || name == "--to") { "Unknown option '$name'" }
                name to runCatching { LocalDate.parse(value) }.getOrElse { throw IllegalArgumentException("Not a date: '$value'") }
            }
            val run = observatory().ingest(rest.takeWhile { !it.startsWith("--") }.toSet(), dates["--from"], dates["--to"])
            println("${run.outcome} ${run.counts}")
            run.missing.forEach { println("MISSING $it") }
            when (run.outcome) {
                ExecutionOutcome.SUCCEEDED -> 0
                ExecutionOutcome.PARTIAL -> 3
                else -> 1
            }
        }
        "capture" -> {
            val distribution = requireNotNull(rest.firstOrNull()?.takeUnless { it.startsWith("--") }) { "capture needs a distribution" }
            val options = mutableMapOf<String, String>()
            val addresses = mutableListOf<String>()
            val words = ArrayDeque(rest.drop(1))
            while (words.isNotEmpty()) {
                val word = words.removeFirst()
                if (!word.startsWith("--")) {
                    addresses += word
                    continue
                }
                require(word in setOf("--actor", "--page", "--note", "--origin", "--acquired-at", "--sha256")) { "Unknown option '$word'" }
                options[word] = requireNotNull(words.removeFirstOrNull()) { "$word needs a value" }
            }
            require(addresses.isNotEmpty()) { "capture needs at least one address" }
            val actor = requireNotNull(options["--actor"]) { "capture needs --actor: who is acquiring these files" }
            val acquiredAt = options["--acquired-at"]?.let { runCatching { Instant.parse(it) }.getOrElse { _ -> throw IllegalArgumentException("Not an instant: '$it'") } }
            val sha256 = options["--sha256"]?.lowercase()?.also { require(Regex("[0-9a-f]{64}").matches(it) && addresses.size == 1) { "--sha256 is 64 hexadecimal digits, for one address" } }
            val observatory = observatory()
            val requests = addresses.map { address ->
                val local = !address.startsWith("https://")
                require(local || options["--origin"] == null && acquiredAt == null) { "--origin and --acquired-at describe files in the inbox, not downloads" }
                val uri = if (local) observatory.inbox.resolve(address).normalize().toUri() else URI(address)
                CaptureRequest(uri, options["--page"], null, options["--origin"], acquiredAt, options["--note"], sha256)
            }
            val results = observatory.capture(distribution, actor, requests)
            results.forEach {
                when (it) {
                    is CaptureResult.Kept -> println("KEPT ${it.retrieval.contentSha256} ${it.retrieval.byteCount} bytes ${it.retrieval.contentType ?: "type not stated"}${if (it.seenBefore) " (same bytes as before)" else ""} ${it.uri}")
                    is CaptureResult.NotKept -> println("NOT KEPT ${it.uri}: ${it.reason}")
                }
            }
            when (results.count { it is CaptureResult.Kept }) {
                results.size -> 0
                0 -> 1
                else -> 3
            }
        }
        "report" -> println(observatory().report()).let { 0 }
        "verify" -> {
            val (intact, bad) = observatory().verify()
            println("$intact artifacts intact, ${bad.size} lost or damaged $bad")
            if (bad.isEmpty()) 0 else 1
        }
        "inspect" -> {
            require(rest.size == 1 && Regex("[0-9a-f]{64}").matches(rest.single())) { "inspect takes the SHA-256 of one artifact" }
            println(observatory().inspect(rest.single())).let { 0 }
        }
        // The calendars take a while to build, so only if the question needs them.
        "query" -> store().let { ask(KnowledgeRuntime(it, it, it) { series -> SeriesFreshness(it).freshness(series) }, rest) }
        "sample" -> InMemoryKnowledgeStore(SampleKnowledge.data).let { ask(KnowledgeRuntime(it, it, it), rest) }
        "serve" -> serve(rest)
        else -> throw IllegalArgumentException(if (command == null) "No command given" else "Unknown command '$command'")
    }
}

/** Serves until the process is told to stop. */
private fun serve(arguments: List<String>): Int {
    require(arguments.size % 2 == 0) { "Each option needs a value" }
    val options = arguments.chunked(2).associate { (name, value) ->
        require(name == "--port" || name == "--web") { "Unknown option '$name'" }
        name to value
    }
    val port = options["--port"]?.let { requireNotNull(it.toIntOrNull()?.takeIf { n -> n in 0..65535 }) { "Not a port: '$it'" } } ?: 8787
    val web = Path.of(options["--web"] ?: "web/dist")
    val store = PostgresKnowledgeStore.open(readOnlyUrl(setting("OBSERVATORIO_DATABASE_URL"), 10.seconds))
    val runtime = KnowledgeRuntime(store, store, store, SeriesFreshness(store))
    val service = HttpService(port, web, { query, variables, operationName -> runtime.execute(query, variables, operationName) })
    Runtime.getRuntime().addShutdownHook(Thread(service::close))
    service.start()
    println("Listening on http://127.0.0.1:${service.port}, browser client from ${web.toAbsolutePath()}")
    Thread.currentThread().join()
    return 0
}

private suspend fun ask(runtime: KnowledgeRuntime, arguments: List<String>): Int {
    require(arguments.size == 1) { "Give one GraphQL operation" }
    val response = runtime.execute(arguments.single())
    println(ObjectMapper().writerWithDefaultPrettyPrinter().writeValueAsString(response))
    return if (response["errors"] == null) 0 else 1
}

private fun setting(name: String) = requireNotNull(System.getenv(name)?.takeIf { it.isNotBlank() }) { "$name is not set" }

private fun store() = PostgresKnowledgeStore.open(setting("OBSERVATORIO_DATABASE_URL"))

private fun observatory() = Observatory(store(), Path.of(setting("OBSERVATORIO_HOME")))
