package observatorio.knowledge

/** Why a revision differs from the one before it, as far as the artifacts can show. */
enum class RevisionOrigin {
    /** There is none before it in this answer. */
    FIRST_RECORD,

    /** One parser version read different values from different bytes of one distribution. */
    SOURCE_CHANGE,

    /** Another parser version read the very same bytes, so the source did not change anything. */
    REINTERPRETATION,

    /** We calculated it again by the same method, from other revisions of the inputs or from other inputs. */
    INPUT_CHANGE,

    /** We calculated it by another method, or by another version of it. */
    METHOD_CHANGE,

    /** The artifacts do not settle it. */
    UNDETERMINED,
}

/**
 * Compares the artifacts [revision] and the one [before] it were read from, and the code that read them.
 *
 * Only the evidence each was recorded with counts. Evidence found later may come from an artifact that another
 * parser version read, or that was served long after the value first was. Different bytes prove nothing about the source if
 * they come from different distributions, which can be out of step with each other, or if they were read by
 * different code.
 */
fun originOf(revision: Revision, before: Revision?, retrieval: (String) -> Retrieval): RevisionOrigin {
    if (before == null) return RevisionOrigin.FIRST_RECORD
    val derivation = revision.recorded.derivation
    val earlier = before.recorded.derivation
    if (derivation != null && earlier != null) return when {
        revision.recorded.methodologyId != before.recorded.methodologyId -> RevisionOrigin.METHOD_CHANGE
        !derivation.sameAs(earlier) -> RevisionOrigin.INPUT_CHANGE
        else -> RevisionOrigin.UNDETERMINED
    }
    val reader = revision.recordedIn?.interpreter ?: return RevisionOrigin.UNDETERMINED
    val earlierReader = before.recordedIn?.interpreter ?: return RevisionOrigin.UNDETERMINED
    val read = revision.ownArtifacts(retrieval)
    val earlierRead = before.ownArtifacts(retrieval)
    val distributions = (read + earlierRead).distinctBy { it.distributionId }
    if (read.isEmpty() || earlierRead.isEmpty() || distributions.size > 1) return RevisionOrigin.UNDETERMINED

    val bytes = read.map { it.contentSha256 }.toSet()
    val earlierBytes = earlierRead.map { it.contentSha256 }.toSet()
    return when {
        bytes == earlierBytes && reader != earlierReader -> RevisionOrigin.REINTERPRETATION
        reader == earlierReader && bytes.none { it in earlierBytes } -> RevisionOrigin.SOURCE_CHANGE
        else -> RevisionOrigin.UNDETERMINED
    }
}

/** The artifacts a revision's value was read from when it was recorded. */
private fun Revision.ownArtifacts(retrieval: (String) -> Retrieval): List<Retrieval> = valueEvidence.map { retrieval(it.retrievalId) }

private val Revision.valueEvidence: List<Evidence>
    get() = evidence.filter { it.commit == recordedIn }.map { it.evidence }
        .filter { it.claim.present || it.claim == EvidenceClaim.PAST_EDITION_VALUE }

/** The retrievals [originOf] needs to explain every revision of [observations]. */
fun retrievalsForOrigins(observations: Collection<Observation>): Set<String> = observations.filter { it.revisions.size > 1 }
    .flatMap { it.revisions }.flatMapTo(mutableSetOf()) { revision -> revision.valueEvidence.map { it.retrievalId } }
