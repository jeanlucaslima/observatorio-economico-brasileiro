package observatorio.ingestion

import java.time.LocalDate
import observatorio.knowledge.ArtifactPointer
import observatorio.knowledge.Check
import observatorio.knowledge.Dataset
import observatorio.knowledge.DatedRevision
import observatorio.knowledge.Evidence
import observatorio.knowledge.EvidenceClaim
import observatorio.knowledge.Finding
import observatorio.knowledge.InstitutionStatement
import observatorio.knowledge.Interpreter
import observatorio.knowledge.ObservationLog
import observatorio.knowledge.QualityDimension
import observatorio.knowledge.QuarantinedRecord
import observatorio.knowledge.RecordedRevision
import observatorio.knowledge.ReferencePeriod
import observatorio.knowledge.Retrieval
import observatorio.knowledge.Series
import observatorio.knowledge.Severity
import observatorio.knowledge.ValueKind
import observatorio.knowledge.dateRevision
import observatorio.knowledge.knowledgeDate
import observatorio.knowledge.revisionId
import observatorio.knowledge.stableId
import observatorio.source.Interpretation
import observatorio.source.ObservationCandidate

/** What is already known that decides what a group's candidates mean. */
class History(
    val dataset: Dataset,
    /** By series, for every series of the dataset that the group touches. A series not listed is unknown. */
    val logs: Map<String, Map<ReferencePeriod, ObservationLog>>,
    val methodologies: Set<String>,
    /** The group's own artifacts, and every one cited in [logs]. */
    val retrievals: Map<String, Retrieval>,
    /** Those of [logs]. */
    val series: Map<String, Series> = emptyMap(),
    /** What the registers of the interpretation said before for the same periods, as last corrected. */
    val statements: List<InstitutionStatement> = emptyList(),
)

/** How many periods ended up how. */
enum class Outcome { NEW, REVISED, UNCHANGED, CONFIRMED_ELSEWHERE, QUARANTINED, ABSENT }

class Classified(val batch: PublicationBatch, val counts: Map<Outcome, Int>)

/** The same for the same group and parser, so each reading of a group is concluded once. */
fun batchId(group: RetrievalGroup, interpreter: Interpreter) = stableId(group.id, interpreter.serviceId, interpreter.version)

/**
 * Decides what [interpretation] adds to [history]. Pure, and never fails on account of the data: what
 * cannot be published is quarantined or becomes a finding.
 *
 * Each value is compared with what the same distribution last served, which is a fact, and not with the
 * version in force, which is an interpretation and may be ambiguous. Only current values are handled:
 * past editions are counted in a finding and stay in the artifact.
 */
fun classify(
    group: RetrievalGroup,
    interpreter: Interpreter,
    interpretation: Interpretation,
    history: History,
    executionId: String?,
): Classified {
    val batchId = batchId(group, interpreter)
    val revisions = mutableListOf<NewRevision>()
    val evidence = mutableListOf<NewEvidence>()
    val quarantine = mutableListOf<QuarantinedRecord>()
    val findings = interpretation.problems.map { it.copy(datasetId = group.datasetId) }.toMutableList()
    val counts = mutableMapOf<Outcome, Int>()
    fun count(outcome: Outcome) = counts.merge(outcome, 1, Int::plus)

    fun retrieval(id: String) = requireNotNull(history.retrievals[id]) { "Unknown retrieval '$id'" }
    fun finding(rule: String, dimension: QualityDimension, severity: Severity, message: String, series: String? = null, period: LocalDate? = null) {
        findings += Finding(
            "ingestion.$rule", dimension, severity, group.datasetId, message, series, period, group.retrievalIds.map { ArtifactPointer(it) },
        )
    }
    fun reject(candidates: List<ObservationCandidate>, reason: String) {
        candidates.forEach { candidate ->
            quarantine += QuarantinedRecord(
                group.datasetId, candidate.seriesId, candidate.period.start,
                listOf(candidate.period.start, candidate.period.end, candidate.value, candidate.kind, candidate.stage, candidate.missingReason)
                    .joinToString(" "),
                listOf(reason), candidate.evidence.map { ArtifactPointer(it.retrievalId, it.locator) }.distinct(),
            )
        }
        count(Outcome.QUARANTINED)
    }

    val (served, past) = interpretation.candidates.partition { c -> c.evidence.any { it.claim.present } }
    if (past.isNotEmpty()) {
        finding("past-editions", QualityDimension.PROVENANCE, Severity.INFO, "${past.size} values of past editions were not recorded")
    }

    val seen = mutableSetOf<Pair<String, LocalDate>>()
    val rejected = mutableSetOf<Pair<String, LocalDate>>()
    served.groupBy { Triple(it.seriesId, it.period.start, it.period.startAt) }.toSortedMap(compareBy({ it.first }, { it.second }, { it.third }))
        .forEach { (key, candidates) ->
            seen += key.first to key.second
            val log = history.logs[key.first]
            val new = try {
                requireNotNull(log) { "Unknown series '${key.first}'" }
                require(candidates.distinctBy { it.period }.size == 1) { "Different periods with the same start" }
                val readings = candidates.map { it.toRevision() }
                require(readings.all { it.sameContentAs(readings.first()) }) { "The source gives different values for one period" }
                val merged = readings.first().copy(evidence = readings.flatMap { it.evidence }.distinct())
                require(merged.evidence.all { it.retrievalId in group.retrievalIds }) { "Cites an artifact outside its group" }
                require(merged.evidence.none { it.claim == EvidenceClaim.SUPERSEDES }) { "Explicit replacements are not supported yet" }
                require(merged.methodologyId == null || merged.methodologyId in history.methodologies) { "Unknown methodology '${merged.methodologyId}'" }
                val other = log.keys.find { it.start == key.second && it.startAt == key.third && it != merged.period }
                require(other == null) { "Already recorded as a period ending ${other!!.end}" }
                merged.also { dateRevision(it, history.dataset, measuredThrough = history.series[it.seriesId]?.measuredThrough, retrieval = ::retrieval) }
            } catch (e: IllegalArgumentException) {
                rejected += key.first to key.second
                reject(candidates, e.message ?: "Contradicts itself")
                return@forEach
            }

            val versions = log[new.period]?.dated(::retrieval).orEmpty()
            val lastServed = versions.lastServedBy(group.distributionId)
            val same = if (lastServed != null) lastServed.takeIf { it.recorded.sameContentAs(new) }
            else versions.filter { it.recorded.sameContentAs(new) }.maxByOrNull { it.retrievedAt }
            when {
                same == null -> {
                    revisions += NewRevision(revisionId(batchId, new), new)
                    count(if (versions.isEmpty()) Outcome.NEW else Outcome.REVISED)
                }
                lastServed == null -> {
                    // A check would say nothing here: it only confirms what this distribution served before.
                    evidence += new.evidence.map { NewEvidence(same.id, it) }
                    count(Outcome.CONFIRMED_ELSEWHERE)
                }
                else -> {
                    evidence += novel(same, new).map { NewEvidence(same.id, it) }
                    count(Outcome.UNCHANGED)
                }
            }
        }

    // A record nobody could place may be any of the periods that seem to be missing.
    val errors = interpretation.problems.filter { it.severity == Severity.ERROR }
    val unplaced = errors.any { it.periodStart == null }
    errors.forEach { problem ->
        problem.periodStart?.let { start -> (problem.seriesId?.let(::listOf) ?: group.seriesIds).forEach { rejected += it to start } }
    }
    // Built once: a file of a hundred thousand values would otherwise build it again for every period it had served.
    val accounted = seen + rejected
    val checks = if (unplaced) emptyList() else interpretation.covers.filter { it.seriesId in history.logs }.distinct().map { cover ->
        val absent = history.logs.getValue(cover.seriesId).filterKeys { it.start in cover.from..cover.to && (cover.seriesId to it.start) !in accounted }
            .filterValues { log -> log.dated(::retrieval).lastServedBy(group.distributionId)?.recorded?.kind.let { it != null && it != ValueKind.MISSING } }
            .keys.map { it.start }
        absent.forEach {
            finding("absent", QualityDimension.COMPLETENESS, Severity.WARNING, "Served before, but missing from an answer that covers it", cover.seriesId, it)
            count(Outcome.ABSENT)
        }
        Check(
            cover.seriesId, group.distributionId, cover.from, cover.to, group.capturedAt, group.retrievalIds,
            absent.toSet() + rejected.filter { it.first == cover.seriesId && it.second in cover.from..cover.to }.map { it.second },
        )
    }

    val notices = interpretation.notices.filter { notice ->
        val source = history.retrievals[notice.source.retrievalId]?.takeIf { it.id in group.retrievalIds }
        val valid = notice.seriesId in history.logs && source != null &&
            listOfNotNull(notice.publishedOn, notice.modifiedOn).all { it <= source.retrievedAt.knowledgeDate() }
        if (!valid) finding("notice", QualityDimension.VALIDITY, Severity.WARNING, "Ignored an impossible notice", notice.seriesId, notice.periodStart)
        valid
    }

    // Only what a register says anew. Leaving an institution out of a register it was in is news too.
    val statements = interpretation.registers.flatMap { read ->
        val before = history.statements.filter { it.register == read.register && it.period == read.period }.associateBy { it.institutionId }
        val listed = read.statements.mapTo(mutableSetOf()) { it.institutionId }
        read.statements.filter { new -> before[new.institutionId]?.sameContentAs(new) != true } +
            before.values.filter { it.institutionId !in listed }.map { InstitutionStatement(it.institutionId, it.register, it.period, null, read.statements.first().source.copy(locator = null)) }
    }
    val named = statements.flatMapTo(mutableSetOf()) { it.groupIds + it.institutionId }
    val identities = interpretation.registers.flatMap { it.institutions }.distinct().let { all ->
        val needed = all.filter { it.id in named }
        val behind = needed.mapNotNullTo(mutableSetOf()) { it.legalEntityId } - named
        all.filter { it.id in behind } + needed
    }

    return Classified(
        PublicationBatch(
            batchId, group.datasetId, interpreter, executionId, group.id, revisions, evidence, checks = checks, notices = notices,
            findings = findings.map { it.copy(message = it.message.storable()) },
            quarantine = quarantine.map { it.copy(content = it.content.storable(), reasons = it.reasons.map(String::storable)) },
            cursors = interpretation.nextCursor?.let { mapOf(group.distributionId to it) }.orEmpty(),
            institutions = identities, statements = statements,
        ),
        counts,
    )
}

/** Concludes [group] without publishing anything from it. Its artifacts stay for a later reading. */
fun setAside(group: RetrievalGroup, interpreter: Interpreter, findings: List<Finding>, executionId: String?) = PublicationBatch(
    batchId(group, interpreter), group.datasetId, interpreter, executionId, group.id,
    findings = findings.map { it.copy(datasetId = group.datasetId, message = it.message.storable()) },
)

/** Text from a damaged artifact may hold anything, including characters a database refuses. */
internal fun String.storable(): String = map { if (it.isISOControl() || it.isSurrogate()) ' ' else it }.joinToString("").take(500)

private fun List<DatedRevision>.lastServedBy(distributionId: String): DatedRevision? =
    mapNotNull { version -> version.servings.filter { it.distributionId == distributionId }.maxOfOrNull { it.at }?.let { version to it } }
        .maxByOrNull { it.second }?.first

/** What [new] proves about [known] that is not on record. That the value is still served is said by the check. */
private fun novel(known: DatedRevision, new: RecordedRevision): List<Evidence> {
    fun Evidence.fact() = Triple(claim, date, refersTo)
    val facts = known.recorded.evidence.map { it.fact() }.toSet()
    return new.evidence.filter { !it.claim.present && it.fact() !in facts }.distinctBy { it.fact() }
}
