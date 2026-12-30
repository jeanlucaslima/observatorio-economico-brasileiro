package observatorio

import java.time.Instant
import java.time.InstantSource
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import observatorio.connectors.Portfolio
import observatorio.ingestion.IngestionStore
import observatorio.ingestion.assess
import observatorio.knowledge.Freshness
import observatorio.knowledge.FreshnessReader
import observatorio.knowledge.FreshnessReport
import observatorio.knowledge.PeriodStatus
import observatorio.knowledge.SeriesAssessment
import observatorio.source.DatasetDescriptor
import observatorio.source.SeriesDescriptor

/**
 * Judges series by the same rules as the `report` command, from the log and the calendars in [portfolio].
 *
 * Only reads. The portfolio's addresses are never used, so its defaults will do.
 */
class SeriesFreshness(
    private val store: IngestionStore,
    portfolio: Portfolio = Portfolio(),
    private val clock: InstantSource = InstantSource.system(),
) : FreshnessReader {
    private val described: Map<String, List<Pair<DatasetDescriptor, SeriesDescriptor>>> =
        portfolio.services.flatMap { it.datasets }.flatMap { dataset -> dataset.series.map { dataset to it } }.groupBy { it.second.seriesId }

    override suspend fun freshness(seriesIds: Set<String>): Map<String, FreshnessReport> {
        val now = clock.instant()
        return seriesIds.chunked(AT_ONCE).flatMap { ids ->
            coroutineScope { ids.map { async { it to judge(it, now) } }.awaitAll() }
        }.toMap()
    }

    private suspend fun judge(seriesId: String, now: Instant): FreshnessReport {
        fun unknown(reason: String) = FreshnessReport(Freshness.FRESHNESS_UNKNOWN, reason, now)
        val found = described[seriesId] ?: return unknown("No service of this system ingests this series, so no calendar is known for it")
        val (dataset, series) = found.singleOrNull()
            ?: return unknown("The series is read from ${found.size} distributions, and nothing says which one to judge it by")
        return store.assess(dataset, series, now).let { FreshnessReport(it.freshness, it.reason(), now, it.nextExpectedAt) }
    }

    private companion object {
        /** Each assessment opens database connections of its own. */
        const val AT_ONCE = 4
    }
}

/** What [SeriesAssessment.freshness] rests on. */
internal fun SeriesAssessment.reason(): String {
    val waiting = periods.takeLastWhile { it.status !in SETTLED }
    fun waiting(vararg status: PeriodStatus) = waiting.filter { it.status in status }.map { it.period.start }
    fun List<*>.from() = if (size == 1) "the period starting ${first()}" else "$size periods, the first starting ${first()}"
    return when (freshness) {
        Freshness.UP_TO_DATE -> "We hold the latest period whose publication was due"
        Freshness.NOT_YET_DUE -> "We hold nothing, and no publication was due"
        Freshness.UPSTREAM_DELAYED ->
            "We looked after the expected time, and the source did not have ${waiting(PeriodStatus.DELAYED).from()}"
        Freshness.SYNC_REQUIRED -> {
            val unseen = with(PeriodStatus.UNCHECKED, PeriodStatus.ANNOUNCED).map { it.start }
            listOfNotNull(
                unseen.takeIf { it.isNotEmpty() }?.let { "The source may have published ${it.from()}, which we have not fetched since" },
                revisit.takeIf { it.isNotEmpty() }?.map { it.start }?.let { "It is time to look for revisions of ${it.from()}" },
            ).joinToString(". ")
        }
        Freshness.SYNC_FAILED -> waiting(PeriodStatus.QUARANTINED).takeIf { it.isNotEmpty() }
            ?.let { "Validation rejected what we retrieved for ${it.from()}" }
            ?: "The latest attempt to fetch it failed, while something is outstanding"
        Freshness.FRESHNESS_UNKNOWN -> waiting(PeriodStatus.UNKNOWN).takeIf { it.isNotEmpty() }
            ?.let { "Nothing says whether or when the source publishes ${it.from()}" }
            ?: "It is not known which periods the source should cover, so nothing says whether a newer one should exist"
    }
}

private val SETTLED = setOf(PeriodStatus.RECORDED, PeriodStatus.UNAVAILABLE, PeriodStatus.SUPPRESSED)
