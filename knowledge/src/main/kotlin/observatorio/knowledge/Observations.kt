package observatorio.knowledge

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth

/** An inclusive span of days. [startAt] and [endAt] are set only for sub-daily periods. */
data class ReferencePeriod(
    val start: LocalDate,
    val end: LocalDate,
    val startAt: Instant? = null,
    val endAt: Instant? = null,
) : Comparable<ReferencePeriod> {
    init {
        require(end >= start) { "Period ends ($end) before it starts ($start)" }
        require((startAt == null) == (endAt == null)) { "startAt and endAt must be set together" }
        if (startAt != null) require(startAt < endAt) { "startAt must be before endAt" }
    }

    override fun compareTo(other: ReferencePeriod) =
        compareValuesBy(this, other, { it.start }, { it.startAt }, { it.end })

    companion object {
        fun day(date: LocalDate) = ReferencePeriod(date, date)

        fun month(month: YearMonth) = ReferencePeriod(month.atDay(1), month.atEndOfMonth())
    }
}

/** What sort of statement a value is. */
enum class ValueKind {
    /** Measured, or in force, for a period that had already ended or was current when retrieved. */
    OBSERVED,

    /** Already decided and announced for a future period, such as the Selic target. */
    SCHEDULED,

    /** A prediction. */
    FORECAST,

    /** Inferred by the source instead of measured, such as an imputed value. */
    ESTIMATED,

    /** The source reports the period but gives no value, or has withdrawn it. */
    MISSING,
}

/** Whether the source expects to revise a value. Independent of [ValueKind]. */
enum class ReleaseStage { UNSPECIFIED, PROVISIONAL, FINAL }

/**
 * One immutable version of one observation, exactly as recorded at ingestion.
 *
 * Record a new version when the value, [kind] or [stage] changes, including when a scheduled value
 * is later confirmed as observed. A withdrawal is a new [ValueKind.MISSING] version.
 */
data class RecordedRevision(
    val seriesId: String,
    val period: ReferencePeriod,
    val value: BigDecimal?,
    val kind: ValueKind,
    val retrievalId: String,
    val stage: ReleaseStage = ReleaseStage.UNSPECIFIED,
    val publishedOn: LocalDate? = null,
    val sourceModifiedOn: LocalDate? = null,
    val methodologyId: String? = null,
) {
    init {
        require((value == null) == (kind == ValueKind.MISSING)) {
            "A value must be absent exactly when its kind is MISSING ($seriesId, ${period.start})"
        }
    }
}
