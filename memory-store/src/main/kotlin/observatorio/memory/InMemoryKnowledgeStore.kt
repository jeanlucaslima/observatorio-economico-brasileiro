package observatorio.memory

import java.time.Instant
import java.time.LocalDate
import java.util.SortedMap
import observatorio.knowledge.CatalogReader
import observatorio.knowledge.Commit
import observatorio.knowledge.Dataset
import observatorio.knowledge.Distribution
import observatorio.knowledge.Indicator
import observatorio.knowledge.Interpreter
import observatorio.knowledge.Methodology
import observatorio.knowledge.Observation
import observatorio.knowledge.ObservationLog
import observatorio.knowledge.ObservationPage
import observatorio.knowledge.ObservationQuery
import observatorio.knowledge.ObservationReader
import observatorio.knowledge.RecordedRevision
import observatorio.knowledge.ReferencePeriod
import observatorio.knowledge.Retrieval
import observatorio.knowledge.RevisionEntry
import observatorio.knowledge.Series
import observatorio.knowledge.SeriesFilter
import observatorio.knowledge.Source
import observatorio.knowledge.dateRevision
import observatorio.knowledge.observation
import observatorio.knowledge.revisionId

data class KnowledgeData(
    val sources: List<Source> = emptyList(),
    val datasets: List<Dataset> = emptyList(),
    val distributions: List<Distribution> = emptyList(),
    val indicators: List<Indicator> = emptyList(),
    val methodologies: List<Methodology> = emptyList(),
    val series: List<Series> = emptyList(),
    val retrievals: List<Retrieval> = emptyList(),
    val revisions: List<RecordedRevision> = emptyList(),
)

/** A read-only store over fixed data. Rejects dangling references and contradictory dates up front. */
class InMemoryKnowledgeStore(data: KnowledgeData) : CatalogReader, ObservationReader {
    private val sources = index("source", data.sources) { it.id }
    private val datasets = index("dataset", data.datasets) { it.id }
    private val distributions = index("distribution", data.distributions) { it.id }
    private val indicators = index("indicator", data.indicators) { it.id }
    private val methodologies = index("methodology", data.methodologies) { it.id }
    private val series = index("series", data.series) { it.id }
    private val retrievals = index("retrieval", data.retrievals) { it.id }
    private val seed = data.retrievals.maxOfOrNull { it.retrievedAt }
        ?.let { Commit("seed", 1, it, Interpreter("seed", "1")) }
    private val histories: Map<String, SortedMap<ReferencePeriod, ObservationLog>>

    init {
        datasets.values.forEach { sources.require("source", it.publisherId) }
        indicators.values.forEach { indicator ->
            sources.require("source", indicator.producerId)
            indicator.methodologyIds.forEach { methodologies.require("methodology", it) }
        }
        series.values.forEach {
            indicators.require("indicator", it.indicatorId)
            datasets.require("dataset", it.datasetId)
        }
        distributions.values.forEach { datasets.require("dataset", it.datasetId) }
        retrievals.values.forEach {
            require(distributions.require("distribution", it.distributionId).datasetId == it.datasetId) {
                "Retrieval '${it.id}' names a distribution of another dataset"
            }
        }

        histories = data.revisions.groupBy { it.seriesId }.mapValues { (seriesId, revisions) ->
            val datasetId = series.require("series", seriesId).datasetId
            revisions.map { entry(it, datasetId) }.groupBy { it.revision.period }
                .mapValues { ObservationLog(it.value) }.toSortedMap()
        }
        histories.forEach { (seriesId, history) ->
            val starts = history.keys.map { it.start to it.startAt }
            require(starts.size == starts.toSet().size) { "$seriesId has different periods with the same start" }
        }
    }

    private fun entry(revision: RecordedRevision, datasetId: String): RevisionEntry {
        revision.methodologyId?.let { methodologies.require("methodology", it) }
        dateRevision(revision, datasets.getValue(datasetId), retrieval = ::retrieval)
        return RevisionEntry(revisionId(seed!!.id, revision), revision, seed)
    }

    private fun retrieval(id: String) = retrievals.require("retrieval", id)

    override suspend fun sources() = sources.values.toList()

    override suspend fun datasets(publisherId: String?) =
        datasets.values.filter { publisherId == null || it.publisherId == publisherId }

    override suspend fun indicators(search: String?, limit: Int) = indicators.values
        .filter { indicator ->
            search == null || listOfNotNull(indicator.code, indicator.name, indicator.description)
                .any { it.contains(search, ignoreCase = true) }
        }
        .take(limit)

    override suspend fun series(filter: SeriesFilter, limit: Int) = series.values
        .filter { series ->
            (filter.indicatorId == null || series.indicatorId == filter.indicatorId) &&
                (filter.datasetId == null || series.datasetId == filter.datasetId) &&
                (filter.frequency == null || series.frequency == filter.frequency) &&
                filter.dimensions.all { wanted ->
                    series.dimensions.any {
                        it.dimension == wanted.dimension && it.code == wanted.code &&
                            (wanted.scheme == null || it.scheme == wanted.scheme)
                    }
                }
        }
        .take(limit)

    override suspend fun sourcesById(ids: Set<String>) = sources.filterKeys(ids::contains)

    override suspend fun datasetsById(ids: Set<String>) = datasets.filterKeys(ids::contains)

    override suspend fun distributionsById(ids: Set<String>) = distributions.filterKeys(ids::contains)

    override suspend fun indicatorsById(ids: Set<String>) = indicators.filterKeys(ids::contains)

    override suspend fun methodologiesById(ids: Set<String>) = methodologies.filterKeys(ids::contains)

    override suspend fun seriesById(ids: Set<String>) = series.filterKeys(ids::contains)

    override suspend fun retrievalsById(ids: Set<String>) = retrievals.filterKeys(ids::contains)

    override suspend fun observations(query: ObservationQuery): ObservationPage {
        val matches = histories[query.seriesId].orEmpty().asSequence()
            .filter { (period, _) ->
                (query.from == null || period.start >= query.from!!) && (query.to == null || period.start <= query.to!!)
            }
            .mapNotNull { (_, log) -> log.observation(query.asOf, query.recordedBy, ::retrieval) }
            .take(query.limit + 1)
            .toList()
        val snapshot = seed?.recordedAt?.takeIf { query.recordedBy == null || it <= query.recordedBy!! }
        return ObservationPage(matches.take(query.limit), truncated = matches.size > query.limit, snapshot)
    }

    override suspend fun observation(
        seriesId: String,
        periodStart: LocalDate,
        startAt: Instant?,
        asOf: LocalDate?,
        recordedBy: Instant?,
    ): Observation? = histories[seriesId].orEmpty().entries
        .find { (period, _) -> period.start == periodStart && period.startAt == startAt }
        ?.let { (_, log) -> log.observation(asOf, recordedBy, ::retrieval) }
}

private fun <T> index(kind: String, items: List<T>, id: (T) -> String): SortedMap<String, T> {
    val byId = items.associateBy(id).toSortedMap()
    require(byId.size == items.size) { "Duplicate $kind IDs" }
    return byId
}

private fun <T> Map<String, T>.require(kind: String, id: String): T =
    requireNotNull(this[id]) { "Unknown $kind '$id'" }
