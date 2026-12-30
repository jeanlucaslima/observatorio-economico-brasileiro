package observatorio

import graphql.execution.NonNullableValueCoercedAsNullException
import java.util.UUID

/**
 * Rewrites the engine's `errors` so that none shows a class, a stack, SQL or a path of this machine.
 *
 * Messages about the request are kept. Anything else becomes a plain sentence with an id, and [log] gets
 * the id with the original.
 */
class SafeErrors(private val log: (String) -> Unit) {
    fun clean(response: Map<String, Any?>): Map<String, Any?> {
        val errors = response["errors"] as? List<*> ?: return response
        val id = newId()
        val logged = HashSet<String>()
        val cleaned = errors.take(MAX_ERRORS).map { raw ->
            val error = raw as? Map<*, *> ?: emptyMap<String, Any?>()
            val extensions = error["extensions"] as? Map<*, *>
            val message = error["message"]?.toString().orEmpty()
            val verdict = judge(message, extensions)
            if (verdict.unexpected && logged.size < MAX_LOGGED && logged.add(message)) log("error $id at ${error["path"]}: $message")
            buildMap {
                put("message", if (verdict.unexpected) "${verdict.message} (error $id)" else verdict.message)
                error["locations"]?.let { put("locations", it) }
                error["path"]?.let { put("path", it) }
                buildMap {
                    extensions?.get("classification")?.let { put("classification", it.toString()) }
                    verdict.code?.let { put("code", it) }
                    if (verdict.unexpected) put("errorId", id)
                }.takeIf { it.isNotEmpty() }?.let { put("extensions", it) }
            }
        }
        return response + ("errors" to cleaned)
    }

    /** One error for a failure that gave no response at all. */
    fun unexpected(failure: Throwable): Map<String, Any?> {
        // The engine throws this one, instead of answering, for a variable given as null where a value is needed.
        if (failure is NonNullableValueCoercedAsNullException) {
            return mapOf("message" to failure.message, "extensions" to mapOf("classification" to "ValidationError"))
        }

        val id = newId()
        log("error $id: ${failure.stackTraceToString()}")
        return mapOf("message" to "Internal error (error $id)", "extensions" to mapOf("code" to "INTERNAL", "errorId" to id))
    }

    private data class Verdict(val message: String, val code: String? = null, val unexpected: Boolean = false)

    private fun judge(message: String, extensions: Map<*, *>?): Verdict {
        val failure = extensions?.get("fullyQualifiedErrorClass")?.toString()
        val classification = extensions?.get("classification")?.toString()
        val plain = tidy(failure?.let { message.removePrefix("$it: ") } ?: message)
        val expected = if (failure != null) failure in EXPECTED else classification in ABOUT_THE_REQUEST
        return when {
            "canceling statement due to statement timeout" in message -> Verdict("The database took too long to answer", "TIMEOUT")
            "PSQLException" in message || "SQLException" in failure.orEmpty() -> Verdict("The database could not answer", "INTERNAL", unexpected = true)
            expected && !LEAK.containsMatchIn(plain) -> Verdict(plain)
            else -> Verdict("Internal error", "INTERNAL", unexpected = true)
        }
    }

    /** Replaces the names of parser and collection classes that validation messages carry. */
    private fun tidy(message: String) = message
        .replace(AST_VALUE) { "'${it.groupValues[1]}'" }
        .replace(AST_NAME) { "${it.groupValues[1].lowercase()} literal" }
        .replace(COLLECTION) { if (it.groupValues[1].endsWith("Map")) "an object" else "a list" }

    private fun newId() = UUID.randomUUID().toString().take(8)

    private companion object {
        const val MAX_ERRORS = 50
        const val MAX_LOGGED = 5
        val EXPECTED = setOf("java.lang.IllegalArgumentException", "java.util.NoSuchElementException", "viaduct.errors.TenantUsageException")
        val ABOUT_THE_REQUEST = setOf("ValidationError", "InvalidSyntax", "OperationNotSupported", "NullValueInNonNullableField")
        val AST_VALUE = Regex("""\b[A-Za-z]+Value\{(?:value|name)='?(.*?)'?\}""")
        val AST_NAME = Regex("""\b(Int|String|Float|Boolean|Enum|Array|Object|Null)Value\b""")
        val COLLECTION = Regex("""an? '(\w*(?:Map|List))'""")
        val LEAK = Regex(
            """\b(java|javax|jakarta|kotlin|kotlinx|viaduct|graphql|observatorio|org|com|jdk|sun)\.[a-z0-9_]+\.\w|""" +
                """\b(java|kotlin|viaduct|observatorio)\.[A-Za-z]|Exception\b|\.kts?\b|\.java\b|jdbc:|/Users/|/home/|\bSELECT\b|\bFROM\s+\w+\.""",
        )
    }
}
