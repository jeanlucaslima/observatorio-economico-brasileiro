package observatorio

import kotlinx.coroutines.runBlocking
import observatorio.memory.InMemoryKnowledgeStore
import observatorio.memory.KnowledgeData

fun runtimeFor(data: KnowledgeData): KnowledgeRuntime = InMemoryKnowledgeStore(data).let { KnowledgeRuntime(it, it, it) }

/** Runs a query that must succeed and returns its data. */
fun KnowledgeRuntime.data(query: String, variables: Map<String, Any?> = emptyMap()): Any? = runBlocking {
    val response = execute(query, variables)
    check(response["errors"] == null) { "Unexpected errors: ${response["errors"]}" }
    response["data"]
}

/** Runs a query that must fail and returns its error messages. */
fun KnowledgeRuntime.errors(query: String): List<String> = runBlocking {
    val errors = checkNotNull(execute(query)["errors"]) { "Expected errors" }
    (errors as List<*>).map { it.at("message") as String }
}

/** Follows map keys and list indexes, for example `at("catalog", "series", 0, "title")`. */
fun Any?.at(vararg path: Any): Any? = path.fold(this) { value, step ->
    when (step) {
        is Int -> (value as List<*>)[step]
        else -> (value as Map<*, *>).also { check(step in it) { "No '$step' in ${it.keys}" } }[step]
    }
}
