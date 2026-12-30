package observatorio

import java.time.Instant
import java.time.InstantSource
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking
import observatorio.knowledge.Freshness
import observatorio.memory.InMemoryKnowledgeStore
import observatorio.memory.SampleKnowledge

class SeriesFreshnessTest {
    private val now = Instant.parse("2026-12-30T12:00:00Z")
    private val freshness = SeriesFreshness(InMemoryKnowledgeStore(SampleKnowledge.data), clock = InstantSource.fixed(now))

    @Test
    fun `follows the calendars of the portfolio, and claims nothing about other series`() = runBlocking {
        val reports = freshness.freshness(setOf("ibge-sidra-1737-63", "nope"))
        val ipca = reports.getValue("ibge-sidra-1737-63")
        assertEquals(now, ipca.assessedAt)
        assertEquals(Freshness.SYNC_REQUIRED, ipca.freshness, "the sample holds one year of a longer series, and no checks")
        assertContains(ipca.reason, "which we have not fetched since")
        assertEquals(Freshness.FRESHNESS_UNKNOWN, reports.getValue("nope").freshness)
        assertContains(reports.getValue("nope").reason, "no calendar is known")
    }
}
