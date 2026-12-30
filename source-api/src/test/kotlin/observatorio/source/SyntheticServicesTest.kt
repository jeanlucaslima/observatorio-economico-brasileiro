package observatorio.source

import java.net.URI
import java.time.Instant
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import observatorio.knowledge.EvidenceClaim
import observatorio.knowledge.ValueKind

private fun upstream() = SyntheticUpstream().apply {
    publish("AAA", "2025-01", "1.0", at = "2025-02-07T12:00:00Z")
    publish("AAA", "2025-01", "1.1", at = "2025-03-07T12:00:00Z", stage = "FINAL")
    publish("AAA", "2025-02", null, at = "2025-03-07T12:00:00Z")
    publish("AAA", "2025-03", "3.0", at = "2025-04-07T12:00:00Z")
    publish("BBB", "2025-01", "10", at = "2025-02-07T12:00:00Z")
    publish("BBB", "2025-02", "20", at = "2025-03-07T12:00:00Z")
}

private fun needFrom(distribution: String) = SyncNeed(
    "synthetic", distribution, listOf("syn-aaa", "syn-bbb"), LocalDate.parse("2025-01-01"), LocalDate.parse("2027-06-30"),
    setOf(NeedReason.NEVER_CHECKED),
)

class SyntheticApiServiceTest : SourceServiceContract() {
    override val service = SyntheticApiService()
    override val need = needFrom("synthetic-api")
    override val retrievedAt: Instant = Instant.parse("2025-05-01T12:00:00Z")
    private val upstream = upstream()

    override fun answer(request: SourceRequest) = upstream.answer(request, retrievedAt)

    @Test
    fun `splits long windows and follows pages`() {
        val groups = service.plan(need)
        assertEquals(listOf("2025-01-01", "2027-01-01"), groups.map { it.from.toString() })
        val artifacts = fetch(groups.first())
        assertEquals(3, artifacts.size, "two pages and the index")
        val result = service.interpret(artifacts)
        assertEquals(5, result.candidates.size)
        assertEquals("1.1", result.candidates.first().value!!.toPlainString(), "the API gives only the current version")
        assertEquals(ValueKind.MISSING, result.candidates[1].kind)
        assertEquals(LocalDate.parse("2025-03-07"), result.notices.first().modifiedOn)
        assertEquals(setOf("syn-aaa", "syn-bbb"), result.covers.map { it.seriesId }.toSet())
    }

    @Test
    fun `an unfinished answer claims no coverage, and bad records become findings`() {
        val pages = fetch(service.plan(need).first()).filter { "/values?" in it.retrieval.requestUrl }
        val first = service.interpret(pages.take(1))
        assertEquals(emptyList(), first.covers)
        assertEquals(1, first.problems.size)
        assertEquals(3, first.candidates.size, "what was readable is still reported")

        val damaged = pages.last().text().replace("BBB,2025-02,20", "BBB,2025-02,2O").toByteArray()
        val result = service.interpret(listOf(pages.first(), Artifact(pages.last().retrieval, "k", damaged)))
        assertEquals("line=3", result.problems.single().evidence.single().locator)
        assertEquals(4, result.candidates.size)
    }

    @Test
    fun `the modification index is optional`() {
        val group = service.plan(need).first()
        assertEquals(listOf(true, false), group.requests.map { it.required })
        val result = service.interpret(fetch(group).filter { "/values?" in it.retrieval.requestUrl })
        assertTrue(result.candidates.none { c -> c.evidence.any { it.claim == EvidenceClaim.MODIFICATION_TIMING } })
        assertEquals(2, result.covers.size)
    }
}

class SyntheticFileServiceTest : SourceServiceContract() {
    override val service = SyntheticFileService()
    override val need = needFrom("synthetic-file")
    override val retrievedAt: Instant = Instant.parse("2025-05-01T12:00:00Z")
    private val upstream = upstream()

    override fun answer(request: SourceRequest) = upstream.answer(request, retrievedAt)

    @Test
    fun `separates past editions from the one served now`() {
        val january = service.interpret(fetch(service.plan(need).single())).candidates
            .filter { it.seriesId == "syn-aaa" && it.period.start == LocalDate.parse("2025-01-01") }
        assertEquals(
            listOf("1.0" to EvidenceClaim.PAST_EDITION_VALUE, "1.1" to EvidenceClaim.OBSERVATION_VALUE),
            january.map { it.value!!.toPlainString() to it.evidence.first().claim },
        )
        assertEquals(LocalDate.parse("2025-02-07"), january.first().toRevision().publishedOn)
    }

    @Test
    fun `needs a credential but never contains one`() {
        val request = service.plan(need).single().requests.single()
        assertEquals("synthetic-file", request.credential!!.name)
    }
}

class SourceRequestTest {
    private fun request(uri: String, headers: Map<String, String> = emptyMap()) = SourceRequest("d", URI(uri), headers)

    @Test
    fun `refuses places where secrets tend to end up`() {
        assertFailsWith<IllegalArgumentException> { request("https://user:pass@example.org/") }
        assertFailsWith<IllegalArgumentException> { request("https://example.org/", mapOf("authorization" to "Bearer x")) }
        assertFailsWith<IllegalArgumentException> { request("relative/path") }
    }

    @Test
    fun `the same question has the same key`() {
        assertEquals(request("https://example.org/", mapOf("a" to "1", "b" to "2")).key, request("https://example.org/", mapOf("b" to "2", "a" to "1")).key)
        assertNotEquals(request("https://example.org/").key, request("https://example.org/?x").key)
        assertNotEquals(request("https://example.org/").key, request("https://example.org/").copy(body = "{}").key)
    }
}
