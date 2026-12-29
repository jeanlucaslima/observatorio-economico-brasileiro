package observatorio

import com.fasterxml.jackson.databind.ObjectMapper
import kotlinx.coroutines.runBlocking
import viaduct.service.BasicViaductFactory
import viaduct.service.api.ExecutionInput

/** Executes one GraphQL operation in-process and prints the response as JSON. */
fun main(args: Array<String>) {
    val viaduct = BasicViaductFactory.create()
    val input = ExecutionInput.create(
        operationText = args.firstOrNull() ?: "{ ping }",
        variables = emptyMap(),
    )
    val result = runBlocking { viaduct.execute(input) }
    println(ObjectMapper().writerWithDefaultPrettyPrinter().writeValueAsString(result.toSpecification()))
}
