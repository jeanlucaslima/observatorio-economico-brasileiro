package observatorio.knowledge

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class TemporalTest {
    private val retrievedAt = Instant.parse("2026-06-10T15:00:00Z")

    private fun revision(
        value: String? = "1.0",
        kind: ValueKind = ValueKind.OBSERVED,
        publishedOn: String? = null,
        modifiedOn: String? = null,
    ) = RecordedRevision(
        seriesId = "s",
        period = ReferencePeriod.month(YearMonth.of(2026, 1)),
        value = value?.let(::BigDecimal),
        kind = kind,
        retrievalId = "r",
        publishedOn = publishedOn?.let(LocalDate::parse),
        sourceModifiedOn = modifiedOn?.let(LocalDate::parse),
    )

    private fun dated(value: String, knownFrom: String, retrieved: Instant = retrievedAt) =
        DatedRevision(revision(value), retrieved, Availability(LocalDate.parse(knownFrom), KnownFromBasis.PUBLISHED))

    @Test
    fun `an unverified modification date does not establish availability`() {
        val availability =
            availabilityOf(revision(modifiedOn = "2026-02-10"), retrievedAt, ModificationDateMeaning.UNVERIFIED)
        assertEquals(Availability(LocalDate.parse("2026-06-10"), KnownFromBasis.RETRIEVED), availability)
    }

    @Test
    fun `a modification date counts when the dataset gives it that meaning`() {
        val availability = availabilityOf(
            revision(modifiedOn = "2026-02-10"),
            retrievedAt,
            ModificationDateMeaning.REVISION_AVAILABILITY,
        )
        assertEquals(Availability(LocalDate.parse("2026-02-10"), KnownFromBasis.SOURCE_MODIFIED), availability)
    }

    @Test
    fun `a publication date wins over every other date`() {
        val availability = availabilityOf(
            revision(publishedOn = "2026-02-09", modifiedOn = "2026-03-01"),
            retrievedAt,
            ModificationDateMeaning.REVISION_AVAILABILITY,
        )
        assertEquals(Availability(LocalDate.parse("2026-02-09"), KnownFromBasis.PUBLISHED), availability)
    }

    @Test
    fun `retrieval dates are Brazilian calendar days`() {
        val lateEvening = Instant.parse("2026-06-11T02:00:00Z")
        assertEquals(
            LocalDate.parse("2026-06-10"),
            availabilityOf(revision(), lateEvening, ModificationDateMeaning.UNVERIFIED).knownFrom,
        )
    }

    @Test
    fun `asOf hides later revisions from both the value and the history`() {
        val history = listOf(dated("2.0", "2026-03-10"), dated("1.0", "2026-02-10"))

        assertNull(observationAsOf(history, LocalDate.parse("2026-02-09")))

        val before = observationAsOf(history, LocalDate.parse("2026-03-09"))!!
        assertEquals(BigDecimal("1.0"), before.current.recorded.value)
        assertEquals(1, before.revisions.size)

        val onTheDay = observationAsOf(history, LocalDate.parse("2026-03-10"))!!
        assertEquals(BigDecimal("2.0"), onTheDay.current.recorded.value)
        assertEquals(before.revisions, onTheDay.revisions.take(1), "earlier history must not change")
        assertEquals(onTheDay, observationAsOf(history, null))
    }

    @Test
    fun `revisions known on the same day are ordered by retrieval`() {
        val history = listOf(
            dated("2.0", "2026-02-10", retrievedAt.plusSeconds(60)),
            dated("1.0", "2026-02-10", retrievedAt),
        )
        assertEquals(BigDecimal("2.0"), observationAsOf(history, null)!!.current.recorded.value)
    }

    @Test
    fun `a value is absent exactly when it is missing`() {
        revision(value = null, kind = ValueKind.MISSING)
        assertFailsWith<IllegalArgumentException> { revision(value = null) }
        assertFailsWith<IllegalArgumentException> { revision(value = "1", kind = ValueKind.MISSING) }
    }

    @Test
    fun `a future period can be scheduled or forecast but not observed`() {
        val earlier = Instant.parse("2026-01-15T12:00:00Z")
        requireConsistent(revision(kind = ValueKind.SCHEDULED), earlier)
        requireConsistent(revision(kind = ValueKind.FORECAST), earlier)
        assertFailsWith<IllegalArgumentException> { requireConsistent(revision(), earlier) }
    }

    @Test
    fun `a revision cannot be published after it was retrieved`() {
        assertFailsWith<IllegalArgumentException> {
            requireConsistent(revision(publishedOn = "2026-06-11"), retrievedAt)
        }
    }

    @Test
    fun `geography requires a known scheme and a matching code`() {
        Dimension.geography(GeographyScheme.COUNTRY, "BR", "Brasil")
        assertFailsWith<IllegalArgumentException> { Dimension.geography(GeographyScheme.COUNTRY, "Brasil", "Brasil") }
        assertFailsWith<IllegalArgumentException> { Dimension("geography", "name", "BR", "Brasil") }
    }

    @Test
    fun `pages reject duplicate and unordered periods`() {
        fun observation(month: Int) = observationAsOf(
            listOf(dated("1", "2026-06-01").let { it.copy(recorded = it.recorded.copy(period = ReferencePeriod.month(YearMonth.of(2026, month)))) }),
            null,
        )!!
        ObservationPage(listOf(observation(1), observation(2)), truncated = false)
        assertFailsWith<IllegalArgumentException> { ObservationPage(listOf(observation(2), observation(1)), false) }
        assertFailsWith<IllegalArgumentException> { ObservationPage(listOf(observation(1), observation(1)), false) }
    }
}
