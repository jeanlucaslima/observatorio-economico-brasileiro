package observatorio.knowledge

import java.time.Instant
import java.time.LocalDate

data class DimensionFilter(val dimension: String, val code: String, val scheme: String? = null)

data class SeriesFilter(
    val indicatorId: String? = null,
    val datasetId: String? = null,
    val frequency: Frequency? = null,
    val dimensions: List<DimensionFilter> = emptyList(),
)

/** Reads descriptive data. Lists are ordered by ID; `ById` results omit unknown IDs. */
interface CatalogReader {
    suspend fun sources(): List<Source>

    suspend fun datasets(publisherId: String? = null): List<Dataset>

    suspend fun indicators(search: String? = null, limit: Int): List<Indicator>

    suspend fun series(filter: SeriesFilter = SeriesFilter(), limit: Int): List<Series>

    suspend fun sourcesById(ids: Set<String>): Map<String, Source>

    suspend fun distributionsById(ids: Set<String>): Map<String, Distribution>

    suspend fun datasetsById(ids: Set<String>): Map<String, Dataset>

    suspend fun indicatorsById(ids: Set<String>): Map<String, Indicator>

    suspend fun methodologiesById(ids: Set<String>): Map<String, Methodology>

    suspend fun seriesById(ids: Set<String>): Map<String, Series>

    suspend fun retrievalsById(ids: Set<String>): Map<String, Retrieval>
}

/**
 * Selects periods that start within [from]..[to], both inclusive, as known at the close of [asOf].
 *
 * [recordedBy] additionally limits the answer to what this system had recorded by that instant.
 */
data class ObservationQuery(
    val seriesId: String,
    val from: LocalDate? = null,
    val to: LocalDate? = null,
    val asOf: LocalDate? = null,
    val limit: Int,
    val recordedBy: Instant? = null,
) {
    init {
        require(limit > 0) { "limit must be positive" }
    }
}

/**
 * The earliest matching observations. [truncated] is true exactly when later matches were left out.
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
}
