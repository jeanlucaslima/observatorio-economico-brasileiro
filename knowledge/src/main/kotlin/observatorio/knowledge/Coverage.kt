package observatorio.knowledge

import java.time.Instant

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

    /** It may have been published by now, and we have not looked since. */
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
    /** The latest attempt to get something we need did not produce usable data. */
    SYNC_FAILED,

    /** Something may be available that we have not looked for. */
    SYNC_REQUIRED,

    /** We looked in time. The source is late. */
    UPSTREAM_DELAYED,

    /** Nothing tells us whether something newer should exist. */
    FRESHNESS_UNKNOWN,

    /** We hold nothing, and nothing is due. */
    NOT_YET_DUE,

    /** We hold everything that is due. */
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
