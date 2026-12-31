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
 * - a modification date, if the dataset is documented to give it that meaning;
 * - the day we first retrieved the value, which always counts.
 *
 * The earliest one applies, so more evidence never makes a version known later than it already was.
 */
fun availabilityOf(
    revision: RecordedRevision,
    valueRetrievedAt: Instant,
    modificationDateMeaning: ModificationDateMeaning,
): Availability = listOfNotNull(
    revision.earliest(EvidenceClaim.VERSION_AVAILABILITY)?.let { Availability(it, KnownFromBasis.PUBLISHED) },
    revision.sourceModifiedOn
        ?.takeIf { modificationDateMeaning == ModificationDateMeaning.REVISION_AVAILABILITY }
        ?.let { Availability(it, KnownFromBasis.SOURCE_MODIFIED) },
    Availability(valueRetrievedAt.knowledgeDate(), KnownFromBasis.RETRIEVED),
).minWith(compareBy({ it.knownFrom }, { it.basis }))

/** A distribution gave a version as its present answer at one moment. It may have been out of date. */
data class Serving(val distributionId: String, val at: Instant)

/**
 * A revision with the facts needed to order it in time. [retrievedAt] is when we first had its value.
 *
 * [publicOn] and [servings] are facts about the version. Which version was current is not a fact but an
 * interpretation of them: see [observationAsOf].
 */
data class DatedRevision(
    val recorded: RecordedRevision,
    val retrievedAt: Instant,
    val availability: Availability,
    val publicOn: Set<LocalDate> = setOf(availability.knownFrom),
    val servings: List<Serving> = emptyList(),
    val id: String = "",
    val evidence: List<EvidenceEntry> = emptyList(),
    val recordedIn: Commit? = null,
)

/** Places a revision in time without judging whether its evidence makes sense. */
internal fun place(
    revision: RecordedRevision,
    meaning: ModificationDateMeaning,
    retrieval: (String) -> Retrieval,
): DatedRevision {
    fun artifacts(claim: EvidenceClaim) = revision.evidence.filter { it.claim == claim }.map { retrieval(it.retrievalId) }
    val served = artifacts(EvidenceClaim.OBSERVATION_VALUE)
    val valueRetrievedAt = (served + artifacts(EvidenceClaim.PAST_EDITION_VALUE)).minOf { it.retrievedAt }
    val publicOn = revision.evidence.filter {
        it.claim == EvidenceClaim.VERSION_AVAILABILITY ||
            it.claim == EvidenceClaim.MODIFICATION_TIMING && meaning == ModificationDateMeaning.REVISION_AVAILABILITY
    }.mapNotNullTo(mutableSetOf()) { it.date }
    return DatedRevision(
        revision,
        valueRetrievedAt,
        availabilityOf(revision, valueRetrievedAt, meaning),
        publicOn,
        served.map { Serving(it.distributionId, it.retrievedAt) }.distinct(),
    )
}

/**
 * Rejects evidence that cannot be true, whatever else we know.
 *
 * Evidence that merely contradicts the order we inferred for a period's versions is not rejected. It is
 * kept, and [observationAsOf] reports the ambiguity.
 */
fun checkEvidence(
    revision: RecordedRevision,
    evidence: Evidence,
    dataset: Dataset,
    measuredThrough: MeasuredThrough? = null,
    retrieval: (String) -> Retrieval,
) {
    val label = "${revision.seriesId} ${revision.period.start}"
    val artifact = retrieval(evidence.retrievalId)
    if (evidence.claim == EvidenceClaim.OBSERVATION_VALUE || evidence.claim == EvidenceClaim.PAST_EDITION_VALUE) {
        require(artifact.datasetId == dataset.id) {
            "$label: value belongs to ${dataset.id} but came from ${artifact.datasetId}"
        }
    }
    // An artifact older than the date it is cited for can only be a plan, such as a release calendar.
    require(evidence.date == null || evidence.date <= artifact.retrievedAt.knowledgeDate()) {
        "$label: ${evidence.claim} evidence was retrieved before ${evidence.date}"
    }
    require(
        evidence.claim != EvidenceClaim.VERSION_AVAILABILITY || revision.kind != ValueKind.OBSERVED ||
            revision.period.measuredEnd(measuredThrough) <= evidence.date!!,
    ) { "$label: an OBSERVED value cannot have been public before its period ended" }
}

/**
 * Places a new revision in time, rejecting it if its own evidence contradicts it.
 *
 * [dataset] is the one its series belongs to. The value must come from that dataset, but other
 * evidence may come from any. Every store must check new revisions with this function.
 */
fun dateRevision(
    revision: RecordedRevision,
    dataset: Dataset,
    meaning: ModificationDateMeaning = ModificationDateMeaning.UNVERIFIED,
    /** That of the revision's series. */
    measuredThrough: MeasuredThrough? = null,
    retrieval: (String) -> Retrieval,
): DatedRevision {
    val label = "${revision.seriesId} ${revision.period.start}"
    revision.evidence.forEach { checkEvidence(revision, it, dataset, measuredThrough, retrieval) }
    val dated = place(revision, meaning, retrieval)
    val retrievedOn = dated.retrievedAt.knowledgeDate()
    require(dated.publicOn.isEmpty() || dated.publicOn.min() <= retrievedOn) {
        "$label: value was retrieved before it was available"
    }
    require(revision.kind != ValueKind.OBSERVED || revision.period.measuredEnd(measuredThrough) <= dated.availability.knownFrom) {
        "$label: a value known before its period ended cannot be OBSERVED"
    }
    return dated
}

/** A [RecordedRevision] placed in its observation's history. [number] starts at 1. */
data class Revision(
    val number: Int,
    val recorded: RecordedRevision,
    val availability: Availability,
    val id: String = "",
    val evidence: List<EvidenceEntry> = emptyList(),
    val recordedIn: Commit? = null,
)

/** How we know which version was current. */
enum class CurrentBasis {
    /** We know of no other version. */
    ONLY_KNOWN_VERSION,

    /** The source says it replaced the others. */
    AUTHORITATIVE_ORDER,

    /** It appears last in the evidence we have. */
    INFERRED_ORDER,

    /** The evidence does not settle it. See [Observation.candidates]. */
    AMBIGUOUS,
}

/**
 * One period's history, containing only what was known on the day it was asked for.
 *
 * [candidates] holds every version that may have been current. There is one unless [currentBasis] is
 * [CurrentBasis.AMBIGUOUS], in which case they differ and there is no [current] value.
 */
data class Observation(
    val period: ReferencePeriod,
    val revisions: List<Revision>,
    val candidates: List<Revision>,
    val currentBasis: CurrentBasis,
) {
    init {
        require(revisions.isNotEmpty()) { "An observation needs at least one revision" }
        require(candidates.isNotEmpty() && revisions.containsAll(candidates)) { "Candidates must be known revisions" }
        require((candidates.size > 1) == (currentBasis == CurrentBasis.AMBIGUOUS)) { "Only ambiguity has several candidates" }
        require(candidates.size > 1 || candidates.single() == revisions.last()) { "The current revision must be last" }
    }

    val current: Revision? get() = candidates.singleOrNull()

    /** False only if every version that may have been current is [ValueKind.MISSING]. */
    val holdsValue: Boolean get() = candidates.any { it.recorded.kind != ValueKind.MISSING }
}

/**
 * Builds one period's observation as known at the close of [asOf], or with everything known if null.
 *
 * This is the only place `asOf` is applied. Revisions are listed by availability, except that an
 * established current one comes last.
 */
fun observationAsOf(revisions: List<DatedRevision>, asOf: LocalDate?): Observation? {
    val visible = revisions
        .filter { asOf == null || it.availability.knownFrom <= asOf }
        .sortedWith(compareBy({ it.availability.knownFrom }, { it.retrievedAt }))
    if (visible.isEmpty()) return null
    val (candidates, basis) = currentAmong(visible, asOf)
    val ordered = if (candidates.size == 1) visible - candidates.single() + candidates.single() else visible
    val numbered = ordered.mapIndexed { index, it ->
        it to Revision(index + 1, it.recorded, it.availability, it.id, it.evidence, it.recordedIn)
    }
    return Observation(
        visible.first().recorded.period,
        numbered.map { it.second },
        numbered.filter { it.first in candidates }.map { it.second },
        basis,
    )
}
