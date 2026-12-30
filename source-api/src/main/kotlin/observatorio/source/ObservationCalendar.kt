package observatorio.source

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.TemporalAdjusters.previousOrSame
import observatorio.knowledge.ReferencePeriod

/** [certain] is false if the period may turn out not to exist, such as a weekday that may be a holiday. */
data class CalendarPeriod(val period: ReferencePeriod, val certain: Boolean = true)

/** [complete] is false if other periods may exist too. */
data class CalendarSlice(val periods: List<CalendarPeriod>, val complete: Boolean = true)

/**
 * Says which periods a series has values for. Not when they are published: see [PublicationPolicy].
 *
 * Periods are whole days. Sub-daily calendars can implement this interface when a source needs one.
 */
fun interface ObservationCalendar {
    /** Ascending periods that start within [from]..[to], both inclusive. */
    fun periods(from: LocalDate, to: LocalDate): CalendarSlice
}

object EveryDay : ObservationCalendar {
    override fun periods(from: LocalDate, to: LocalDate) =
        CalendarSlice(days(from, to).map { CalendarPeriod(ReferencePeriod.day(it)) }.toList())
}

/** Seven-day periods starting on [startsOn]. */
data class EveryWeek(val startsOn: DayOfWeek) : ObservationCalendar {
    override fun periods(from: LocalDate, to: LocalDate) = CalendarSlice(
        generateSequence(from.plusDays(6).with(previousOrSame(startsOn))) { it.plusWeeks(1) }.takeWhile { it <= to }
            .map { CalendarPeriod(ReferencePeriod(it, it.plusDays(6))) }.toList(),
    )
}

/** Periods of [months] months counted from January: 1 for months, 3 for quarters, 12 for years. */
data class EveryMonths(val months: Int) : ObservationCalendar {
    init {
        require(months in 1..12 && 12 % months == 0) { "$months months do not divide a year evenly" }
    }

    override fun periods(from: LocalDate, to: LocalDate) = CalendarSlice(
        generateSequence(YearMonth.of(from.year, 1)) { it.plusMonths(months.toLong()) }
            .map { ReferencePeriod(it.atDay(1), it.plusMonths(months - 1L).atEndOfMonth()) }
            .dropWhile { it.start < from }.takeWhile { it.start <= to }.map(::CalendarPeriod).toList(),
    )

    companion object {
        val MONTHLY = EveryMonths(1)
        val QUARTERLY = EveryMonths(3)
        val YEARLY = EveryMonths(12)
    }
}

/**
 * Weekdays that are not [holidays].
 *
 * The holidays are only known from [knownFrom] to [knownThrough]. Weekdays outside that are uncertain,
 * so an outdated holiday list leads to "unknown", not to a false gap.
 */
data class BusinessDays(
    val holidays: Set<LocalDate>,
    val knownFrom: LocalDate,
    val knownThrough: LocalDate,
) : ObservationCalendar {
    override fun periods(from: LocalDate, to: LocalDate) = CalendarSlice(
        days(from, to)
            .filter { it.dayOfWeek != DayOfWeek.SATURDAY && it.dayOfWeek != DayOfWeek.SUNDAY && it !in holidays }
            .map { CalendarPeriod(ReferencePeriod.day(it), certain = it in knownFrom..knownThrough) }.toList(),
    )
}

/** Periods that cannot be predicted, such as the dates of extraordinary meetings. */
object IrregularPeriods : ObservationCalendar {
    override fun periods(from: LocalDate, to: LocalDate) = CalendarSlice(emptyList(), complete = false)
}

private fun days(from: LocalDate, to: LocalDate): Sequence<LocalDate> =
    generateSequence(from) { it.plusDays(1) }.takeWhile { it <= to }
