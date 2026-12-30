package observatorio.connectors

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.MonthDay
import observatorio.source.BusinessDays

/**
 * National holidays on which Brazilian banks close, as fixed by law today.
 *
 * Trusted only from 2017, the earliest year compared with the days the Selic was published, to the end of
 * next year. Days outside that are reported as uncertain, not as gaps. A new law needs a change here.
 */
object BankHolidays {
    private val fixed = listOf("--01-01", "--04-21", "--05-01", "--09-07", "--10-12", "--11-02", "--11-15", "--12-25").map(MonthDay::parse)
    private val blackConsciousness = MonthDay.of(11, 20)
    private const val FIRST_YEAR = 2017
    private const val LAST_YEAR = 2027

    fun of(year: Int): Set<LocalDate> {
        val easter = easter(year)
        val movable = listOf(-48L, -47L, -2L, 60L).map(easter::plusDays) // Carnival (two days), Good Friday, Corpus Christi
        return (fixed.map { it.atYear(year) } + movable + listOfNotNull(blackConsciousness.atYear(year).takeIf { year >= 2024 })).toSet()
    }

    val businessDays = BusinessDays(
        (FIRST_YEAR..LAST_YEAR).flatMapTo(mutableSetOf(), ::of), LocalDate.of(FIRST_YEAR, 1, 1), LocalDate.of(LAST_YEAR, 12, 31),
    )

    /** Gregorian, by the anonymous algorithm. */
    internal fun easter(year: Int): LocalDate {
        val a = year % 19
        val b = year / 100
        val c = year % 100
        val h = (19 * a + b - b / 4 - (b - (b + 8) / 25 + 1) / 3 + 15) % 30
        val l = (32 + 2 * (b % 4) + 2 * (c / 4) - h - c % 4) % 7
        val m = (a + 11 * h + 22 * l) / 451
        val n = h + l - 7 * m + 114
        return LocalDate.of(year, n / 31, n % 31 + 1).also { check(it.dayOfWeek == DayOfWeek.SUNDAY) }
    }
}
