package observatorio.memory

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking
import observatorio.knowledge.Dataset
import observatorio.knowledge.Dimension
import observatorio.knowledge.DimensionFilter
import observatorio.knowledge.Distribution
import observatorio.knowledge.Evidence
import observatorio.knowledge.EvidenceClaim
import observatorio.knowledge.Frequency
import observatorio.knowledge.GeographyScheme
import observatorio.knowledge.Indicator
import observatorio.knowledge.MeasurementUnit
import observatorio.knowledge.ObservationQuery
import observatorio.knowledge.RecordedRevision
import observatorio.knowledge.ReferencePeriod
import observatorio.knowledge.Retrieval
import observatorio.knowledge.Series
import observatorio.knowledge.SeriesFilter
import observatorio.knowledge.Source
import observatorio.knowledge.Transformation
import observatorio.knowledge.ValueKind

class InMemoryKnowledgeStoreTest {
    private fun revision(month: Int, value: String, publishedOn: String, retrieval: String = "r1") = RecordedRevision(
        seriesId = "s1",
        period = ReferencePeriod.month(YearMonth.of(2026, month)),
        value = BigDecimal(value),
        kind = ValueKind.OBSERVED,
        evidence = listOf(
            Evidence(retrieval, EvidenceClaim.OBSERVATION_VALUE),
            Evidence(retrieval, EvidenceClaim.VERSION_AVAILABILITY, date = LocalDate.parse(publishedOn)),
        ),
    )

    private val data = KnowledgeData(
        sources = listOf(Source("src", "SRC", "Source")),
        datasets = listOf(Dataset("d1", "D1", "One", "src"), Dataset("d2", "D2", "Two", "src")),
        distributions = listOf(Distribution("a1", "d1", "One API"), Distribution("a2", "d2", "Two API")),
        indicators = listOf(Indicator("i1", "I1", "Consumer prices", "src")),
        series = listOf(
            Series(
                "s1", "1", "Series", "i1", "d1", Frequency.MONTHLY, Transformation.NONE,
                MeasurementUnit("percent", "Percent", "%"),
                listOf(Dimension.geography(GeographyScheme.STATE, "33", "Rio de Janeiro")),
            ),
        ),
        retrievals = listOf(
            Retrieval("r1", "d1", "a1", Instant.parse("2026-06-10T15:00:00Z"), "https://example.org/1", "00"),
            Retrieval("r2", "d2", "a2", Instant.parse("2026-06-10T15:00:00Z"), "https://example.org/2", "00"),
        ),
        // Deliberately out of order.
        revisions = listOf(
            revision(3, "3.0", "2026-04-10"),
            revision(1, "1.1", "2026-03-10"),
            revision(2, "2.0", "2026-03-10"),
            revision(1, "1.0", "2026-02-10"),
        ),
    )
    private val store = InMemoryKnowledgeStore(data)

    private fun values(asOf: String? = null, from: String? = null, to: String? = null, limit: Int = 10) = runBlocking {
        val page = store.observations(
            ObservationQuery("s1", from?.let(LocalDate::parse), to?.let(LocalDate::parse), asOf?.let(LocalDate::parse), limit),
        )
        page.observations.map { it.current!!.recorded.value.toString() } to page.truncated
    }

    @Test
    fun `returns ascending periods with the latest value`() {
        assertEquals(listOf("1.1", "2.0", "3.0") to false, values())
    }

    @Test
    fun `asOf reproduces what was known that day`() {
        assertEquals(emptyList<String>() to false, values(asOf = "2026-02-09"))
        assertEquals(listOf("1.0") to false, values(asOf = "2026-03-09"))
        assertEquals(listOf("1.1", "2.0") to false, values(asOf = "2026-03-10"))
    }

    @Test
    fun `truncation keeps the earliest periods and is exact at the boundary`() {
        assertEquals(listOf("1.1", "2.0") to true, values(limit = 2))
        assertEquals(listOf("1.1", "2.0", "3.0") to false, values(limit = 3))
        assertEquals(listOf("1.0") to false, values(asOf = "2026-03-09", limit = 1), "unknown rows are not truncation")
    }

    @Test
    fun `from and to include their own dates`() {
        assertEquals(listOf("2.0", "3.0") to false, values(from = "2026-02-01", to = "2026-03-01"))
    }

    @Test
    fun `a single observation follows the same asOf rule`() = runBlocking {
        val january = LocalDate.parse("2026-01-01")
        assertNull(store.observation("s1", january, asOf = LocalDate.parse("2026-02-09")))
        val observation = store.observation("s1", january, asOf = LocalDate.parse("2026-03-09"))!!
        assertEquals(listOf(BigDecimal("1.0")), observation.revisions.map { it.recorded.value })
    }

    @Test
    fun `filters series by geographic code`() = runBlocking {
        suspend fun find(code: String) = store.series(SeriesFilter(dimensions = listOf(DimensionFilter("geography", code))), 10)
        assertEquals(listOf("s1"), find("33").map { it.id })
        assertEquals(emptyList(), find("35"))
    }

    @Test
    fun `rejects data that cannot be traced to its own dataset`() {
        assertFailsWith<IllegalArgumentException> {
            InMemoryKnowledgeStore(data.copy(revisions = listOf(revision(1, "1", "2026-02-10", retrieval = "r2"))))
        }
        assertFailsWith<IllegalArgumentException> {
            InMemoryKnowledgeStore(data.copy(revisions = listOf(revision(1, "1", "2026-02-10", retrieval = "nope"))))
        }
    }
}
