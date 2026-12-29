package observatorio.economy

import java.math.BigDecimal
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import kotlin.test.Test
import kotlin.test.assertEquals

class ExPostRealRateTest {
    private val month = YearMonth.of(2025, 12)
    private val window = realRateWindow(month)
    private val inflation = RateInput(month.atDay(1), BigDecimal("5"), observed = true)

    /** Every weekday, at zero interest except for the two rates given in [changes]. */
    private fun weekdays(vararg changes: Pair<String, String>) = generateSequence(window.start) { it.plusDays(1) }
        .takeWhile { it <= window.endInclusive }
        .filter { it.dayOfWeek != DayOfWeek.SATURDAY && it.dayOfWeek != DayOfWeek.SUNDAY }
        .map { RateInput(it, BigDecimal(changes.toMap()[it.toString()] ?: "0"), observed = true) }
        .toList()

    private fun reason(days: List<RateInput>, inflation: RateInput? = this.inflation) =
        (exPostRealRate(window, days, inflation) as RealRate.Missing).reason

    @Test
    fun `the window is the 12 months ending with the month`() {
        assertEquals(LocalDate.parse("2025-01-01")..LocalDate.parse("2025-12-31"), window)
    }

    @Test
    fun `compounds daily rates and deflates by division, not subtraction`() {
        // 1.10 * 1.05 = 1.155, and 1.155 / 1.05 = 1.10
        val rate = exPostRealRate(window, weekdays("2025-03-03" to "10", "2025-08-04" to "5"), inflation)
        assertEquals(RealRate.Available(BigDecimal("15.5000"), BigDecimal("5"), BigDecimal("10.0000")), rate)
    }

    @Test
    fun `accepts a carnival gap but not a missing week`() {
        fun without(from: String, to: String) =
            weekdays().filterNot { it.date in LocalDate.parse(from)..LocalDate.parse(to) }
        assert(exPostRealRate(window, without("2025-03-03", "2025-03-04"), inflation) is RealRate.Available)
        assertEquals(Unavailable.INTEREST_INCOMPLETE, reason(without("2025-03-03", "2025-03-07")))
        assertEquals(Unavailable.INTEREST_INCOMPLETE, reason(without("2025-12-22", "2025-12-31")))
        assertEquals(Unavailable.INTEREST_INCOMPLETE, reason(emptyList()))
    }

    @Test
    fun `refuses inputs that were not observed`() {
        val days = weekdays()
        assertEquals(Unavailable.INPUT_NOT_OBSERVED, reason(days.dropLast(1) + days.last().copy(observed = false)))
        assertEquals(Unavailable.INPUT_NOT_OBSERVED, reason(days, inflation.copy(observed = false)))
        assertEquals(Unavailable.INFLATION_UNAVAILABLE, reason(days, null))
    }
}
