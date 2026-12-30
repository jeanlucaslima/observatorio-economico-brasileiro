package observatorio.knowledge

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/** One period of one series, for December 2025. Retrievals are named `<distribution>@<day>`. */
class ObservationLogTest {
    private var sequence = 0L

    private fun commit(day: String) = Commit("c${++sequence}", sequence, noon(day), Interpreter("svc", "1"))

    /** A version served by [api] on [day], and recorded that day unless [recorded] says otherwise. */
    private fun served(id: String, value: String, day: String, api: String = "api", recorded: String = day, modified: String? = null) =
        RevisionEntry(
            id,
            revision(
                value,
                listOfNotNull(
                    Evidence("$api@$day", EvidenceClaim.OBSERVATION_VALUE),
                    modified?.let { Evidence("$api@$day", EvidenceClaim.MODIFICATION_TIMING, date = LocalDate.parse(it)) },
                ),
            ),
            commit(recorded),
        )

    private fun proof(id: String, publicOn: String, found: String) =
        EvidenceEntry(id, Evidence("press@$found", EvidenceClaim.VERSION_AVAILABILITY, date = LocalDate.parse(publicOn)), commit(found))

    private fun check(day: String, api: String = "api", except: Set<LocalDate> = emptySet()) =
        CheckEntry(Check("s", api, period.start, period.start, noon(day), listOf("$api@$day"), except), commit(day))

    private fun ObservationLog.at(asOf: String? = null, recordedBy: String? = null) =
        observation(asOf?.let(LocalDate::parse), recordedBy?.let(::noon), ::retrieval)

    private fun ObservationLog.value(asOf: String? = null, recordedBy: String? = null) =
        at(asOf, recordedBy)?.current?.recorded?.value?.toString()

    private fun Observation?.candidateIds() = this!!.candidates.map { it.id }.toSet()

    @Test
    fun `late proof changes the retrospective answer but not what we knew then`() {
        val log = ObservationLog(listOf(served("a", "1.0", "2026-01-20")), listOf(proof("a", "2026-01-10", "2026-02-15")))

        assertEquals("1.0", log.value(asOf = "2026-01-12"), "it was public, and we can now show it")
        assertNull(log.value(asOf = "2026-01-12", recordedBy = "2026-02-14"), "the old analysis is reproducible")
        assertNull(log.value(recordedBy = "2026-01-12"), "we did not have it that day")
        assertEquals("1.0", log.value(recordedBy = "2026-01-20"))
        assertEquals(listOf("a"), log.at()!!.revisions.map { it.id }, "the revision keeps its identity")
        assertEquals("press@2026-02-15", log.at()!!.current!!.evidence.last().evidence.retrievalId)
    }

    @Test
    fun `an artifact interpreted late was public early but unknown to us`() {
        val log = ObservationLog(listOf(served("a", "1.0", "2026-01-20", recorded = "2026-02-15")))
        assertEquals("1.0", log.value(asOf = "2026-01-20"))
        assertNull(log.value(recordedBy = "2026-02-01"))
    }

    @Test
    fun `proof that contradicts the inferred order is kept and reported as ambiguity`() {
        val log = ObservationLog(
            listOf(served("a", "1.0", "2026-01-20"), served("b", "1.1", "2026-02-20")),
            listOf(proof("b", "2026-01-15", "2026-03-01")),
        )
        assertEquals("1.1", log.value(asOf = "2026-01-16"), "only b is known to have been public")

        val contested = log.at(asOf = "2026-01-25")!!
        assertEquals(CurrentBasis.AMBIGUOUS, contested.currentBasis)
        assertNull(contested.current, "a late API and a reverted release look the same")
        assertEquals(setOf("a", "b"), contested.candidateIds())

        assertEquals("1.1", log.value(), "the same API later moved from a to b")
        assertEquals(CurrentBasis.INFERRED_ORDER, log.at()!!.currentBasis)
        assertEquals("1.0", log.value(asOf = "2026-01-25", recordedBy = "2026-02-28"), "before we had the proof")
    }

    @Test
    fun `the source's own ordering settles what inference cannot`() {
        val revisions = listOf(served("a", "1.0", "2026-01-20"), served("b", "1.1", "2026-02-20"))
        val replaced = EvidenceEntry("b", Evidence("press@2026-03-01", EvidenceClaim.SUPERSEDES, refersTo = "a"), commit("2026-03-01"))
        val log = ObservationLog(revisions, listOf(proof("b", "2026-01-15", "2026-03-01"), replaced))
        val contested = log.at(asOf = "2026-01-25")!!
        assertEquals("b", contested.current!!.id)
        assertEquals(CurrentBasis.AUTHORITATIVE_ORDER, contested.currentBasis)
        assertEquals(listOf("a", "b"), contested.revisions.map { it.id }, "the current revision comes last")
    }

    @Test
    fun `distributions that disagree are ambiguous`() {
        val log = ObservationLog(
            listOf(served("a", "1.0", "2026-01-20", "x"), served("b", "1.1", "2026-01-25", "y")),
            checks = listOf(check("2026-01-30", "x")),
        )
        assertEquals("1.1", log.value(asOf = "2026-01-26"))
        assertEquals(setOf("a", "b"), log.at(asOf = "2026-01-30").candidateIds(), "x still served a after y served b")
    }

    @Test
    fun `a check confirms nothing for a period it excludes`() {
        val log = ObservationLog(
            listOf(served("a", "1.0", "2026-01-20", "x"), served("b", "1.1", "2026-01-25", "y")),
            checks = listOf(check("2026-01-30", "x", except = setOf(period.start))),
        )
        assertEquals("1.1", log.value())
    }

    @Test
    fun `versions that differ only in form are not ambiguous`() {
        val log = ObservationLog(
            listOf(served("a", "1.0", "2026-01-20", "x"), served("b", "1.00", "2026-01-25", "y")),
            checks = listOf(check("2026-01-30", "x")),
        )
        assertEquals(0, BigDecimal("1").compareTo(log.at()!!.current!!.recorded.value))
    }

    @Test
    fun `an old edition does not displace the current value`() {
        val old = listOf(
            Evidence("api@2026-03-01", EvidenceClaim.PAST_EDITION_VALUE),
            Evidence("api@2026-03-01", EvidenceClaim.VERSION_AVAILABILITY, date = LocalDate.parse("2026-01-10")),
        )
        val log = ObservationLog(
            listOf(served("b", "1.1", "2026-02-20"), RevisionEntry("a", revision("1.0", old), commit("2026-03-01"))),
        )
        assertEquals("1.1", log.value())
        assertEquals("1.0", log.value(asOf = "2026-01-12"))
        assertFailsWith<IllegalArgumentException>("undated") { revision("1.0", old.take(1)) }
    }

    @Test
    fun `learning what a modification date means is itself dated knowledge`() {
        val learned = DatasetInterpretationEntry("d", ModificationDateMeaning.REVISION_AVAILABILITY, commit("2026-03-01"))
        val log = ObservationLog(listOf(served("a", "1.0", "2026-01-20", modified = "2026-01-10")), interpretations = listOf(learned))
        assertEquals("1.0", log.value(asOf = "2026-01-12"))
        assertNull(log.value(asOf = "2026-01-12", recordedBy = "2026-02-01"))
    }

    @Test
    fun `more evidence never makes a version known later`() {
        val learned = DatasetInterpretationEntry("d", ModificationDateMeaning.REVISION_AVAILABILITY, commit("2026-01-01"))
        val log = ObservationLog(
            listOf(served("a", "1.0", "2026-01-20", modified = "2026-01-10")),
            listOf(proof("a", "2026-01-15", "2026-03-01"), proof("a", "2026-02-15", "2026-03-01")),
            interpretations = listOf(learned),
        )
        assertEquals("1.0", log.value(asOf = "2026-01-12"))
    }

    @Test
    fun `a correction replaces our mistake without inventing a revision`() {
        val log = ObservationLog(
            listOf(served("wrong", "10", "2026-01-20"), served("right", "1.0", "2026-01-20", recorded = "2026-02-15")),
            retractions = listOf(RetractionEntry("wrong", "decimal separator misread", commit("2026-02-15"))),
        )
        assertEquals("1.0", log.value(asOf = "2026-01-20"), "the source said 1.0 all along")
        assertEquals(1, log.at()!!.revisions.size)
        assertEquals("10", log.value(recordedBy = "2026-02-01"), "but we were serving 10")
    }

    private companion object {
        val period = ReferencePeriod.month(YearMonth.of(2025, 12))

        fun revision(value: String, evidence: List<Evidence>) =
            RecordedRevision("s", period, BigDecimal(value), ValueKind.OBSERVED, evidence)

        fun noon(day: String): Instant = Instant.parse("${day}T15:00:00Z")

        fun retrieval(id: String) =
            Retrieval(id, "d", id.substringBefore("@"), noon(id.substringAfter("@")), "https://example.org", "00")
    }
}
