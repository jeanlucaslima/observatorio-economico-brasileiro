package observatorio.source

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import observatorio.knowledge.knowledgeDate

/** One version of one month's value. A null [value] means the source reports the month without one. */
data class SyntheticRelease(
    val code: String,
    val month: YearMonth,
    val value: BigDecimal?,
    val publishedAt: Instant,
    val stage: String = "",
)

/**
 * An imaginary statistics office, offering the same data in two ways:
 *
 * - an API at `https://synthetic.example/api`, paged, giving only current values and a modification index;
 * - a yearly file at `https://synthetic.example/files`, giving every edition with its publication date.
 */
class SyntheticUpstream(private val pageSize: Int = 3) {
    private val releases = mutableListOf<SyntheticRelease>()

    fun publish(code: String, month: String, value: String?, at: String, stage: String = "") {
        releases += SyntheticRelease(code, YearMonth.parse(month), value?.let(::BigDecimal), Instant.parse(at), stage)
    }

    /** What the office would answer to [request] at [at]. */
    fun answer(request: SourceRequest, at: Instant): ByteArray {
        val query = queryOf(request.uri.toString())
        val visible = releases.filter { it.publishedAt <= at }.sortedBy { it.publishedAt }
        return when {
            request.uri.path == "/files/all.csv" -> file(visible)
            request.uri.path == "/api/index" -> index(visible.inWindow(query))
            else -> page(visible.inWindow(query), query.getValue("page").toInt())
        }.joinToString("\n").toByteArray()
    }

    private fun List<SyntheticRelease>.inWindow(query: Map<String, String>) = filter {
        it.code in query.getValue("codes").split(",") &&
            it.month.atDay(1) >= LocalDate.parse(query["from"]) && it.month.atDay(1) <= LocalDate.parse(query["to"])
    }

    private fun current(visible: List<SyntheticRelease>) =
        visible.associateBy { it.code to it.month }.values.sortedWith(compareBy({ it.code }, { it.month }))

    private fun page(visible: List<SyntheticRelease>, page: Int): List<String> {
        val pages = current(visible).chunked(pageSize)
        val rows = pages.getOrElse(page - 1) { emptyList() }.map { "${it.code},${it.month},${it.value?.toPlainString() ?: "-"},${it.stage}" }
        return listOf("code,month,value,stage") + rows + if (page < pages.size) listOf("next,${page + 1}") else listOf("end")
    }

    private fun index(visible: List<SyntheticRelease>) =
        listOf("code,month,modified") + current(visible).map { "${it.code},${it.month},${it.publishedAt.knowledgeDate()}" } + "end"

    private fun file(visible: List<SyntheticRelease>) = listOf("code,month,value,stage,edition") +
        visible.map { "${it.code},${it.month},${it.value?.toPlainString() ?: "-"},${it.stage},${it.publishedAt.knowledgeDate()}" } + "end"
}

internal fun queryOf(url: String): Map<String, String> =
    url.substringAfter("?", "").split("&").filter { "=" in it }.associate { it.substringBefore("=") to it.substringAfter("=") }
