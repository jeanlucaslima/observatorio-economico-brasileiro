package observatorio.ingestion

import java.time.Instant
import java.time.temporal.ChronoUnit
import observatorio.knowledge.Dataset
import observatorio.knowledge.EvidenceClaim
import observatorio.knowledge.RecordedRevision
import observatorio.knowledge.Retrieval
import observatorio.knowledge.Series
import observatorio.knowledge.checkEvidence
import observatorio.knowledge.dateRevision
import observatorio.knowledge.knowledgeDate

/** What a store must look up, inside the committing transaction, to judge a batch. */
class BatchContext(
    val dataset: Dataset,
    val series: Map<String, Series>,
    val methodologies: Set<String>,
    val retrievals: Map<String, Retrieval>,
    /** Earlier revisions the batch refers to. */
    val revisions: Map<String, RecordedRevision>,
)

/** Every artifact [this] cites. */
fun PublicationBatch.citedRetrievals(): Set<String> =
    (revisions.flatMap { it.revision.evidence } + evidence.map { it.evidence }).mapTo(mutableSetOf()) { it.retrievalId } +
        checks.flatMap { it.retrievalIds } + notices.map { it.source.retrievalId }

/** Every earlier revision [this] refers to. */
fun PublicationBatch.citedRevisions(): Set<String> {
    val new = revisions.mapTo(mutableSetOf()) { it.id }
    val replaced = (revisions.flatMap { it.revision.evidence } + evidence.map { it.evidence })
        .filter { it.claim == EvidenceClaim.SUPERSEDES }.mapNotNull { it.refersTo }
    return (evidence.map { it.revisionId } + retractions.map { it.revisionId } + replaced).toSet() - new
}

/** The rules every store applies before committing. Throws [IllegalArgumentException] on the first problem. */
fun PublicationBatch.validate(context: BatchContext) {
    fun retrieval(id: String) = requireNotNull(context.retrievals[id]) { "Unknown retrieval '$id'" }
    fun checkSeries(id: String) {
        val series = requireNotNull(context.series[id]) { "Unknown series '$id'" }
        require(series.datasetId == datasetId) { "Series '$id' is not in dataset '$datasetId'" }
    }
    citedRetrievals().forEach(::retrieval)
    checks.forEach { checkSeries(it.seriesId) }
    notices.forEach { notice ->
        checkSeries(notice.seriesId)
        val retrievedOn = retrieval(notice.source.retrievalId).retrievedAt.knowledgeDate()
        require(listOfNotNull(notice.publishedOn, notice.modifiedOn).all { it <= retrievedOn }) {
            "A notice for ${notice.seriesId} ${notice.periodStart} names a date after its retrieval. That is a plan, not a confirmation"
        }
    }

    val new = revisions.associate { it.id to it.revision }
    require(new.size == revisions.size) { "Duplicate revision IDs" }
    require(new.keys.none { it in context.revisions }) { "A revision was already recorded" }
    revisions.groupBy { it.revision.seriesId to it.revision.period.let { p -> p.start to p.startAt } }.values.forEach { same ->
        require(same.distinctBy { it.revision.period }.size == 1) { "Different periods with the same start" }
    }
    revisions.forEach { (_, revision) ->
        checkSeries(revision.seriesId)
        dateRevision(revision, context.dataset, measuredThrough = context.series.getValue(revision.seriesId).measuredThrough, retrieval = ::retrieval)
    }

    fun known(id: String) = requireNotNull(context.revisions[id] ?: new[id]) { "Unknown revision '$id'" }
    evidence.forEach { (id, evidence) ->
        require(id !in new) { "Evidence for a new revision belongs in the revision" }
        val target = known(id)
        checkSeries(target.seriesId)
        checkEvidence(target, evidence, context.dataset, context.series.getValue(target.seriesId).measuredThrough, ::retrieval)
        require(evidence.claim != EvidenceClaim.METHODOLOGY || target.methodologyId in setOf(null, evidence.refersTo)) {
            "Revision '$id' already has another methodology"
        }
    }
    retractions.forEach { checkSeries(known(it.revisionId).seriesId) }

    val claims = revisions.flatMap { (id, revision) -> revision.evidence.map { Triple(id, revision, it) } } +
        evidence.map { Triple(it.revisionId, known(it.revisionId), it.evidence) }
    claims.forEach { (id, revision, evidence) ->
        when (evidence.claim) {
            EvidenceClaim.METHODOLOGY ->
                require(evidence.refersTo in context.methodologies) { "Unknown methodology '${evidence.refersTo}'" }
            EvidenceClaim.SUPERSEDES -> {
                val replaced = known(evidence.refersTo!!)
                require(evidence.refersTo != id && replaced.seriesId == revision.seriesId && replaced.period == revision.period) {
                    "A revision can only supersede another one of the same observation"
                }
            }
            else -> Unit
        }
    }
}

/**
 * When to date a commit that follows one made at [previous]. Always later.
 *
 * Whole milliseconds, because the graph shows no more. A finer time would come back from a client cut
 * short, and `recordedBy` would leave out the very commit it names.
 */
fun nextRecordedAt(previous: Instant?, now: Instant): Instant {
    val today = now.truncatedTo(ChronoUnit.MILLIS)
    return if (previous == null || today > previous) today else previous.truncatedTo(ChronoUnit.MILLIS).plusMillis(1)
}

/** Rejects a change to what an existing series is, as opposed to how it is described. */
fun requireSameSeries(old: Series, new: Series) {
    fun Series.identity() = listOf(
        externalCode, indicatorId, datasetId, frequency, transformation, unit.code,
        dimensions.map { Triple(it.dimension, it.scheme, it.code) }.toSet(),
    )
    require(old.identity() == new.identity()) { "Series '${old.id}' cannot change what it measures. Register a new series" }
}

/** What every store requires of an acquisition before keeping it. */
fun checkAcquisition(retrieval: Retrieval, acquisition: Acquisition) {
    require(acquisition.retrievalId == retrieval.id) { "The acquisition describes '${acquisition.retrievalId}', not '${retrieval.id}'" }
    require(acquisition.acquiredAt <= retrieval.retrievedAt) { "'${retrieval.id}' cannot have been acquired after it was recorded" }
}
