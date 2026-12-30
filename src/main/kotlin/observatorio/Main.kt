package observatorio

import com.fasterxml.jackson.databind.ObjectMapper
import java.nio.file.Path
import java.time.LocalDate
import kotlin.system.exitProcess
import kotlinx.coroutines.runBlocking
import observatorio.ingestion.AnotherWriter
import observatorio.ingestion.ExecutionOutcome
import observatorio.memory.InMemoryKnowledgeStore
import observatorio.memory.SampleKnowledge
import observatorio.postgres.PostgresKnowledgeStore

private const val USAGE = """Commands:
  migrate [--runtime-role ROLE]                   create or update the schema, as its owner, and let ROLE use it
  ingest [series...] [--from DATE] [--to DATE]    fetch and publish; everything up to today by default
  report                                          what the last run did and what is missing
  verify                                          check every stored artifact against its hash
  query GRAPHQL                                   ask the graph, on the database
  sample GRAPHQL                                  ask the graph, on the built-in sample

Settings, from the environment:
  OBSERVATORIO_DATABASE_URL   JDBC URL without a password, which belongs in ~/.pgpass
  OBSERVATORIO_HOME           directory for artifacts and logs; needed by ingest, report and verify
Exit status: 0 done, 1 failed, 2 wrong usage, 3 partly done, 4 another ingestion is running"""

fun main(args: Array<String>) {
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
        "report" -> println(observatory().report()).let { 0 }
        "verify" -> {
            val (intact, bad) = observatory().verify()
            println("$intact artifacts intact, ${bad.size} lost or damaged $bad")
            if (bad.isEmpty()) 0 else 1
        }
        "query" -> store().let { ask(KnowledgeRuntime(it, it), rest) }
        "sample" -> InMemoryKnowledgeStore(SampleKnowledge.data).let { ask(KnowledgeRuntime(it, it), rest) }
        else -> throw IllegalArgumentException(if (command == null) "No command given" else "Unknown command '$command'")
    }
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
