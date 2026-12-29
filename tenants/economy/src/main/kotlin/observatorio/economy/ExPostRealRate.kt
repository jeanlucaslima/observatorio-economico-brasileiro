package observatorio.economy

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit

/** One input value. [observed] is false for scheduled, forecast, estimated and missing values. */
internal data class RateInput(val date: LocalDate, val percent: BigDecimal?, val observed: Boolean)

internal enum class Unavailable { INFLATION_UNAVAILABLE, INTEREST_INCOMPLETE, INPUT_NOT_OBSERVED }

internal sealed interface RealRate {
    data class Available(val nominalPercent: BigDecimal, val inflationPercent: BigDecimal, val realPercent: BigDecimal) : RealRate

    data class Missing(val reason: Unavailable) : RealRate
}

internal const val REAL_RATE_FORMULA = "((product(1 + selic_daily / 100)) / (1 + ipca_12_months / 100) - 1) * 100"

/** The 12 months ending with [month]. */
internal fun realRateWindow(month: YearMonth): ClosedRange<LocalDate> =
    month.minusMonths(11).atDay(1)..month.atEndOfMonth()

/** Carnival and long weekends separate consecutive Brazilian business days by at most 5 days. */
private const val MAX_BUSINESS_DAY_GAP = 5L
private const val SCALE = 4
private val HUNDRED = BigDecimal(100)
private val PRECISION = MathContext.DECIMAL128

/** [dailyRates] must be ascending and lie within [window]. */
internal fun exPostRealRate(window: ClosedRange<LocalDate>, dailyRates: List<RateInput>, inflation: RateInput?): RealRate {
    if (inflation == null) return RealRate.Missing(Unavailable.INFLATION_UNAVAILABLE)

    val dates = listOf(window.start.minusDays(1)) + dailyRates.map { it.date } + window.endInclusive.plusDays(1)
    if (dates.zipWithNext().any { (a, b) -> ChronoUnit.DAYS.between(a, b) > MAX_BUSINESS_DAY_GAP }) {
        return RealRate.Missing(Unavailable.INTEREST_INCOMPLETE)
    }

    val inputs = dailyRates + inflation
    if (inputs.any { !it.observed || it.percent == null }) return RealRate.Missing(Unavailable.INPUT_NOT_OBSERVED)

    val nominal = dailyRates.fold(BigDecimal.ONE) { product, day -> product.multiply(factor(day.percent!!), PRECISION) }
    val real = nominal.divide(factor(inflation.percent!!), PRECISION)
    return RealRate.Available(percent(nominal), inflation.percent, percent(real))
}

private fun factor(percent: BigDecimal) = BigDecimal.ONE + percent.divide(HUNDRED, PRECISION)

private fun percent(factor: BigDecimal) = ((factor - BigDecimal.ONE) * HUNDRED).setScale(SCALE, RoundingMode.HALF_EVEN)
