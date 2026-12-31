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

    private val dataset = Dataset("d", "D", "Dataset", "src")
    private val value = Evidence("value", EvidenceClaim.OBSERVATION_VALUE)

    private fun revision(
        value: String? = "1.0",
        kind: ValueKind = ValueKind.OBSERVED,
        publishedOn: String? = null,
        publicationClaim: EvidenceClaim = EvidenceClaim.VERSION_AVAILABILITY,
        modifiedOn: String? = null,
    ) = RecordedRevision(
        seriesId = "s",
        period = ReferencePeriod.month(YearMonth.of(2026, 1)),
        value = value?.let(::BigDecimal),
        kind = kind,
        evidence = listOfNotNull(
            this.value,
            publishedOn?.let { Evidence("other", publicationClaim, date = LocalDate.parse(it)) },
            modifiedOn?.let { Evidence("other", EvidenceClaim.MODIFICATION_TIMING, date = LocalDate.parse(it)) },
        ),
    )

    private fun RecordedRevision.date(
        valueRetrievedAt: String = "2026-06-10T15:00:00Z",
        otherRetrievedAt: String = "2026-06-10T15:00:00Z",
        valueDataset: String = "d",
    ) = dateRevision(this, dataset) { id ->
        val (at, from) = if (id == "other") otherRetrievedAt to "calendar" else valueRetrievedAt to valueDataset
        Retrieval(id, from, from, Instant.parse(at), "https://example.org", "00")
    }

    private fun dated(value: String, knownFrom: String, retrieved: Instant = retrievedAt) =
        DatedRevision(
            revision(value), retrieved, Availability(LocalDate.parse(knownFrom), KnownFromBasis.PUBLISHED),
            servings = listOf(Serving("d", retrieved)),
        )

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
    fun `a publication date proven for this version wins over every other date`() {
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
        assertEquals(BigDecimal("1.0"), before.current!!.recorded.value)
        assertEquals(1, before.revisions.size)

        val onTheDay = observationAsOf(history, LocalDate.parse("2026-03-10"))!!
        assertEquals(BigDecimal("2.0"), onTheDay.current!!.recorded.value)
        assertEquals(before.revisions, onTheDay.revisions.take(1), "earlier history must not change")
        assertEquals(onTheDay, observationAsOf(history, null))
    }

    @Test
    fun `revisions known on the same day are ordered by retrieval`() {
        val history = listOf(
            dated("2.0", "2026-02-10", retrievedAt.plusSeconds(60)),
            dated("1.0", "2026-02-10", retrievedAt),
        )
        assertEquals(BigDecimal("2.0"), observationAsOf(history, null)!!.current!!.recorded.value)
    }

    @Test
    fun `a value is absent exactly when it is missing`() {
        revision(value = null, kind = ValueKind.MISSING)
        assertFailsWith<IllegalArgumentException> { revision(value = null) }
        assertFailsWith<IllegalArgumentException> { revision(value = "1", kind = ValueKind.MISSING) }
    }

    @Test
    fun `a period's publication date does not show which version was published`() {
        val calendarOnly = revision(publishedOn = "2026-02-09", publicationClaim = EvidenceClaim.PUBLICATION_TIMING)
        assertEquals(Availability(LocalDate.parse("2026-06-10"), KnownFromBasis.RETRIEVED), calendarOnly.date().availability)

        val datedRelease = revision(publishedOn = "2026-02-09")
        assertEquals(Availability(LocalDate.parse("2026-02-09"), KnownFromBasis.PUBLISHED), datedRelease.date().availability)
    }

    @Test
    fun `a policy decision does not establish availability`() {
        val decided = revision().let { it.copy(evidence = it.evidence + Evidence("other", EvidenceClaim.POLICY_DECISION)) }
        assertEquals(KnownFromBasis.RETRIEVED, decided.date().availability.basis)
    }

    @Test
    fun `availability falls back to the value's retrieval, not to other evidence`() {
        val dated = revision(modifiedOn = "2026-02-09")
            .date(valueRetrievedAt = "2026-06-10T15:00:00Z", otherRetrievedAt = "2026-03-01T15:00:00Z")
        assertEquals(LocalDate.parse("2026-06-10"), dated.availability.knownFrom)
    }

    @Test
    fun `a value confirmed twice counts from its first retrieval`() {
        val confirmed = revision().copy(
            evidence = listOf(value.copy(retrievalId = "later"), value.copy(retrievalId = "first")),
        )
        val dated = dateRevision(confirmed, dataset) { id ->
            val at = if (id == "first") "2026-03-01T15:00:00Z" else "2026-06-10T15:00:00Z"
            Retrieval(id, "d", "d", Instant.parse(at), "https://example.org", "00")
        }
        assertEquals(LocalDate.parse("2026-03-01"), dated.availability.knownFrom)
    }

    @Test
    fun `every recorded fact needs its own evidence`() {
        val full = revision(publishedOn = "2026-02-09", modifiedOn = "2026-02-09")
        fun without(claim: EvidenceClaim) = full.copy(evidence = full.evidence.filterNot { it.claim == claim })
        assertFailsWith<IllegalArgumentException> { without(EvidenceClaim.OBSERVATION_VALUE) }
        assertNull(without(EvidenceClaim.VERSION_AVAILABILITY).publishedOn)
        assertNull(without(EvidenceClaim.MODIFICATION_TIMING).sourceModifiedOn)
        assertFailsWith<IllegalArgumentException> { Evidence("other", EvidenceClaim.VERSION_AVAILABILITY) }
        assertFailsWith<IllegalArgumentException> { Evidence("other", EvidenceClaim.METHODOLOGY) }
        assertFailsWith<IllegalArgumentException> { value.copy(date = LocalDate.parse("2026-02-09")) }
        assertFailsWith<IllegalArgumentException> { full.copy(evidence = full.evidence + value) }
        assertFailsWith<IllegalArgumentException> { Evidence("value", EvidenceClaim.OBSERVATION_VALUE, " ") }
    }

    @Test
    fun `a planned release date is not evidence of publication`() {
        val planned = revision(publishedOn = "2026-02-09", publicationClaim = EvidenceClaim.PUBLICATION_TIMING)
        assertFailsWith<IllegalArgumentException> { planned.date(otherRetrievedAt = "2026-01-05T15:00:00Z") }
    }

    @Test
    fun `the value must come from the series' own dataset, other evidence need not`() {
        revision(publishedOn = "2026-02-09").date()
        assertFailsWith<IllegalArgumentException> { revision().date(valueDataset = "elsewhere") }
    }

    @Test
    fun `a future period can be scheduled or forecast but not observed`() {
        val early = "2026-01-15T12:00:00Z"
        revision(kind = ValueKind.SCHEDULED).date(early)
        revision(kind = ValueKind.FORECAST).date(early)
        assertFailsWith<IllegalArgumentException> { revision().date(early) }
        assertFailsWith<IllegalArgumentException>("announced in advance") { revision(publishedOn = "2026-01-15").date() }
    }

    @Test
    fun `a value cannot be retrieved before it was available`() {
        assertFailsWith<IllegalArgumentException> { revision(publishedOn = "2026-06-10").date("2026-06-09T15:00:00Z") }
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

    @Test
    fun `a value may come out before its period ends if what it measures has ended`() {
        val year = ReferencePeriod(LocalDate.parse("2026-01-01"), LocalDate.parse("2026-12-31"))
        val estimate = RecordedRevision("s", year, BigDecimal(213), ValueKind.OBSERVED, listOf(Evidence("r", EvidenceClaim.OBSERVATION_VALUE)))
        fun retrievedAt(day: String): (String) -> Retrieval = { Retrieval(it, "d", "d", Instant.parse("${day}T15:00:00Z"), "https://example.org", "00") }
        val july = MeasuredThrough(day = 1, month = 7)
        assertFailsWith<IllegalArgumentException> { dateRevision(estimate, dataset, retrieval = retrievedAt("2026-08-28")) }
        assertEquals(LocalDate.parse("2026-08-28"), dateRevision(estimate, dataset, measuredThrough = july, retrieval = retrievedAt("2026-08-28")).availability.knownFrom)
        assertFailsWith<IllegalArgumentException>("the population of 1 July cannot be known in June") {
            dateRevision(estimate, dataset, measuredThrough = july, retrieval = retrievedAt("2026-06-30"))
        }
    }

    @Test
    fun `the last day measured is never outside its period`() {
        val february = ReferencePeriod.month(YearMonth.of(2026, 2))
        assertEquals(LocalDate.parse("2026-02-15"), february.measuredEnd(MeasuredThrough(15)))
        assertEquals(LocalDate.parse("2026-02-28"), february.measuredEnd(MeasuredThrough(31)))
        assertEquals(february.end, february.measuredEnd(null))
        listOf(MeasuredThrough(15), MeasuredThrough(1, 7)).forEach { assertEquals(it, MeasuredThrough.parse(it.toString())) }
    }
}
