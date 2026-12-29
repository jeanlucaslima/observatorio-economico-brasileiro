package observatorio.knowledge

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Dates of knowledge are Brazilian calendar days, and `asOf` means the close of that day. */
val KNOWLEDGE_ZONE: ZoneId = ZoneId.of("America/Sao_Paulo")

fun Instant.knowledgeDate(): LocalDate = atZone(KNOWLEDGE_ZONE).toLocalDate()

enum class KnownFromBasis { PUBLISHED, SOURCE_MODIFIED, RETRIEVED }

data class Availability(val knownFrom: LocalDate, val basis: KnownFromBasis)

/**
 * The first day a revision can be shown to have been available.
 *
 * A modification date counts only if the dataset is documented to give it that meaning. Everything
 * else falls back to when we retrieved it, so missing history never turns into false history.
 */
fun availabilityOf(
    revision: RecordedRevision,
    retrievedAt: Instant,
    modificationDateMeaning: ModificationDateMeaning,
): Availability {
    val modifiedOn = revision.sourceModifiedOn
    return when {
        revision.publishedOn != null -> Availability(revision.publishedOn, KnownFromBasis.PUBLISHED)
        modifiedOn != null && modificationDateMeaning == ModificationDateMeaning.REVISION_AVAILABILITY ->
            Availability(modifiedOn, KnownFromBasis.SOURCE_MODIFIED)
        else -> Availability(retrievedAt.knowledgeDate(), KnownFromBasis.RETRIEVED)
    }
}

/** Rejects revisions that contradict the time they were retrieved. */
fun requireConsistent(revision: RecordedRevision, retrievedAt: Instant) {
    val retrievedOn = retrievedAt.knowledgeDate()
    val label = "${revision.seriesId} ${revision.period.start}"
    revision.publishedOn?.let { require(it <= retrievedOn) { "$label: published after it was retrieved" } }
    revision.sourceModifiedOn?.let { require(it <= retrievedOn) { "$label: modified after it was retrieved" } }
    if (revision.kind == ValueKind.OBSERVED) {
        require(revision.period.end <= retrievedOn) { "$label: a period that has not ended cannot be OBSERVED" }
    }
}

/** A [RecordedRevision] placed in its observation's history. [number] starts at 1. */
data class Revision(val number: Int, val recorded: RecordedRevision, val availability: Availability)

/** One period's value and history, containing only what was known on the day it was asked for. */
data class Observation(val period: ReferencePeriod, val revisions: List<Revision>) {
    init {
        require(revisions.isNotEmpty()) { "An observation needs at least one revision" }
    }

    val current: Revision get() = revisions.last()
}

/** A revision with the facts needed to order it in time. */
data class DatedRevision(val recorded: RecordedRevision, val retrievedAt: Instant, val availability: Availability)

/**
 * Builds one period's observation as known at the close of [asOf], or with everything known if null.
 *
 * This is the only place `asOf` is applied. The current value is taken from the filtered history, so
 * the two cannot disagree. Numbers follow availability order, so a later revision never changes them.
 */
fun observationAsOf(revisions: List<DatedRevision>, asOf: LocalDate?): Observation? {
    val visible = revisions
        .filter { asOf == null || it.availability.knownFrom <= asOf }
        .sortedWith(compareBy({ it.availability.knownFrom }, { it.retrievedAt }))
        .mapIndexed { index, it -> Revision(index + 1, it.recorded, it.availability) }
    return if (visible.isEmpty()) null else Observation(visible.first().recorded.period, visible)
}
