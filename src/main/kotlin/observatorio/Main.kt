package observatorio

import com.fasterxml.jackson.databind.ObjectMapper
import kotlinx.coroutines.runBlocking
import observatorio.memory.InMemoryKnowledgeStore
import observatorio.memory.SampleKnowledge

/** Executes one GraphQL operation against the sample data and prints the response as JSON. */
fun main(args: Array<String>) {
    val store = InMemoryKnowledgeStore(SampleKnowledge.data)
    val query = args.firstOrNull() ?: "{ catalog { series { externalCode title } } }"
    val response = runBlocking { KnowledgeRuntime(store, store).execute(query) }
    println(ObjectMapper().writerWithDefaultPrettyPrinter().writeValueAsString(response))
}
