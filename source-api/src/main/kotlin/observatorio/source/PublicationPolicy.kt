package observatorio.source

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.time.ZoneId
import observatorio.knowledge.MeasuredThrough
import observatorio.knowledge.ReferencePeriod
import observatorio.knowledge.measuredEnd

/** Where an expected time comes from. */
enum class ExpectationBasis {
    /** The source announced it. It can still slip. */
    ANNOUNCED_SCHEDULE,

    /** We derived it from how the source usually behaves. */
    USUAL_PATTERN,
}

enum class NoExpectation {
    /** Published when something happens, not at a set time. */
    EVENT_DRIVEN,

    /** There is no pattern, or we do not know it. */
    IRREGULAR,

    /** The source uses a schedule, but it does not list this period, or we do not have it. */
    NOT_ON_SCHEDULE,
}

/**
 * When a period may be published. This is only a reason to look, or to call a source late.
 *
 * It never shows that something was published. Only the source can: through the value itself, or a
 * [observatorio.knowledge.PublicationNotice]. No part of an expectation may be recorded as evidence.
 */
sealed interface PublicationExpectation {
    /** Not before [earliest]. Late after [latest]. The distance between them is the uncertainty. */
    data class Between(val earliest: Instant, val latest: Instant, val basis: ExpectationBasis) : PublicationExpectation {
        init {
            require(earliest <= latest) { "Expected no later than $latest but not before $earliest" }
        }
    }

    data class Unknown(val reason: NoExpectation) : PublicationExpectation
}

fun interface PublicationPolicy {
    fun expectationFor(period: ReferencePeriod): PublicationExpectation
}

/** Nothing can be expected, for the given [reason]. */
data class Unscheduled(val reason: NoExpectation) : PublicationPolicy {
    override fun expectationFor(period: ReferencePeriod) = PublicationExpectation.Unknown(reason)
}

/** An announced release. Without a [time], any moment of that day in the policy's zone counts as on time. */
data class ScheduledRelease(val date: LocalDate, val time: LocalTime? = null)

/** Dates announced by the source, by the first day of each period. */
data class ReleaseCalendar(
    val releases: Map<LocalDate, ScheduledRelease>,
    val zone: ZoneId,
    /** How long after the announced time a release still counts as on time. */
    val tolerance: Duration = Duration.ZERO,
) : PublicationPolicy {
    override fun expectationFor(period: ReferencePeriod): PublicationExpectation {
        val release = releases[period.start] ?: return PublicationExpectation.Unknown(NoExpectation.NOT_ON_SCHEDULE)
        val earliest = release.date.atTime(release.time ?: LocalTime.MIN).atZone(zone).toInstant()
        val latest = if (release.time == null) release.date.plusDays(1).atStartOfDay(zone).toInstant() else earliest
        return PublicationExpectation.Between(earliest, latest + tolerance, ExpectationBasis.ANNOUNCED_SCHEDULE)
    }
}

/**
 * Usually published between [earliest] and [latest] after the period ends in [zone], or after what is measured in it does.
 *
 * Covers periodic data, and frequently updated data with a short [latest].
 */
data class AfterPeriodEnds(val earliest: Duration, val latest: Duration, val zone: ZoneId, val measuredThrough: MeasuredThrough? = null) : PublicationPolicy {
    init {
        require(!earliest.isNegative && earliest <= latest) { "Expected between $earliest and $latest after the period ends" }
    }

    override fun expectationFor(period: ReferencePeriod): PublicationExpectation {
        val end = period.endAt ?: period.measuredEnd(measuredThrough).plusDays(1).atStartOfDay(zone).toInstant()
        return PublicationExpectation.Between(end + earliest, end + latest, ExpectationBasis.USUAL_PATTERN)
    }
}

/**
 * Usually published between two days of the month, [monthsLater] months after the one the period ends in.
 *
 * Days beyond the end of a short month mean its last day.
 */
data class DaysOfMonth(val firstDay: Int, val lastDay: Int, val zone: ZoneId, val monthsLater: Long = 1) : PublicationPolicy {
    init {
        require(firstDay in 1..lastDay && lastDay <= 31) { "Not a range of days: $firstDay to $lastDay" }
        require(monthsLater > 0) { "Publication cannot come before the period ends" }
    }

    override fun expectationFor(period: ReferencePeriod): PublicationExpectation {
        val month = YearMonth.from(period.end).plusMonths(monthsLater)
        fun day(number: Int) = month.atDay(number.coerceAtMost(month.lengthOfMonth()))
        return PublicationExpectation.Between(
            day(firstDay).atStartOfDay(zone).toInstant(),
            day(lastDay).plusDays(1).atStartOfDay(zone).toInstant(),
            ExpectationBasis.USUAL_PATTERN,
        )
    }
}

/** Uses the first policy that expects anything: for example an announced calendar, then the usual pattern. */
data class FirstExpectation(val policies: List<PublicationPolicy>) : PublicationPolicy {
    constructor(vararg policies: PublicationPolicy) : this(policies.toList())

    init {
        require(policies.isNotEmpty()) { "Needs at least one policy" }
    }

    override fun expectationFor(period: ReferencePeriod): PublicationExpectation {
        val expectations = policies.map { it.expectationFor(period) }
        return expectations.firstOrNull { it is PublicationExpectation.Between } ?: expectations.last()
    }
}
