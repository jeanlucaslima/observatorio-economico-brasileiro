package observatorio

import graphql.language.Document
import graphql.language.Field
import graphql.language.FragmentDefinition
import graphql.language.FragmentSpread
import graphql.language.InlineFragment
import graphql.language.IntValue
import graphql.language.NullValue
import graphql.language.ArrayValue
import graphql.language.OperationDefinition
import graphql.language.SelectionSet
import graphql.language.Value
import graphql.language.VariableReference
import graphql.parser.InvalidSyntaxException
import graphql.parser.Parser
import graphql.parser.ParserEnvironment
import graphql.parser.ParserOptions
import java.math.BigDecimal

/** Why an operation is not run. [code] is null for a plain syntax error. */
class Refusal(message: String, val code: String? = QueryLimits.TOO_COMPLEX, val classification: String = "InvalidSyntax") : Exception(message)

/**
 * Judges an operation by its text and variables, before anything runs. It knows field names, not the schema.
 *
 * Cost of a field = own + multiplier x cost of its selections, summed over the operation.
 * - own is 1, or 20 for a field that reads the database once per parent ([READS]). `observations` adds its
 *   number of rows (`last`, else `limit`, else 1000, at most 10000), and `observationDetails` 5 per row
 *   (`limit`, default 50, at most 200).
 * - multiplier is the number of parents the selections are resolved for: `limit` of a list or page (defaults
 *   in [LISTS], at most 500), the number of `ids`, the rows of `observationDetails`, 5 for revisions and
 *   evidence, and 1 otherwise.
 * - Each column selected under `observations` ([COLUMNS]) costs a tenth of the rows, once per time it is
 *   selected: under another alias or through a fragment it is another copy in the answer.
 * - `series` without a `limit` inside another list counts as 10, about what an indicator holds, not as its
 *   default of 50: searching indicators and reading their series is an ordinary question. The true number
 *   can be five times the estimate, and then [HttpLimits.execution] and [HttpLimits.maxAnswerBytes] stop it.
 * - Under `__schema` and `__type` the multiplier is the rough size of that list in this schema ([INTROSPECTION]).
 *
 * Also limited: nesting, fields and aliases after fragments are expanded, selections as written, and lists of
 * lists in introspection.
 */
object QueryLimits {
    const val TOO_COMPLEX = "QUERY_TOO_COMPLEX"
    const val MAX_COST = 800_000L
    const val MAX_DEPTH = 12
    const val MAX_INTROSPECTION_DEPTH = 20
    const val MAX_FIELDS = 1_000L
    const val MAX_ALIASES = 100L
    const val MAX_WRITTEN_SELECTIONS = 2_000
    const val MAX_TOKENS = 15_000
    private const val MAX_INTROSPECTION_LISTS = 2
    private const val SATURATED = 1_000_000_000_000L

    private val READS = setOf(
        "node", "sources", "datasets", "indicators", "series", "search", "indicatorPage", "dimensions", "dimensionValues",
        "recordingSpan", "observation", "observations", "observationDetails", "latest", "coverage", "findings", "quarantined",
        "exPostRealInterestRate", "institutionPage", "statements", "members",
    )
    private val LISTS = mapOf(
        "series" to 50, "indicators" to 50, "search" to 25, "indicatorPage" to 50, "dimensionValues" to 100,
        "findings" to 50, "quarantined" to 50, "datasets" to 100, "sources" to 20, "dimensions" to 20,
        "revisions" to 5, "candidates" to 5, "evidence" to 5, "methodologies" to 3,
        // A real rate has three inputs, and a total of a segment some sixty.
        "inputs" to 20, "missing" to 5, "notApplicable" to 5, "institutionPage" to 50, "statements" to 50, "members" to 100, "groups" to 2,
    )

    /** Fields whose answer holds the list that their `limit` already counted. */
    private val PAGES = setOf("search", "indicatorPage", "dimensionValues", "institutionPage")
    private val PAGED = setOf("series", "indicators", "values", "institutions")
    private const val NESTED_SERIES = 10L
    private val COLUMNS = setOf(
        "periodStarts", "periodEnds", "startTimes", "values", "kinds", "missingReasons", "stages", "knownFrom", "revisionCounts",
    )
    private val INTROSPECTION = mapOf(
        "types" to 60, "fields" to 15, "args" to 3, "inputFields" to 10, "enumValues" to 10, "interfaces" to 2,
        "possibleTypes" to 10, "directives" to 5,
    )
    private val EXPANDING = setOf("types", "fields", "inputFields", "interfaces", "possibleTypes")

    private val options = ParserOptions.getDefaultOperationParserOptions().transform { it.maxTokens(MAX_TOKENS) }

    /** The cost of [query]. Throws [Refusal] if it may not run. */
    fun check(query: String, variables: Map<String, Any?> = emptyMap(), operationName: String? = null): Long {
        val document = parse(query)
        written(document)
        val fragments = document.getDefinitionsOfType(FragmentDefinition::class.java).associateBy { it.name }
        val operations = document.getDefinitionsOfType(OperationDefinition::class.java)
        var dearest = 0L
        // When the name picks none, the engine may still run one (an empty name counts as none), so all are judged.
        for (operation in operations.filter { it.name == operationName }.ifEmpty { operations }) {
            val defaults = operation.variableDefinitions.associate { it.name.orEmpty() to it.defaultValue }
            val cost = Walk(fragments, variables, defaults).walk(operation.selectionSet, Context())
            limit(cost.depth <= if (cost.introspection) MAX_INTROSPECTION_DEPTH else MAX_DEPTH, "it is nested too deeply")
            limit(cost.dataDepth <= MAX_DEPTH, "it is nested more than $MAX_DEPTH levels")
            limit(cost.lists <= MAX_INTROSPECTION_LISTS, "it nests introspection lists too deeply")
            limit(cost.fields <= MAX_FIELDS, "it selects more than $MAX_FIELDS fields")
            limit(cost.aliases <= MAX_ALIASES, "it has more than $MAX_ALIASES aliases")
            limit(cost.cost <= MAX_COST, "its estimated cost is ${cost.cost}, above $MAX_COST. Ask for fewer series or smaller limits")
            dearest = maxOf(dearest, cost.cost)
        }
        // Fragments nobody spreads are still validated, so their cycles count.
        val walk = Walk(fragments, variables, emptyMap())
        fragments.keys.forEach { walk.fragment(it, Context()) }
        return dearest
    }

    private fun limit(holds: Boolean, otherwise: String) {
        if (!holds) throw Refusal("Query refused: $otherwise.")
    }

    private fun parse(query: String): Document = try {
        Parser().parseDocument(ParserEnvironment.newParserEnvironment().document(query).parserOptions(options).build())
    } catch (e: InvalidSyntaxException) {
        val message = e.message ?: "Invalid syntax"
        // The parser stops by itself on too many tokens or too deep a text.
        throw Refusal(message, if ("parsing has been cancelled" in message) TOO_COMPLEX else null)
    }

    /** Bounds the text itself, which the engine validates before it runs anything. */
    private fun written(document: Document) {
        val open = ArrayDeque<SelectionSet>()
        document.definitions.forEach {
            when (it) {
                is OperationDefinition -> open.add(it.selectionSet)
                is FragmentDefinition -> open.add(it.selectionSet)
            }
        }
        var count = 0
        while (open.isNotEmpty()) {
            for (selection in open.removeLast().selections) {
                limit(++count <= MAX_WRITTEN_SELECTIONS, "it has more than $MAX_WRITTEN_SELECTIONS selections")
                when (selection) {
                    is Field -> selection.selectionSet?.let(open::add)
                    is InlineFragment -> open.add(selection.selectionSet)
                }
            }
        }
    }

    /** What the selections above say about those below: under `__schema`, directly in a page, or once per entry of a list. */
    private data class Context(val introspection: Boolean = false, val page: Boolean = false, val many: Boolean = false)

    private data class Cost(
        val cost: Long = 0,
        val fields: Long = 0,
        val aliases: Long = 0,
        val depth: Int = 0,
        /** Nesting outside `__schema` and `__type`. */
        val dataDepth: Int = 0,
        val lists: Int = 0,
        val introspection: Boolean = false,
        /** Columns selected here, for the `observations` above to charge by its rows. */
        val columns: Long = 0,
    ) {
        operator fun plus(other: Cost) = Cost(
            add(cost, other.cost), add(fields, other.fields), add(aliases, other.aliases), maxOf(depth, other.depth),
            maxOf(dataDepth, other.dataDepth), maxOf(lists, other.lists), introspection || other.introspection,
            add(columns, other.columns),
        )
    }

    private fun add(a: Long, b: Long) = minOf(a + b, SATURATED)
    private fun times(a: Long, b: Long) = if (b != 0L && a > SATURATED / b) SATURATED else minOf(a * b, SATURATED)

    private class Walk(
        private val fragments: Map<String, FragmentDefinition>,
        private val variables: Map<String, Any?>,
        private val defaults: Map<String, Value<*>?>,
    ) {
        /** Each fragment is walked once per context, however often it is spread. */
        private val done = HashMap<Pair<String, Context>, Cost>()
        private val walking = HashSet<String>()

        fun walk(selections: SelectionSet, context: Context): Cost =
            selections.selections.fold(Cost()) { total, selection ->
                total + when (selection) {
                    is Field -> field(selection, context)
                    is InlineFragment -> walk(selection.selectionSet, context)
                    is FragmentSpread -> fragment(selection.name, context)
                    else -> Cost()
                }
            }

        fun fragment(name: String, context: Context): Cost {
            val key = name to context
            done[key]?.let { return it }
            val definition = fragments[name] ?: return Cost() // The engine reports it.
            if (!walking.add(name)) throw Refusal("Query refused: fragment '$name' spreads itself.", code = null, classification = "ValidationError")
            val cost = walk(definition.selectionSet, context)
            walking.remove(name)
            done[key] = cost
            return cost
        }

        private fun field(field: Field, context: Context): Cost {
            val name = field.name
            val inside = context.introspection || name == "__schema" || name == "__type"
            var own = 1L
            var multiplier = 1L
            var rows = 0L
            if (inside) {
                multiplier = INTROSPECTION[name]?.toLong() ?: 1
            } else {
                if (name in READS) own = 20
                val ids = field.arguments.firstOrNull { it.name == "ids" }
                when {
                    name == "observations" -> {
                        rows = (number(field, "last") ?: number(field, "limit") ?: 1_000).coerceIn(1, 10_000)
                        own += rows
                    }
                    name == "observationDetails" -> {
                        multiplier = (number(field, "last") ?: number(field, "limit") ?: 50).coerceIn(1, 200)
                        own += 5 * multiplier
                    }
                    ids != null -> multiplier = count(ids.value)
                    context.page && name in PAGED -> Unit
                    name in LISTS -> {
                        val usual = if (name == "series" && context.many) NESTED_SERIES else LISTS.getValue(name).toLong()
                        multiplier = (number(field, "limit") ?: usual).coerceIn(1, 500)
                    }
                }
            }
            val below = field.selectionSet?.let { walk(it, Context(inside, name in PAGES, context.many || multiplier > 1)) } ?: Cost()
            val copied = if (rows > 0) times(below.columns, rows) / 10 else 0
            return Cost(
                columns = if (rows > 0) 0 else below.columns + if (name in COLUMNS) 1 else 0,
                cost = add(add(own, copied), times(multiplier, below.cost)),
                fields = add(1, below.fields),
                aliases = add(if (field.alias == null) 0 else 1, below.aliases),
                depth = 1 + below.depth,
                dataDepth = if (inside) 0 else 1 + below.dataDepth,
                lists = below.lists + if (inside && name in EXPANDING) 1 else 0,
                introspection = inside || below.introspection,
            )
        }

        /**
         * The argument's value as a number, from the text, the variables or the variable's default. Null if the
         * argument is absent, as it is when a variable is given as null: a default applies only to a variable
         * that is not given at all.
         */
        private fun number(field: Field, argument: String): Long? {
            val value = field.arguments.firstOrNull { it.name == argument }?.value ?: return null
            if (value !is VariableReference) return literal(value)
            if (value.name in variables) return variables[value.name]?.let(::numeric)
            return defaults[value.name]?.let(::literal)
        }

        /**
         * A variable read as the engine reads an `Int`, which takes numbers and strings such as "500" or "5e2".
         * Anything else counts as the largest number there is, so that it is charged at the field's maximum
         * whatever the engine then makes of it.
         */
        private fun numeric(given: Any): Long {
            val number = if (given is Number || given is String) given.toString().toBigDecimalOrNull() else null
            return number?.let(::bounded) ?: SATURATED
        }

        /** Compared before it is converted: a number such as 1e999999999 would take very long to write out. */
        private fun bounded(number: BigDecimal) =
            number.max((-SATURATED).toBigDecimal()).min(SATURATED.toBigDecimal()).toLong()

        /** A literal that is neither a number nor null is charged as the maximum; the engine refuses it anyway. */
        private fun literal(value: Value<*>): Long? = when (value) {
            is IntValue -> bounded(value.value.toBigDecimal())
            is NullValue -> null
            else -> SATURATED
        }

        private fun count(value: Value<*>): Long {
            val size = when (value) {
                is ArrayValue -> value.values.sumOf { if (it is VariableReference) count(it) else 1L }
                // A single ID stands for a list of one; null and an absent variable without a default give none.
                is VariableReference -> if (value.name in variables) {
                    (variables[value.name] as? List<*>)?.size?.toLong() ?: 1
                } else {
                    return defaults[value.name]?.takeUnless { it is VariableReference }?.let(::count) ?: 1
                }
                else -> 1L
            }
            return size.coerceAtLeast(1)
        }
    }
}
