package observatorio.knowledge

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset.UTC

/** Text that a reader is asked for. PostgreSQL has no text with a NUL character. */
fun requireReadable(vararg text: String?) =
    require(text.none { it != null && '\u0000' in it }) { "Text must not contain the NUL character" }

private val READABLE = LocalDate.of(1, 1, 1)..LocalDate.of(9999, 12, 31)

/** Times that a reader is asked for. Every store can hold these, and add a day to them. */
fun requireReadableTimes(dates: List<LocalDate?>, instants: List<Instant?> = emptyList()) {
    dates.filterNotNull().forEach { require(it in READABLE) { "Date $it is outside ${READABLE.start} to ${READABLE.endInclusive}" } }
    instants.filterNotNull().forEach {
        require(it >= READABLE.start.atStartOfDay(UTC).toInstant() && it < READABLE.endInclusive.plusDays(1).atStartOfDay(UTC).toInstant()) {
            "Time $it is outside ${READABLE.start} to ${READABLE.endInclusive}"
        }
    }
}

data class DimensionFilter(val dimension: String, val code: String, val scheme: String? = null) {
    init {
        requireReadable(dimension, code, scheme)
    }
}

private const val MAX_DIMENSIONS = 10

data class SeriesFilter(
    val indicatorId: String? = null,
    val datasetId: String? = null,
    val frequency: Frequency? = null,
    val dimensions: List<DimensionFilter> = emptyList(),
) {
    init {
        requireReadable(indicatorId, datasetId)
        require(dimensions.size <= MAX_DIMENSIONS) { "A filter must have at most $MAX_DIMENSIONS dimensions" }
    }
}

/** Part of a longer list. [total] counts all of it. */
data class Page<T>(val total: Int, val items: List<T>)

/** One dimension with one code list, and how much a set of series uses it. */
data class DimensionFacet(val dimension: String, val scheme: String, val valueCount: Int, val seriesCount: Int)

/** One value of a dimension. [label] is the most used one, if series label the same code differently. */
data class DimensionValue(val dimension: String, val scheme: String, val code: String, val label: String, val seriesCount: Int)

/** How an artifact that no connector requested came to be here. */
data class ArtifactAcquisition(
    val actor: String,
    val acquiredAt: Instant,
    val sourcePage: String? = null,
    val originUrl: String? = null,
    val fileName: String? = null,
    val note: String? = null,
)

/** Reads descriptive data. Lists are ordered by ID; `ById` results omit unknown IDs. */
interface CatalogReader {
    suspend fun sources(): List<Source>

    suspend fun datasets(publisherId: String? = null): List<Dataset>

    suspend fun indicators(search: String? = null, limit: Int, offset: Int = 0): List<Indicator>

    suspend fun series(filter: SeriesFilter = SeriesFilter(), limit: Int, offset: Int = 0): List<Series>

    /** IDs of the series that [rank] accepts for the [searchTerms] of [text], best first. By ID if there are no words. */
    suspend fun searchSeries(text: String, filter: SeriesFilter = SeriesFilter(), limit: Int, offset: Int = 0): Page<String>

    /** IDs of the indicators that [rank] accepts for the [searchTerms] of [text], best first. By ID if there are no words. */
    suspend fun searchIndicators(text: String?, limit: Int, offset: Int = 0): Page<String>

    /** The dimensions of the series matching [filter], those of most series first, then by dimension and scheme. */
    suspend fun dimensions(filter: SeriesFilter = SeriesFilter()): List<DimensionFacet>

    /**
     * The values of [dimension] among series matching [filter], those of most series first, then by scheme and code.
     *
     * Each has every one of the [searchWords] of [search] in its label or code.
     */
    suspend fun dimensionValues(
        dimension: String,
        scheme: String? = null,
        filter: SeriesFilter = SeriesFilter(),
        search: String? = null,
        limit: Int,
        offset: Int = 0,
    ): Page<DimensionValue>

    suspend fun sourcesById(ids: Set<String>): Map<String, Source>

    suspend fun distributionsById(ids: Set<String>): Map<String, Distribution>

    suspend fun datasetsById(ids: Set<String>): Map<String, Dataset>

    suspend fun indicatorsById(ids: Set<String>): Map<String, Indicator>

    suspend fun methodologiesById(ids: Set<String>): Map<String, Methodology>

    suspend fun seriesById(ids: Set<String>): Map<String, Series>

    suspend fun retrievalsById(ids: Set<String>): Map<String, Retrieval>

    /** By retrieval ID. Omits artifacts that a connector requested. */
    suspend fun acquisitionsOf(retrievalIds: Set<String>): Map<String, ArtifactAcquisition>
}

/**
 * Selects periods that start within [from]..[to], both inclusive, as known at the close of [asOf].
 *
 * [recordedBy] additionally limits the answer to what this system had recorded by that instant. If more than
 * [limit] match, the earliest are given, or the latest if [latest].
 */
data class ObservationQuery(
    val seriesId: String,
    val from: LocalDate? = null,
    val to: LocalDate? = null,
    val asOf: LocalDate? = null,
    val limit: Int,
    val recordedBy: Instant? = null,
    val latest: Boolean = false,
) {
    init {
        require(limit > 0) { "limit must be positive" }
        requireReadableTimes(listOf(from, to, asOf), listOf(recordedBy))
    }
}

/**
 * The matching observations. [truncated] is true exactly when [ObservationQuery.limit] left some out.
 *
 * [recordedBy] is when the last commit this answer could see was made, or null if there was none.
 * Asking again with it gives the same answer for good.
 */
data class ObservationPage(
    val observations: List<Observation>,
    val truncated: Boolean,
    val recordedBy: Instant? = null,
) {
    init {
        require(observations.zipWithNext().all { (a, b) -> a.period < b.period }) {
            "Observations must have distinct periods in ascending order"
        }
    }
}

/** Something noticed about the data, with the commit that recorded it. */
data class Noted<T>(val item: T, val commit: Commit)

/** When the first and the last commit were made. */
data class RecordingSpan(val first: Instant, val last: Instant)

/** Reads values. Implementations must answer as [ObservationLog.observation] does. */
interface ObservationReader {
    suspend fun observations(query: ObservationQuery): ObservationPage

    suspend fun observation(
        seriesId: String,
        periodStart: LocalDate,
        startAt: Instant? = null,
        asOf: LocalDate? = null,
        recordedBy: Instant? = null,
    ): Observation?

    /** By series, its latest observation that [holds a value][Observation.holdsValue]. Omits series without one. */
    suspend fun latest(seriesIds: Set<String>, asOf: LocalDate? = null, recordedBy: Instant? = null): Map<String, Observation>

    /** By series, what [coverageOf] says of everything recorded so far. Omits unknown series. */
    suspend fun coverage(seriesIds: Set<String>): Map<String, SeriesCoverage>

    /** Newest first. */
    suspend fun findingsAbout(seriesId: String, periodStart: LocalDate? = null, limit: Int): List<Noted<Finding>>

    /** Newest first. */
    suspend fun quarantinedOf(seriesId: String, periodStart: LocalDate? = null, limit: Int): List<Noted<QuarantinedRecord>>

    /** Null if nothing was recorded. */
    suspend fun recordingSpan(): RecordingSpan?
}
