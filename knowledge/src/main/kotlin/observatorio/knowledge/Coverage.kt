package observatorio.knowledge

import java.time.Instant
import java.time.LocalDate

/** What we can say about one period of a series right now. */
enum class PeriodStatus {
    /** We hold an observed or estimated value, even if several versions compete to be the current one. */
    RECORDED,

    /** We hold only a scheduled or forecast value, and nothing says it should have been confirmed. */
    ANTICIPATED,

    /** The source says explicitly that there is no value. */
    UNAVAILABLE,

    /** The source says explicitly that it withholds the value. */
    SUPPRESSED,

    /** No publication is expected yet. */
    NOT_YET_DUE,

    /** It may have been published by now, and no completed check since covers it. */
    UNCHECKED,

    /** The source says it published this, but we do not hold it. */
    ANNOUNCED,

    /** We looked, it was not there, and it is still within its expected time. */
    AWAITED,

    /** We looked after its expected time, and it was not there. */
    DELAYED,

    /** We looked, it was not there, and the source has moved on to later periods. */
    ABSENT,

    /** Retrieved, but rejected by validation, and we hold nothing else. */
    QUARANTINED,

    /** Nothing tells us whether or when to expect a value. */
    UNKNOWN,
}

/** How current a series is, relative to what its source is expected to publish. Most urgent first. */
enum class Freshness {
    /** The latest attempt to fetch something we need failed. */
    SYNC_FAILED,

    /** We did get an answer, and validation refused what it says about the end of the series. Asking again will not help by itself. */
    READING_REJECTED,

    /** Some of what may be available is covered by no completed check that is recent enough. We may have looked in vain. */
    SYNC_REQUIRED,

    /** We looked in time. The source is late. */
    UPSTREAM_DELAYED,

    /** Nothing tells us whether something newer should exist. */
    FRESHNESS_UNKNOWN,

    /** We hold nothing, and nothing is due. */
    NOT_YET_DUE,

    /** Nothing is overdue at the end of the series. There may be older [gaps][SeriesAssessment.gaps]. */
    UP_TO_DATE,
}

/** One period's status. [onCalendar] is false for a value outside the periods its series should have. */
data class PeriodAssessment(
    val period: ReferencePeriod,
    val status: PeriodStatus,
    val lastCheckedAt: Instant? = null,
    val onCalendar: Boolean = true,
)

/**
 * The state of one series on one distribution at one moment. Computed from the log, never stored.
 *
 * Freshness and completeness are separate: a series can be up to date and still have an old gap.
 */
data class SeriesAssessment(
    val seriesId: String,
    val distributionId: String,
    val assessedAt: Instant,
    /** Ascending. Periods that need no value are left out. */
    val periods: List<PeriodAssessment>,
    /** The most urgent of [conditions]. */
    val freshness: Freshness,
    val conditions: Set<Freshness>,
    /** Periods we hold whose value should be looked at again, because the source may have revised it. */
    val revisit: List<ReferencePeriod>,
    /** When the next publication may appear, if anything says so. */
    val nextExpectedAt: Instant?,
    /** False if the calendar cannot list every period that should exist. */
    val calendarIsComplete: Boolean,
) {
    fun with(vararg status: PeriodStatus): List<ReferencePeriod> = periods.filter { it.status in status }.map { it.period }

    /** Periods that should have a value by now, but have none. */
    val gaps: List<ReferencePeriod>
        get() = with(
            PeriodStatus.UNCHECKED, PeriodStatus.ANNOUNCED, PeriodStatus.DELAYED, PeriodStatus.ABSENT, PeriodStatus.QUARANTINED,
        )

    /** Null if we cannot tell, because it is not known which periods should exist. */
    val isComplete: Boolean?
        get() = when {
            gaps.isNotEmpty() -> false
            !calendarIsComplete || with(PeriodStatus.UNKNOWN).isNotEmpty() -> null
            else -> true
        }
}

/** What we hold for one series, with no judgement of what we should hold. */
data class SeriesCoverage(
    val firstPeriodStart: LocalDate? = null,
    val lastPeriod: ReferencePeriod? = null,
    /** Start of the latest period that [holds a value][Observation.holdsValue]. */
    val lastValuePeriodStart: LocalDate? = null,
    val periodCount: Int = 0,
    /** Periods we hold that have no value. */
    val missingCount: Int = 0,
    /** When a revision was last recorded. */
    val lastRecordedAt: Instant? = null,
    /** When we last compared the series with its source, whether or not anything had changed. */
    val lastCheckedAt: Instant? = null,
)

/** Sums up [observations], which must be everything known about one series, in order of period. */
fun coverageOf(observations: List<Observation>, checks: List<Check>) = SeriesCoverage(
    firstPeriodStart = observations.firstOrNull()?.period?.start,
    lastPeriod = observations.lastOrNull()?.period,
    lastValuePeriodStart = observations.lastOrNull { it.holdsValue }?.period?.start,
    periodCount = observations.size,
    missingCount = observations.count { !it.holdsValue },
    lastRecordedAt = observations.flatMap { it.revisions }.mapNotNull { it.recordedIn?.recordedAt }.maxOrNull(),
    lastCheckedAt = checks.maxOfOrNull { it.checkedAt },
)

/** How current one series is at one moment, and what that rests on, in words. */
data class FreshnessReport(
    val freshness: Freshness,
    val reason: String,
    val assessedAt: Instant,
    val nextExpectedAt: Instant? = null,
)

/** Judges how current a series is. It needs to know when sources publish, which the log does not say. */
fun interface FreshnessReader {
    /** A report for every one of [seriesIds]. What cannot be established is [Freshness.FRESHNESS_UNKNOWN], with the reason. */
    suspend fun freshness(seriesIds: Set<String>): Map<String, FreshnessReport>

    companion object {
        /** For when nothing knows the publication calendars. */
        val UNAVAILABLE = FreshnessReader { ids ->
            val now = Instant.now()
            ids.associateWith { FreshnessReport(Freshness.FRESHNESS_UNKNOWN, "No publication calendars are available here", now) }
        }
    }
}
