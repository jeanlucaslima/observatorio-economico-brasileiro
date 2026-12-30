package observatorio.knowledge

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals

class OriginTest {
    private val retrievals = listOf("a1" to "A", "a2" to "A", "b1" to "B", "other" to "C").associate { (id, hash) ->
        id to Retrieval(id, "d", if (id == "other") "site" else "api", Instant.parse("2026-02-01T12:00:00Z"), "https://example.org", hash)
    }

    private fun commit(sequence: Long, parser: String) =
        Commit("c$sequence", sequence, Instant.parse("2026-03-01T00:00:00Z").plusSeconds(sequence), Interpreter("svc", parser))

    private fun revision(commit: Commit?, vararg read: String, later: EvidenceEntry? = null): Revision {
        val evidence = read.map { Evidence(it, EvidenceClaim.OBSERVATION_VALUE) }
        val recorded = RecordedRevision("s", ReferencePeriod.day(LocalDate.parse("2026-01-01")), BigDecimal.ONE, ValueKind.OBSERVED, evidence)
        val entries = commit?.let { evidence.map { EvidenceEntry("r", it, commit) } }.orEmpty()
        return Revision(1, recorded, Availability(LocalDate.parse("2026-02-01"), KnownFromBasis.RETRIEVED), "r", entries + listOfNotNull(later), commit)
    }

    private fun origin(before: Revision?, revision: Revision) = originOf(revision, before, retrievals::getValue)

    private val first = revision(commit(1, "1"), "a1")

    @Test
    fun `nothing before it`() = assertEquals(RevisionOrigin.FIRST_RECORD, origin(null, first))

    @Test
    fun `the same bytes read by another parser`() =
        assertEquals(RevisionOrigin.REINTERPRETATION, origin(first, revision(commit(2, "2"), "a2")))

    @Test
    fun `other bytes read by the same parser`() =
        assertEquals(RevisionOrigin.SOURCE_CHANGE, origin(first, revision(commit(2, "1"), "b1")))

    @Test
    fun `anything else proves nothing`() {
        assertEquals(RevisionOrigin.UNDETERMINED, origin(first, revision(commit(2, "2"), "b1")), "both differ")
        assertEquals(RevisionOrigin.UNDETERMINED, origin(first, revision(commit(2, "1"), "a2")), "neither differs")
        assertEquals(RevisionOrigin.UNDETERMINED, origin(first, revision(commit(2, "1"), "other")), "another distribution")
        assertEquals(RevisionOrigin.UNDETERMINED, origin(first, revision(commit(2, "1"), "a2", "b1")), "part of the bytes")
        assertEquals(RevisionOrigin.UNDETERMINED, origin(first, revision(null, "b1")), "no commit")
    }

    @Test
    fun `evidence found later does not count`() {
        val later = EvidenceEntry("r", Evidence("b1", EvidenceClaim.OBSERVATION_VALUE), commit(5, "2"))
        assertEquals(RevisionOrigin.REINTERPRETATION, origin(first, revision(commit(2, "2"), "a2", later = later)))
    }
}
