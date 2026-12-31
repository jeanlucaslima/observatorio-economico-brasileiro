package observatorio

import java.time.InstantSource
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import observatorio.connectors.Portfolio
import observatorio.ingestion.IngestionStore
import observatorio.ingestion.assess
import observatorio.knowledge.Dimension
import observatorio.knowledge.Finding
import observatorio.knowledge.Freshness
import observatorio.knowledge.FreshnessReader
import observatorio.knowledge.FreshnessReport
import observatorio.knowledge.PeriodAssessment
import observatorio.knowledge.PeriodStatus
import observatorio.knowledge.ReferencePeriod
import observatorio.knowledge.SeriesAssessment
import observatorio.knowledge.knowledgeDate
import observatorio.source.DatasetDescriptor
import observatorio.source.HistoricalCoverage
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

    private val catalog = portfolio.series.associateBy { it.id }

    override suspend fun freshness(seriesIds: Set<String>): Map<String, FreshnessReport> =
        seriesIds.chunked(AT_ONCE).flatMap { ids ->
            coroutineScope { ids.map { async { it to judge(it) } }.awaitAll() }
        }.toMap()

    private suspend fun judge(seriesId: String): FreshnessReport {
        fun unknown(reason: String) = FreshnessReport(Freshness.FRESHNESS_UNKNOWN, reason, clock.instant())
        val found = described[seriesId] ?: return unknown("No service of this system ingests this series, so no calendar is known for it")
        val (dataset, series) = found.singleOrNull()
            ?: return unknown("The series is read from ${found.size} distributions, and nothing says which one to judge it by")
        // The facts are read one after another. A commit in between could make a value look absent that has just arrived.
        repeat(ATTEMPTS) {
            val head = store.head(dataset.dataset.id)
            val assessment = store.assess(dataset, series, clock.instant())
            val noted = if (assessment.freshness == Freshness.SYNC_REQUIRED) notedAbout(assessment, dataset.dataset.id) else emptyList()
            if (store.head(dataset.dataset.id) == head) {
                return assessment.run { FreshnessReport(freshness, reason(series.coverage, noted), assessedAt, nextExpectedAt) }
            }
        }
        return unknown("New data of its dataset kept being recorded while it was judged. Ask again later")
    }

    /**
     * What was noted about the periods no check covers, oldest first.
     *
     * If a source had nothing at all for a place, the finding names no series. It counts if it names the place's code.
     */
    private suspend fun notedAbout(assessment: SeriesAssessment, datasetId: String): List<Finding> {
        val periods = assessment.unseen().mapTo(mutableSetOf()) { it.period.start }
        if (periods.isEmpty()) return emptyList()
        val places = catalog[assessment.seriesId]?.dimensions.orEmpty().filter { it.dimension == Dimension.GEOGRAPHY }.map { "(${it.code})" }
        return store.findings(datasetId).map { it.item }.filter { finding ->
            finding.periodStart in periods &&
                (finding.seriesId == assessment.seriesId || finding.seriesId == null && places.any { it in finding.message })
        }.sortedBy { it.periodStart }
    }

    private companion object {
        /** Each assessment opens database connections of its own. */
        const val AT_ONCE = 4
        const val ATTEMPTS = 3
    }
}

/** Periods that may have been published, with no completed check since that covers them. */
private fun SeriesAssessment.unseen() = periods.filter { it.status == PeriodStatus.UNCHECKED || it.status == PeriodStatus.ANNOUNCED }

/** What [SeriesAssessment.freshness] rests on. [noted] is about periods that no completed check covers. */
internal fun SeriesAssessment.reason(coverage: HistoricalCoverage, noted: List<Finding> = emptyList()): String {
    val waiting = periods.takeLastWhile { it.status !in SETTLED }
    fun waiting(vararg status: PeriodStatus) = waiting.filter { it.status in status }.from()
    val older = periods.dropLast(waiting.size)
    fun older(status: PeriodStatus) = older.filter { it.status == status }.from()
    val main = when (freshness) {
        Freshness.UP_TO_DATE -> listOfNotNull(
            "Nothing is overdue at the end of the series",
            waiting(PeriodStatus.AWAITED)?.let { "We looked for $it, which the source did not have yet and which is not late" },
        )
        Freshness.NOT_YET_DUE -> listOf("We hold nothing, and nothing is overdue")
        Freshness.UPSTREAM_DELAYED ->
            listOf("We looked after the expected time, and the source did not have ${waiting(PeriodStatus.DELAYED)}")
        Freshness.SYNC_REQUIRED -> unseenReasons(coverage, noted) +
            listOfNotNull(revisit.from()?.let { "It is time to look for revisions of $it" })
        Freshness.SYNC_FAILED -> listOf("The latest attempt to fetch it failed, while something is outstanding")
        Freshness.READING_REJECTED ->
            listOf("We did fetch it, and validation rejected what the source says about ${waiting(PeriodStatus.QUARANTINED)}")
        Freshness.FRESHNESS_UNKNOWN -> listOf(
            waiting(PeriodStatus.UNKNOWN)?.let { "Nothing says whether or when the source publishes $it" }
                ?: "It is not known which periods the source should cover, so nothing says whether a newer one should exist",
        )
    }
    val more = listOfNotNull(
        older(PeriodStatus.ABSENT)?.let { "Further back, when we looked, the source did not have $it" },
        older(PeriodStatus.QUARANTINED)?.let { "Further back, validation rejected what we retrieved for $it" },
        coverage.through?.takeIf { it < assessedAt.knowledgeDate() }?.let { "By our description, the series ended on $it" },
    )
    return (main + more).joinToString(". ")
}

private fun SeriesAssessment.unseenReasons(coverage: HistoricalCoverage, noted: List<Finding>): List<String> {
    val unchecked = unseen().filter { it.status == PeriodStatus.UNCHECKED }
    val firstHeld = periods.firstOrNull { it.status in SETTLED || it.status == PeriodStatus.ANTICIPATED }?.period?.start
    val (never, early) = unchecked.partition { it.lastCheckedAt == null }
    return listOfNotNull(
        never.from()?.let { "No completed check covers $it" },
        early.from()?.let { "The last completed check came before the end of the expected publication time of $it" },
        unseen().filter { it.status == PeriodStatus.ANNOUNCED }.from()?.let { "The source says it published $it, which we do not hold" },
        firstHeld?.takeIf { first -> never.any { it.period.start < first } }
            ?.let { "We expected the series to begin on ${coverage.from}, but the first period we hold starts on $it" },
        noted.lastOrNull()?.let {
            val periods = noted.distinctBy(Finding::periodStart).size
            val which = if (periods == 1) "the period starting ${it.periodStart}" else "$periods of these periods, last for the one starting ${it.periodStart}"
            "We did look at $which, and noted: \"${it.message}\""
        },
    )
}

@JvmName("fromAssessed")
private fun List<PeriodAssessment>.from() = map { it.period }.from()

/** Null if there are none. */
private fun List<ReferencePeriod>.from(): String? = when (size) {
    0 -> null
    1 -> "the period starting ${first().start}"
    else -> "$size periods, the first starting ${first().start}"
}

private val SETTLED = setOf(PeriodStatus.RECORDED, PeriodStatus.UNAVAILABLE, PeriodStatus.SUPPRESSED)
