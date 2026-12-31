package observatorio.ingestion

import java.time.Instant
import java.time.temporal.ChronoUnit
import observatorio.knowledge.Dataset
import observatorio.knowledge.Dimension
import observatorio.knowledge.EvidenceClaim
import observatorio.knowledge.Institution
import observatorio.knowledge.InstitutionKind
import observatorio.knowledge.RecordedRevision
import observatorio.knowledge.Retrieval
import observatorio.knowledge.Series
import observatorio.knowledge.SeriesOrigin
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
    /** Those already known, of all that the batch names. */
    val institutions: Map<String, Institution> = emptyMap(),
)

/** Every artifact [this] cites. */
fun PublicationBatch.citedRetrievals(): Set<String> =
    (revisions.flatMap { it.revision.evidence } + evidence.map { it.evidence }).mapTo(mutableSetOf()) { it.retrievalId } +
        checks.flatMap { it.retrievalIds } + notices.map { it.source.retrievalId } + statements.map { it.source.retrievalId }

/** Every earlier revision [this] refers to. */
fun PublicationBatch.citedRevisions(): Set<String> {
    val new = revisions.mapTo(mutableSetOf()) { it.id }
    val replaced = (revisions.flatMap { it.revision.evidence } + evidence.map { it.evidence })
        .filter { it.claim == EvidenceClaim.SUPERSEDES }.mapNotNull { it.refersTo }
    val used = revisions.flatMap { it.revision.derivation?.inputs.orEmpty() }.map { it.revisionId }
    return (evidence.map { it.revisionId } + retractions.map { it.revisionId } + replaced + used).toSet() - new
}

/** Every institution [this] names. */
fun PublicationBatch.citedInstitutions(): Set<String> =
    (institutions.flatMap { listOfNotNull(it.id, it.legalEntityId) } + statements.flatMap { it.groupIds + it.institutionId } +
        revisions.flatMap { it.revision.derivation?.run { missing + notApplicable }.orEmpty() }).toSet()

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
        checkDerivation(revision, context)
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
    checkInstitutions(context)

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
 * What can be said for certain about the inputs of a calculated value, whatever the method: that they exist, that they
 * are of the same period, and that they are not figures of two consolidation scopes, which count the same bank twice.
 */
private fun checkDerivation(revision: RecordedRevision, context: BatchContext) {
    val series = context.series.getValue(revision.seriesId)
    val label = "${revision.seriesId} ${revision.period.start}"
    require((series.origin == SeriesOrigin.DERIVED) == (revision.derivation != null)) { "$label: only a derived series has derived values, and it has no others" }
    revision.derivation?.run { missing + notApplicable }.orEmpty().forEach { require(it in context.institutions) { "$label: unknown institution '$it'" } }
    val inputs = revision.derivation?.inputs.orEmpty().map { input ->
        val used = requireNotNull(context.revisions[input.revisionId]) { "$label: unknown input revision '${input.revisionId}'" }
        require(used.seriesId == input.seriesId) { "$label: revision '${input.revisionId}' is of '${used.seriesId}', not of '${input.seriesId}'" }
        require(used.value != null) { "$label: input '${input.revisionId}' has no value" }
        require(used.period == revision.period) { "$label: input '${input.revisionId}' is of another period" }
        requireNotNull(context.series[used.seriesId]) { "Unknown series '${used.seriesId}'" }
    }
    fun code(input: Series, dimension: String) = input.dimensions.find { it.dimension == dimension }?.let { it.scheme to it.code }
    val scopes = inputs.map { code(it, Dimension.CONSOLIDATION) }.distinct()
    require(scopes.size <= 1) { "$label: the inputs have different consolidation scopes" }
    val about = inputs.mapNotNull { input -> code(input, Dimension.INSTITUTION)?.let { input.indicatorId to it } }
    require(about.isEmpty() || scopes.single() != null) { "$label: figures of institutions need a consolidation scope" }
    require(about.distinct().size == about.size) { "$label: an institution is counted twice" }
}

private fun PublicationBatch.checkInstitutions(context: BatchContext) {
    require(institutions.distinctBy { it.id }.size == institutions.size) { "Duplicate institutions" }
    val named = context.institutions + institutions.associateBy { it.id }
    institutions.forEach { new ->
        require(context.institutions[new.id] in setOf(null, new)) { "Institution '${new.id}' cannot change its identity" }
        new.legalEntityId?.let { require(named[it]?.kind == InstitutionKind.LEGAL_ENTITY) { "'${new.id}': '$it' is not a known legal entity" } }
    }
    require(statements.distinctBy { Triple(it.register, it.institutionId, it.period.start) }.size == statements.size) { "A register says two things about one institution" }
    statements.forEach { said ->
        require(named[said.institutionId]?.kind in setOf(InstitutionKind.OPERATING_INSTITUTION, InstitutionKind.REPORTING_GROUP)) { "Unknown institution '${said.institutionId}'" }
        said.groupIds.forEach { require(named[it]?.kind == InstitutionKind.REPORTING_GROUP) { "'${said.institutionId}': '$it' is not a known group" } }
        require(context.retrievals.getValue(said.source.retrievalId).datasetId == datasetId) { "A statement must come from the dataset of its commit" }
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
        externalCode, indicatorId, datasetId, frequency, transformation, unit.code, origin,
        dimensions.map { Triple(it.dimension, it.scheme, it.code) }.toSet(),
    )
    require(old.identity() == new.identity()) { "Series '${old.id}' cannot change what it measures. Register a new series" }
}

/** What every store requires of an acquisition before keeping it. */
fun checkAcquisition(retrieval: Retrieval, acquisition: Acquisition) {
    require(acquisition.retrievalId == retrieval.id) { "The acquisition describes '${acquisition.retrievalId}', not '${retrieval.id}'" }
    require(acquisition.acquiredAt <= retrieval.retrievedAt) { "'${retrieval.id}' cannot have been acquired after it was recorded" }
}
