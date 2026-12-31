package observatorio.memory

import java.time.Instant
import java.time.LocalDate
import java.util.SortedMap
import java.util.TreeMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import observatorio.ingestion.AnotherWriter
import observatorio.ingestion.Acquired
import observatorio.ingestion.Acquisition
import observatorio.ingestion.Attempt
import observatorio.ingestion.checkAcquisition
import observatorio.ingestion.BatchContext
import observatorio.ingestion.CatalogEntries
import observatorio.ingestion.CommitResult
import observatorio.ingestion.Execution
import observatorio.ingestion.IngestionStore
import observatorio.ingestion.NewRevision
import observatorio.ingestion.PublicationBatch
import observatorio.ingestion.Recorded
import observatorio.ingestion.RetrievalGroup
import observatorio.ingestion.nextRecordedAt
import observatorio.ingestion.requireSameSeries
import observatorio.ingestion.validate
import observatorio.knowledge.ArtifactAcquisition
import observatorio.knowledge.Check
import observatorio.knowledge.CheckEntry
import observatorio.knowledge.Commit
import observatorio.knowledge.Dataset
import observatorio.knowledge.DatasetInterpretationEntry
import observatorio.knowledge.DimensionFacet
import observatorio.knowledge.DimensionValue
import observatorio.knowledge.Distribution
import observatorio.knowledge.EvidenceEntry
import observatorio.knowledge.Indicator
import observatorio.knowledge.Institution
import observatorio.knowledge.InstitutionFilter
import observatorio.knowledge.InstitutionStatement
import observatorio.knowledge.NamedInstitution
import observatorio.knowledge.Interpreter
import observatorio.knowledge.Methodology
import observatorio.knowledge.Noted
import observatorio.knowledge.Observation
import observatorio.knowledge.ObservationLog
import observatorio.knowledge.ObservationPage
import observatorio.knowledge.ObservationQuery
import observatorio.knowledge.Page
import observatorio.knowledge.PublicationNotice
import observatorio.knowledge.RecordedRevision
import observatorio.knowledge.RecordingSpan
import observatorio.knowledge.ReferencePeriod
import observatorio.knowledge.Retrieval
import observatorio.knowledge.RetractionEntry
import observatorio.knowledge.RevisionEntry
import observatorio.knowledge.Series
import observatorio.knowledge.SeriesFilter
import observatorio.knowledge.Source
import observatorio.knowledge.coverageOf
import observatorio.knowledge.folded
import observatorio.knowledge.observation
import observatorio.knowledge.rank
import observatorio.knowledge.requireReadable
import observatorio.knowledge.requireReadableTimes
import observatorio.knowledge.revisionId
import observatorio.knowledge.searchTerms
import observatorio.knowledge.searchWords

/** Fixed data to start a store with. */
data class KnowledgeData(
    val sources: List<Source> = emptyList(),
    val datasets: List<Dataset> = emptyList(),
    val distributions: List<Distribution> = emptyList(),
    val indicators: List<Indicator> = emptyList(),
    val methodologies: List<Methodology> = emptyList(),
    val series: List<Series> = emptyList(),
    val retrievals: List<Retrieval> = emptyList(),
    val revisions: List<RecordedRevision> = emptyList(),
) {
    val catalog get() = CatalogEntries(sources, datasets, distributions, indicators, methodologies, series)
}

/** Keeps everything in memory, following the same rules as a durable store. For tests and samples. */
class InMemoryKnowledgeStore(data: KnowledgeData = KnowledgeData()) : IngestionStore {
    private val lock = ReentrantLock()
    private val sources = TreeMap<String, Source>()
    private val datasets = TreeMap<String, Dataset>()
    private val distributions = TreeMap<String, Distribution>()
    private val indicators = TreeMap<String, Indicator>()
    private val methodologies = TreeMap<String, Methodology>()
    private val series = TreeMap<String, Series>()

    private val retrievals = LinkedHashMap<String, Pair<Retrieval, String>>()
    private val acquisitions = LinkedHashMap<String, Acquisition>()
    private val groups = mutableListOf<RetrievalGroup>()
    private val attempts = mutableListOf<Attempt>()
    private val executions = LinkedHashMap<String, Execution>()

    private val commits = mutableListOf<Pair<Commit, PublicationBatch>>()
    private val revisions = LinkedHashMap<String, RevisionEntry>()
    private val periods = HashMap<String, SortedMap<ReferencePeriod, MutableList<RevisionEntry>>>()
    private val evidence = HashMap<String, MutableList<EvidenceEntry>>()
    private val retractions = LinkedHashMap<String, RetractionEntry>()
    private val institutions = TreeMap<String, Institution>()

    init {
        registerNow(data.catalog)
        data.retrievals.forEach { recordNow(it, it.id) }
        val seededAt = data.retrievals.maxOfOrNull { it.retrievedAt } ?: Instant.EPOCH
        data.revisions.groupBy { series.require("series", it.seriesId).datasetId }.forEach { (dataset, revisions) ->
            val id = "seed:$dataset"
            commitNow(
                PublicationBatch(
                    id, dataset, Interpreter("seed", "1"), revisions = revisions.map { NewRevision(revisionId(id, it), it) },
                ),
                0,
                seededAt,
            )
        }
    }

    private val writing = AtomicBoolean()

    override suspend fun <T> exclusively(block: suspend () -> T): T {
        if (!writing.compareAndSet(false, true)) throw AnotherWriter()
        return try {
            block()
        } finally {
            writing.set(false)
        }
    }

    // Catalog

    override suspend fun register(entries: CatalogEntries) = lock.withLock { registerNow(entries) }

    private fun registerNow(entries: CatalogEntries) {
        fun <T> merge(kind: String, old: Map<String, T>, new: List<T>, id: (T) -> String): Map<String, T> {
            require(new.distinctBy(id).size == new.size) { "Duplicate $kind IDs" }
            return old + new.associateBy(id)
        }
        val newSources = merge("source", sources, entries.sources) { it.id }
        val newDatasets = merge("dataset", datasets, entries.datasets) { it.id }
        val newDistributions = merge("distribution", distributions, entries.distributions) { it.id }
        val newMethodologies = merge("methodology", methodologies, entries.methodologies) { it.id }
        val newIndicators = merge("indicator", indicators, entries.indicators) { it.id }
        val newSeries = merge("series", series, entries.series) { it.id }

        entries.datasets.forEach {
            newSources.require("source", it.publisherId)
            require(datasets[it.id]?.publisherId in setOf(null, it.publisherId)) { "Dataset '${it.id}' cannot change publisher" }
        }
        entries.distributions.forEach {
            newDatasets.require("dataset", it.datasetId)
            require(distributions[it.id]?.datasetId in setOf(null, it.datasetId)) { "Distribution '${it.id}' cannot change dataset" }
        }
        entries.indicators.forEach { indicator ->
            newSources.require("source", indicator.producerId)
            require(indicators[indicator.id]?.producerId in setOf(null, indicator.producerId)) {
                "Indicator '${indicator.id}' cannot change producer"
            }
            indicator.methodologyIds.forEach { newMethodologies.require("methodology", it) }
        }
        entries.series.forEach { new ->
            newIndicators.require("indicator", new.indicatorId)
            newDatasets.require("dataset", new.datasetId)
            series[new.id]?.let { requireSameSeries(it, new) }
        }

        sources.putAll(newSources)
        datasets.putAll(newDatasets)
        distributions.putAll(newDistributions)
        methodologies.putAll(newMethodologies)
        indicators.putAll(newIndicators)
        series.putAll(newSeries)
    }

    override suspend fun sources() = lock.withLock { sources.values.toList() }

    override suspend fun datasets(publisherId: String?) = lock.withLock {
        requireReadable(publisherId)
        datasets.values.filter { publisherId == null || it.publisherId == publisherId }
    }

    override suspend fun indicators(search: String?, limit: Int, offset: Int) = lock.withLock {
        requireReadable(search)
        indicators.values
            .filter { indicator ->
                search == null || listOfNotNull(indicator.code, indicator.name, indicator.description)
                    .any { it.contains(search, ignoreCase = true) }
            }
            .drop(offset)
            .take(limit)
    }

    override suspend fun series(filter: SeriesFilter, limit: Int, offset: Int) =
        lock.withLock { matching(filter).drop(offset).take(limit) }

    private fun matching(filter: SeriesFilter) = series.values.filter { series ->
        (filter.indicatorId == null || series.indicatorId == filter.indicatorId) &&
            (filter.datasetId == null || series.datasetId == filter.datasetId) &&
            (filter.frequency == null || series.frequency == filter.frequency) &&
            filter.dimensions.all { wanted ->
                series.dimensions.any {
                    it.dimension == wanted.dimension && it.code == wanted.code && (wanted.scheme == null || it.scheme == wanted.scheme)
                }
            }
    }

    override suspend fun searchSeries(text: String, filter: SeriesFilter, limit: Int, offset: Int) = lock.withLock {
        val terms = searchTerms(text)
        val found = matching(filter)
        if (terms.isEmpty()) return@withLock found.map { it.id }.page(limit, offset)
        found.mapNotNull {
            val indicator = indicators.getValue(it.indicatorId)
            val dataset = datasets.getValue(it.datasetId)
            rank(terms, it, indicator, sources.getValue(indicator.producerId), dataset, sources.getValue(dataset.publisherId))
        }.sorted().map { it.id }.page(limit, offset)
    }

    override suspend fun searchIndicators(text: String?, limit: Int, offset: Int) = lock.withLock {
        val terms = searchTerms(text)
        if (terms.isEmpty()) return@withLock indicators.keys.toList().page(limit, offset)
        indicators.values.mapNotNull { rank(terms, it, sources.getValue(it.producerId)) }.sorted().map { it.id }.page(limit, offset)
    }

    override suspend fun dimensions(filter: SeriesFilter) = lock.withLock {
        matching(filter).flatMap { series -> series.dimensions.map { it to series.id } }
            .groupBy { (it, _) -> it.dimension to it.scheme }
            .map { (key, uses) ->
                DimensionFacet(key.first, key.second, uses.distinctBy { it.first.code }.size, uses.distinctBy { it.second }.size)
            }
            .sortedWith(compareBy({ -it.seriesCount }, { it.dimension }, { it.scheme }))
    }

    override suspend fun dimensionValues(dimension: String, scheme: String?, filter: SeriesFilter, search: String?, limit: Int, offset: Int) = lock.withLock {
        requireReadable(dimension, scheme)
        val words = searchWords(search)
        matching(filter).flatMap { series -> series.dimensions.map { it to series.id } }
            .filter { (it, _) -> it.dimension == dimension && (scheme == null || it.scheme == scheme) }
            .groupBy { (it, _) -> it.scheme to it.code }
            .map { (key, uses) ->
                val labels = uses.groupingBy { it.first.label }.eachCount()
                val label = labels.keys.minWith(compareBy({ -labels.getValue(it) }, { it }))
                DimensionValue(dimension, key.first, key.second, label, uses.distinctBy { it.second }.size)
            }
            .filter { value -> words.all { it in folded(value.label) || it in folded(value.code) } }
            .sortedWith(compareBy({ -it.seriesCount }, { it.scheme }, { it.code }))
            .page(limit, offset)
    }

    override suspend fun sourcesById(ids: Set<String>) = lock.withLock { sources.filterKeys(ids::contains) }

    override suspend fun datasetsById(ids: Set<String>) = lock.withLock { datasets.filterKeys(ids::contains) }

    override suspend fun distributionsById(ids: Set<String>) = lock.withLock { distributions.filterKeys(ids::contains) }

    override suspend fun indicatorsById(ids: Set<String>) = lock.withLock { indicators.filterKeys(ids::contains) }

    override suspend fun methodologiesById(ids: Set<String>) = lock.withLock { methodologies.filterKeys(ids::contains) }

    override suspend fun seriesById(ids: Set<String>) = lock.withLock { series.filterKeys(ids::contains) }

    override suspend fun retrievalsById(ids: Set<String>) =
        lock.withLock { retrievals.filterKeys(ids::contains).mapValues { it.value.first } }

    override suspend fun acquisitionsOf(retrievalIds: Set<String>) = lock.withLock {
        acquisitions.filterKeys(retrievalIds::contains).mapValues { (_, it) ->
            ArtifactAcquisition(it.actor, it.acquiredAt, it.sourcePage, it.originUrl, it.fileName, it.note)
        }
    }

    // Log

    override suspend fun head(datasetId: String): Long = lock.withLock { headNow(datasetId) }

    private fun headNow(datasetId: String) =
        commits.lastOrNull { it.second.datasetId == datasetId }?.first?.sequence ?: 0

    override suspend fun commit(batch: PublicationBatch, basedOn: Long, now: Instant): CommitResult =
        lock.withLock { commitNow(batch, basedOn, now) }

    private fun commitNow(batch: PublicationBatch, basedOn: Long, now: Instant): CommitResult {
        commits.find { it.second.id == batch.id }?.let { return CommitResult.AlreadyCommitted(it.first) }
        val head = headNow(batch.datasetId)
        if (head != basedOn) return CommitResult.Stale(head)

        batch.validate(
            BatchContext(
                datasets.require("dataset", batch.datasetId), series, methodologies.keys,
                retrievals.mapValues { it.value.first }, revisions.mapValues { it.value.revision }, institutions,
            ),
        )
        batch.revisions.forEach { (_, new) ->
            val existing = periods[new.seriesId]?.keys?.find { it.start == new.period.start && it.startAt == new.period.startAt }
            require(existing == null || existing == new.period) { "${new.seriesId} has different periods with the same start" }
        }
        batch.retractions.forEach { require(it.revisionId !in retractions) { "Revision '${it.revisionId}' is already retracted" } }
        batch.groupId?.let { id -> require(groups.any { it.id == id }) { "Unknown retrieval group '$id'" } }
        batch.cursors.keys.forEach { distributions.require("distribution", it) }

        // Nothing below can fail, so the batch is applied as a whole.
        val previous = commits.lastOrNull()?.first
        val commit = Commit(
            batch.id, (previous?.sequence ?: 0) + 1, nextRecordedAt(previous?.recordedAt, now),
            batch.interpreter, batch.executionId,
        )
        batch.revisions.forEach { (id, revision) ->
            val entry = RevisionEntry(id, revision, commit)
            revisions[id] = entry
            periods.getOrPut(revision.seriesId) { TreeMap() }.getOrPut(revision.period) { mutableListOf() } += entry
        }
        batch.evidence.forEach { evidence.getOrPut(it.revisionId) { mutableListOf() } += EvidenceEntry(it.revisionId, it.evidence, commit) }
        batch.retractions.forEach { retractions[it.revisionId] = RetractionEntry(it.revisionId, it.reason, commit) }
        batch.institutions.forEach { institutions[it.id] = it }
        commits += commit to batch
        return CommitResult.Committed(commit)
    }

    override suspend fun logs(seriesId: String, from: LocalDate?, to: LocalDate?) = lock.withLock { logsNow(seriesId, from, to) }

    private fun logsNow(seriesId: String, from: LocalDate?, to: LocalDate?): Map<ReferencePeriod, ObservationLog> {
        val datasetId = series[seriesId]?.datasetId
        val checks = commits.flatMap { (commit, batch) -> batch.checks.filter { it.seriesId == seriesId }.map { CheckEntry(it, commit) } }
        val meanings = commits.mapNotNull { (commit, batch) ->
            batch.modificationDateMeaning?.takeIf { batch.datasetId == datasetId }
                ?.let { DatasetInterpretationEntry(batch.datasetId, it, commit) }
        }
        return periods[seriesId].orEmpty()
            .filterKeys { (from == null || it.start >= from) && (to == null || it.start <= to) }
            .mapValues { (period, entries) ->
                ObservationLog(
                    entries.toList(),
                    entries.flatMap { evidence[it.id].orEmpty() },
                    entries.mapNotNull { retractions[it.id] },
                    checks.filter { it.check.covers(period) },
                    meanings,
                )
            }
    }

    override suspend fun observations(query: ObservationQuery): ObservationPage = lock.withLock {
        val logs = logsNow(query.seriesId, query.from, query.to).values.let { if (query.latest) it.reversed() else it }
        val matches = logs.asSequence().mapNotNull { it.observation(query.asOf, query.recordedBy, ::retrieval) }.take(query.limit + 1).toList()
        val kept = matches.take(query.limit).let { if (query.latest) it.reversed() else it }
        val snapshot = commits.map { it.first.recordedAt }.lastOrNull { query.recordedBy == null || it <= query.recordedBy!! }
        ObservationPage(kept, truncated = matches.size > query.limit, snapshot)
    }

    override suspend fun observation(
        seriesId: String,
        periodStart: LocalDate,
        startAt: Instant?,
        asOf: LocalDate?,
        recordedBy: Instant?,
    ): Observation? = lock.withLock {
        requireReadableTimes(listOf(periodStart, asOf), listOf(startAt, recordedBy))
        logsNow(seriesId, periodStart, periodStart).entries.find { it.key.startAt == startAt }
            ?.value?.observation(asOf, recordedBy, ::retrieval)
    }

    override suspend fun latest(seriesIds: Set<String>, asOf: LocalDate?, recordedBy: Instant?) = lock.withLock {
        requireReadableTimes(listOf(asOf), listOf(recordedBy))
        seriesIds.mapNotNull { id ->
            logsNow(id, null, null).values.reversed().asSequence()
                .mapNotNull { it.observation(asOf, recordedBy, ::retrieval) }.firstOrNull { it.holdsValue }?.let { id to it }
        }.toMap()
    }

    override suspend fun coverage(seriesIds: Set<String>) = lock.withLock {
        seriesIds.filter(series::containsKey).associateWith { id ->
            val observations = logsNow(id, null, null).values.mapNotNull { it.observation(retrieval = ::retrieval) }
            coverageOf(observations, commits.flatMap { it.second.checks }.filter { it.seriesId == id })
        }
    }

    override suspend fun findingsAbout(seriesId: String, periodStart: LocalDate?, limit: Int) = lock.withLock {
        requireReadableTimes(listOf(periodStart))
        commits.flatMap { (commit, batch) -> batch.findings.map { Noted(it, commit) } }
            .filter { (it, _) -> it.seriesId == seriesId && (periodStart == null || it.periodStart == periodStart) }.reversed().take(limit)
    }

    override suspend fun quarantinedOf(seriesId: String, periodStart: LocalDate?, limit: Int) = lock.withLock {
        requireReadableTimes(listOf(periodStart))
        commits.flatMap { (commit, batch) -> batch.quarantine.map { Noted(it, commit) } }
            .filter { (it, _) -> it.seriesId == seriesId && (periodStart == null || it.periodStart == periodStart) }.reversed().take(limit)
    }

    override suspend fun recordingSpan() =
        lock.withLock { if (commits.isEmpty()) null else RecordingSpan(commits.first().first.recordedAt, commits.last().first.recordedAt) }

    private fun retrieval(id: String) = retrievals.require("retrieval", id).first

    // Institutions

    private fun statements(): List<Noted<InstitutionStatement>> = commits.flatMap { (commit, batch) -> batch.statements.map { Noted(it, commit) } }

    /** What each register last said about each institution for each period. */
    private fun latestStatements() = statements().associateBy { (it, _) -> Triple(it.register, it.institutionId, it.period.start) }.values.filter { it.item.listed }

    private fun named(institution: Institution) =
        NamedInstitution(institution, statements().filter { it.item.institutionId == institution.id && it.item.listed }.reversed().maxByOrNull { it.item.period.start }?.item?.name)

    override suspend fun institutionsById(ids: Set<String>) = lock.withLock { institutions.filterKeys(ids::contains).mapValues { named(it.value) } }

    override suspend fun institutions(search: String?, filter: InstitutionFilter, limit: Int, offset: Int) = lock.withLock {
        val words = searchWords(search)
        val names = statements().groupBy({ it.item.institutionId }, { folded(it.item.name.orEmpty()) })
        val members = filter.memberOf?.let { group -> latestStatements().filter { it.item.period.start == filter.periodStart && group in it.item.groupIds }.map { it.item.institutionId }.toSet() }
        institutions.values.filter { found ->
            (filter.kind == null || found.kind == filter.kind) && (members == null || found.id in members) &&
                words.all { word -> word in folded(found.code) || names[found.id].orEmpty().any { word in it } }
        }.map(::named).page(limit, offset)
    }

    override suspend fun register(register: String, periodStart: LocalDate) = lock.withLock {
        latestStatements().filter { it.item.register == register && it.item.period.start == periodStart }.sortedBy { it.item.institutionId }
    }

    override suspend fun statementsAbout(institutionId: String, limit: Int) = lock.withLock {
        statements().filter { it.item.institutionId == institutionId }.reversed().sortedByDescending { it.item.period.start }.take(limit)
    }

    override suspend fun registerPeriods(register: String) =
        lock.withLock { statements().filter { it.item.register == register }.map { it.item.period.start }.distinct().sorted() }

    // Retrieval, synchronization and quality

    override suspend fun record(retrieval: Retrieval, requestKey: String) = lock.withLock { recordNow(retrieval, requestKey) }

    private fun recordNow(retrieval: Retrieval, requestKey: String) {
        require(distributions.require("distribution", retrieval.distributionId).datasetId == retrieval.datasetId) {
            "Retrieval '${retrieval.id}' names a distribution of another dataset"
        }
        require(retrieval.id !in retrievals) { "Duplicate retrieval ID '${retrieval.id}'" }
        retrievals[retrieval.id] = retrieval to requestKey
    }

    override suspend fun record(retrieval: Retrieval, requestKey: String, acquisition: Acquisition) = lock.withLock {
        checkAcquisition(retrieval, acquisition)
        recordNow(retrieval, requestKey)
        acquisitions[retrieval.id] = acquisition
    }

    override suspend fun acquired(datasetId: String) = lock.withLock {
        val claimed = groups.flatMapTo(mutableSetOf()) { it.retrievalIds }
        acquisitions.values.map { Acquired(retrieval(it.retrievalId), it, it.retrievalId in claimed) }
            .filter { it.retrieval.datasetId == datasetId }.sortedBy { it.retrieval.retrievedAt }
    }

    override suspend fun unclaimed(requestKeys: Set<String>, since: Instant) = lock.withLock {
        val claimed = groups.flatMapTo(mutableSetOf()) { it.retrievalIds }
        retrievals.values.filter { (it, key) -> key in requestKeys && it.retrievedAt >= since && it.id !in claimed }
            .sortedBy { it.first.retrievedAt }.associate { (it, key) -> key to it }
    }

    override suspend fun close(group: RetrievalGroup): Unit = lock.withLock {
        require(groups.none { it.id == group.id }) { "Duplicate group ID '${group.id}'" }
        group.retrievalIds.forEach { retrievals.require("retrieval", it) }
        groups += group
    }

    override suspend fun groups(datasetId: String) =
        lock.withLock { groups.filter { it.datasetId == datasetId }.sortedBy { it.capturedAt } }

    override suspend fun uninterpretedGroups(datasetId: String) = lock.withLock {
        val done = commits.mapNotNullTo(mutableSetOf()) { it.second.groupId }
        groups.filter { it.datasetId == datasetId && it.id !in done }.sortedBy { it.capturedAt }
    }

    override suspend fun record(attempt: Attempt): Unit = lock.withLock { attempts += attempt }

    override suspend fun attempts(datasetId: String) = lock.withLock { attempts.filter { it.datasetId == datasetId } }

    override suspend fun checks(seriesId: String) =
        lock.withLock { commits.flatMap { it.second.checks }.filter { it.seriesId == seriesId } }

    override suspend fun notices(seriesId: String): List<PublicationNotice> =
        lock.withLock { commits.flatMap { it.second.notices }.filter { it.seriesId == seriesId } }

    override suspend fun cursor(distributionId: String) =
        lock.withLock { commits.mapNotNull { it.second.cursors[distributionId] }.lastOrNull() }

    override suspend fun open(execution: Execution): Unit = lock.withLock {
        require(execution.id !in executions) { "Duplicate execution ID '${execution.id}'" }
        executions[execution.id] = execution
    }

    override suspend fun finish(execution: Execution): Unit = lock.withLock {
        require(executions.require("execution", execution.id).finishedAt == null) { "Execution '${execution.id}' already finished" }
        executions[execution.id] = execution
    }

    override suspend fun executions(limit: Int) = lock.withLock { executions.values.sortedByDescending { it.startedAt }.take(limit) }

    override suspend fun findings(datasetId: String) = lock.withLock {
        commits.flatMap { (commit, batch) -> batch.findings.filter { it.datasetId == datasetId }.map { Recorded(it, commit) } }
    }

    override suspend fun quarantine(datasetId: String) = lock.withLock {
        commits.flatMap { (commit, batch) -> batch.quarantine.filter { it.datasetId == datasetId }.map { Recorded(it, commit) } }
    }
}

private fun <T> List<T>.page(limit: Int, offset: Int) = Page(size, drop(offset).take(limit))

private fun <T> Map<String, T>.require(kind: String, id: String): T =
    requireNotNull(this[id]) { "Unknown $kind '$id'" }
