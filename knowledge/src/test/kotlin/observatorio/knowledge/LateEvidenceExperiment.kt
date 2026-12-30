package observatorio.knowledge

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * An experiment for docs/ingestion.md, not an implementation. The private types model the proposed
 * append-only log. Dating and `asOf` use the real [dateRevision] and [observationAsOf].
 *
 * Tests named "today" show what the current rules do when a log is naively appended to.
 */
class LateEvidenceExperiment {
    private data class Recorded(val id: String, val revision: RecordedRevision, val at: Instant)

    /** Proof that a revision was public [on] a day, recorded after the revision itself. */
    private data class LateProof(val revisionId: String, val on: LocalDate, val retrievalId: String, val at: Instant)

    private data class Retraction(val revisionId: String, val at: Instant)

    private data class Interpretation(val meaning: ModificationDateMeaning, val at: Instant)

    private data class Log(
        val revisions: List<Recorded>,
        val proofs: List<LateProof> = emptyList(),
        val retractions: List<Retraction> = emptyList(),
        val interpretations: List<Interpretation> = emptyList(),
    ) {
        /** Reads the log as it stood at [recordedBy], then applies today's rules unchanged. */
        fun dated(recordedBy: Instant?): List<DatedRevision> {
            fun seen(at: Instant) = recordedBy == null || at <= recordedBy
            val meaning = interpretations.filter { seen(it.at) }.maxByOrNull { it.at }?.meaning
                ?: ModificationDateMeaning.UNVERIFIED
            val retracted = retractions.filter { seen(it.at) }.map { it.revisionId }
            return revisions.filter { seen(it.at) && it.id !in retracted }.map { recorded ->
                val proof = proofs.filter { it.revisionId == recorded.id && seen(it.at) }.minByOrNull { it.on }
                dateRevision(recorded.revision.with(proof), dataset.copy(modificationDateMeaning = meaning), ::retrieval)
            }
        }

        fun value(asOf: String? = null, recordedBy: Instant? = null): String? =
            observationAsOf(dated(recordedBy), asOf?.let(LocalDate::parse))?.current?.recorded?.value?.toString()

        private fun RecordedRevision.with(proof: LateProof?) =
            if (proof == null) this
            else copy(
                publishedOn = proof.on,
                evidence = evidence + Evidence(proof.retrievalId, EvidenceClaim.VERSION_AVAILABILITY),
            )
    }

    /**
     * The proposed guard. Late proof may only move a revision earlier, and never to or before a day on
     * which we saw a different version.
     */
    private fun accepts(log: Log, proof: LateProof): Boolean {
        fun knownFrom(log: Log, id: String) =
            log.copy(revisions = log.revisions.filter { it.id == id }).dated(null).single().availability.knownFrom
        val before = knownFrom(log, proof.revisionId)
        val after = knownFrom(log.copy(proofs = log.proofs + proof), proof.revisionId)
        val others = log.revisions.filter { it.id != proof.revisionId }.map { knownFrom(log, it.id) }
        return after <= before && others.none { it >= after && it <= before }
    }

    private fun revision(id: String, value: String, retrievedOn: String, modifiedOn: String? = null) = Recorded(
        id,
        RecordedRevision(
            "s", ReferencePeriod.month(YearMonth.of(2025, 12)), BigDecimal(value), ValueKind.OBSERVED,
            listOfNotNull(
                Evidence(retrievedOn, EvidenceClaim.OBSERVATION_VALUE),
                modifiedOn?.let { Evidence(retrievedOn, EvidenceClaim.MODIFICATION_TIMING) },
            ),
            sourceModifiedOn = modifiedOn?.let(LocalDate::parse),
        ),
        noon(retrievedOn),
    )

    @Test
    fun `late proof changes the retrospective answer but not what we knew then`() {
        val before = Log(listOf(revision("a", "1.0", "2026-01-20")))
        val proof = LateProof("a", LocalDate.parse("2026-01-10"), "2026-02-15", noon("2026-02-15"))
        assertTrue(accepts(before, proof))
        val after = before.copy(proofs = listOf(proof))

        assertNull(before.value(asOf = "2026-01-12"))
        assertEquals("1.0", after.value(asOf = "2026-01-12"), "it was public, and we can now show it")
        assertNull(after.value(asOf = "2026-01-12", recordedBy = noon("2026-02-14")), "the old analysis is reproducible")
        assertNull(after.value(recordedBy = noon("2026-01-12")), "we did not have it that day")
        assertEquals("1.0", after.value(recordedBy = noon("2026-01-20")))
    }

    @Test
    fun `today, proof older than another version's sighting makes the stale value current`() {
        val log = Log(listOf(revision("a", "1.0", "2026-01-20"), revision("b", "1.1", "2026-02-20")))
        val proof = LateProof("b", LocalDate.parse("2026-01-15"), "2026-03-01", noon("2026-03-01"))

        assertEquals("1.1", log.value())
        assertEquals("1.0", log.copy(proofs = listOf(proof)).value(), "b is newest, but now sorts before a")
        assertFalse(accepts(log, proof))
        assertTrue(accepts(log, proof.copy(on = LocalDate.parse("2026-02-10"))))
    }

    @Test
    fun `today, an old edition without a proven date becomes the current value`() {
        val current = revision("b", "1.1", "2026-02-20")
        val oldEdition = revision("a", "1.0", "2026-03-01")
        assertEquals("1.0", Log(listOf(current, oldEdition)).value())

        val dated = LateProof("a", LocalDate.parse("2026-01-10"), "2026-03-01", noon("2026-03-01"))
        val placed = Log(listOf(current, oldEdition), listOf(dated))
        assertEquals("1.1", placed.value())
        assertEquals("1.0", placed.value(asOf = "2026-01-12"))
    }

    @Test
    fun `late proof can move availability later under today's precedence, so the guard refuses it`() {
        val log = Log(
            listOf(revision("a", "1.0", "2026-01-20", modifiedOn = "2026-01-10")),
            interpretations = listOf(Interpretation(ModificationDateMeaning.REVISION_AVAILABILITY, noon("2026-01-01"))),
        )
        val later = LateProof("a", LocalDate.parse("2026-01-15"), "2026-03-01", noon("2026-03-01"))
        assertEquals("1.0", log.value(asOf = "2026-01-12"))
        assertNull(log.copy(proofs = listOf(later)).value(asOf = "2026-01-12"))
        assertFalse(accepts(log, later))
    }

    @Test
    fun `learning what a modification date means is itself dated knowledge`() {
        val log = Log(
            listOf(revision("a", "1.0", "2026-01-20", modifiedOn = "2026-01-10")),
            interpretations = listOf(Interpretation(ModificationDateMeaning.REVISION_AVAILABILITY, noon("2026-03-01"))),
        )
        assertEquals("1.0", log.value(asOf = "2026-01-12"))
        assertNull(log.value(asOf = "2026-01-12", recordedBy = noon("2026-02-01")))
    }

    @Test
    fun `a parser correction replaces our mistake without inventing a revision`() {
        val wrong = revision("wrong", "10", "2026-01-20")
        val right = revision("right", "1.0", "2026-01-20").copy(at = noon("2026-02-15"))
        val log = Log(listOf(wrong, right), retractions = listOf(Retraction("wrong", noon("2026-02-15"))))

        assertEquals("1.0", log.value(asOf = "2026-01-20"), "the source said 1.0 all along")
        assertEquals(1, observationAsOf(log.dated(null), null)!!.revisions.size)
        assertEquals("10", log.value(recordedBy = noon("2026-02-01")), "but we were serving 10")
    }

    private companion object {
        val dataset = Dataset("d", "D", "Dataset", "src")

        fun noon(day: String): Instant = Instant.parse("${day}T15:00:00Z")

        /** Retrievals are named after the day they were made. */
        fun retrieval(id: String) = Retrieval(id, "d", noon(id), "https://example.org", "00", "test")
    }
}
