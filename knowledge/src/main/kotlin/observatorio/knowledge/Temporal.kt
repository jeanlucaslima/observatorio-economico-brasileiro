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
 * A date counts only if it is tied to this version of the value:
 * - a publication date, with [EvidenceClaim.VERSION_AVAILABILITY]. Knowing that the source published
 *   something for the period that day is not enough, because the value may have been revised since;
 * - a modification date, if the dataset is documented to give it that meaning.
 *
 * Everything else falls back to when we retrieved the value, so missing history never turns into
 * false history.
 */
fun availabilityOf(
    revision: RecordedRevision,
    valueRetrievedAt: Instant,
    modificationDateMeaning: ModificationDateMeaning,
): Availability {
    val publishedOn = revision.publishedOn
    val modifiedOn = revision.sourceModifiedOn
    return when {
        publishedOn != null && revision.claims(EvidenceClaim.VERSION_AVAILABILITY) ->
            Availability(publishedOn, KnownFromBasis.PUBLISHED)
        modifiedOn != null && modificationDateMeaning == ModificationDateMeaning.REVISION_AVAILABILITY ->
            Availability(modifiedOn, KnownFromBasis.SOURCE_MODIFIED)
        else -> Availability(valueRetrievedAt.knowledgeDate(), KnownFromBasis.RETRIEVED)
    }
}

/** A revision with the facts needed to order it in time. [retrievedAt] is when we first had its value. */
data class DatedRevision(val recorded: RecordedRevision, val retrievedAt: Instant, val availability: Availability)

/**
 * Places a revision in time, rejecting it if its evidence contradicts it.
 *
 * [dataset] is the one its series belongs to. The value must come from that dataset, but other
 * evidence may come from any. Every store must date revisions with this function.
 */
fun dateRevision(revision: RecordedRevision, dataset: Dataset, retrieval: (String) -> Retrieval): DatedRevision {
    val label = "${revision.seriesId} ${revision.period.start}"
    val artifacts = revision.evidence.map { it.claim to retrieval(it.retrievalId) }

    val valueArtifacts = artifacts.filter { it.first == EvidenceClaim.OBSERVATION_VALUE }.map { it.second }
    valueArtifacts.forEach {
        require(it.datasetId == dataset.id) { "$label: value belongs to ${dataset.id} but came from ${it.datasetId}" }
    }
    val valueRetrievedAt = valueArtifacts.minOf { it.retrievedAt }

    // An artifact older than the date it is cited for can only be a plan, such as a release calendar.
    artifacts.forEach { (claim, artifact) ->
        val claimedDate = when (claim) {
            EvidenceClaim.PUBLICATION_TIMING, EvidenceClaim.VERSION_AVAILABILITY -> revision.publishedOn
            EvidenceClaim.MODIFICATION_TIMING -> revision.sourceModifiedOn
            else -> null
        }
        require(claimedDate == null || claimedDate <= artifact.retrievedAt.knowledgeDate()) {
            "$label: $claim evidence was retrieved before $claimedDate"
        }
    }

    val availability = availabilityOf(revision, valueRetrievedAt, dataset.modificationDateMeaning)
    require(availability.knownFrom <= valueRetrievedAt.knowledgeDate()) {
        "$label: value was retrieved before it was available"
    }
    require(revision.kind != ValueKind.OBSERVED || revision.period.end <= availability.knownFrom) {
        "$label: a value known before its period ended cannot be OBSERVED"
    }
    return DatedRevision(revision, valueRetrievedAt, availability)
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
