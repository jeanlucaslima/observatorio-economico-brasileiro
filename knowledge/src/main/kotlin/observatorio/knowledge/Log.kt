package observatorio.knowledge

import java.math.BigDecimal
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate

/** The code that turned artifacts into knowledge. */
data class Interpreter(val serviceId: String, val version: String)

/**
 * One atomic addition to the log. Nothing in the log is ever changed or deleted.
 *
 * [sequence] is the true order. [recordedAt] strictly increases with it, even if the clock goes back.
 */
data class Commit(
    val id: String,
    val sequence: Long,
    val recordedAt: Instant,
    val interpreter: Interpreter,
    val executionId: String? = null,
)

/** A stable ID that is the same whenever the same batch is built again. */
fun revisionId(batchId: String, revision: RecordedRevision): String = stableId(
    batchId, revision.seriesId, revision.period.start, revision.period.startAt,
    revision.value?.let(BigDecimal::stripTrailingZeros)?.toPlainString(), revision.kind, revision.stage,
    revision.missingReason, revision.methodologyId, revision.evidence.first().retrievalId,
)

/** A short hash of [parts]. */
fun stableId(vararg parts: Any?): String =
    MessageDigest.getInstance("SHA-256").digest(parts.joinToString("\u0000").toByteArray())
        .take(16).joinToString("") { "%02x".format(it) }

/** [id] is stable for good, unlike [Revision.number], which is a position in one answer. */
data class RevisionEntry(val id: String, val revision: RecordedRevision, val commit: Commit)

/** Evidence for a revision, including evidence found after the revision was recorded. */
data class EvidenceEntry(val revisionId: String, val evidence: Evidence, val commit: Commit)

/**
 * Our recording was wrong, for example because of a parser bug. The source never said it.
 *
 * A value the source itself changed or withdrew is a new revision instead.
 */
data class RetractionEntry(val revisionId: String, val reason: String, val commit: Commit)

/**
 * We looked at a distribution, and it still served what we had last seen it serve.
 *
 * Applies to periods starting within [from]..[to], except those in [except], where the distribution
 * gave nothing usable.
 */
data class Check(
    val seriesId: String,
    val distributionId: String,
    val from: LocalDate,
    val to: LocalDate,
    val checkedAt: Instant,
    val retrievalIds: List<String>,
    val except: Set<LocalDate> = emptySet(),
) {
    fun covers(period: ReferencePeriod) = period.start in from..to && period.start !in except
}

data class CheckEntry(val check: Check, val commit: Commit)

/**
 * What a dataset's "last modified" date says about one specific revision.
 *
 * [UNVERIFIED] dates are kept as provenance but never used to decide what was known when.
 */
enum class ModificationDateMeaning { UNVERIFIED, REVISION_AVAILABILITY }

/** What we learned, at the time of [commit], about how to read a dataset. The latest one applies. */
data class DatasetInterpretationEntry(
    val datasetId: String,
    val modificationDateMeaning: ModificationDateMeaning,
    val commit: Commit,
)

/** Everything ever recorded about one series' observation for one period. */
data class ObservationLog(
    val revisions: List<RevisionEntry>,
    val evidence: List<EvidenceEntry> = emptyList(),
    val retractions: List<RetractionEntry> = emptyList(),
    val checks: List<CheckEntry> = emptyList(),
    val interpretations: List<DatasetInterpretationEntry> = emptyList(),
) {
    /** The log as it stood at [instant]. */
    fun recordedBy(instant: Instant?): ObservationLog {
        if (instant == null) return this
        fun Commit.seen() = recordedAt <= instant
        return ObservationLog(
            revisions.filter { it.commit.seen() },
            evidence.filter { it.commit.seen() },
            retractions.filter { it.commit.seen() },
            checks.filter { it.commit.seen() },
            interpretations.filter { it.commit.seen() },
        )
    }

    /** Places every revision that has not been retracted. */
    fun dated(retrieval: (String) -> Retrieval): List<DatedRevision> {
        val retracted = retractions.mapTo(mutableSetOf()) { it.revisionId }
        val meaning = interpretations.maxByOrNull { it.commit.sequence }?.modificationDateMeaning
            ?: ModificationDateMeaning.UNVERIFIED
        val placed = revisions.filter { it.id !in retracted }.map { entry ->
            val own = entry.revision.evidence.map { EvidenceEntry(entry.id, it, entry.commit) }
            val all = (own + evidence.filter { it.revisionId == entry.id }).distinctBy { it.evidence }
            place(entry.revision.copy(evidence = all.map { it.evidence }), meaning, retrieval)
                .copy(id = entry.id, evidence = all, recordedIn = entry.commit)
        }
        return if (placed.size < 2) placed else confirm(placed)
    }

    /** Extends what each distribution last served by the checks that found it unchanged. */
    private fun confirm(placed: List<DatedRevision>): List<DatedRevision> {
        val period = placed.first().recorded.period
        val confirmations = checks.map { it.check }.filter { it.covers(period) }.mapNotNull { check ->
            fun DatedRevision.lastServed() = servings
                .filter { it.distributionId == check.distributionId && it.at <= check.checkedAt }.maxOfOrNull { it.at }
            placed.filter { it.lastServed() != null }.maxByOrNull { it.lastServed()!! }
                ?.let { it.id to Serving(check.distributionId, check.checkedAt) }
        }.groupBy({ it.first }, { it.second })
        return placed.map { it.copy(servings = (it.servings + confirmations[it.id].orEmpty()).distinct()) }
    }
}

/** What the log shows for the close of [asOf], using only what was recorded by [recordedBy]. */
fun ObservationLog.observation(
    asOf: LocalDate? = null,
    recordedBy: Instant? = null,
    retrieval: (String) -> Retrieval,
): Observation? = observationAsOf(recordedBy(recordedBy).dated(retrieval), asOf)
