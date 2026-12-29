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

/** What one retrieved artifact establishes about a revision. */
enum class EvidenceClaim {
    /** The source gave this value, or gave no value, for this period. */
    OBSERVATION_VALUE,

    /** The source published something for this period on `publishedOn`. Not which version it was. */
    PUBLICATION_TIMING,

    /** This exact version was public on `publishedOn`, for example a dated release that states the value. */
    VERSION_AVAILABILITY,

    /** The source reports `sourceModifiedOn` for this period. */
    MODIFICATION_TIMING,

    /** This version was produced with `methodologyId`. */
    METHODOLOGY,

    /** A decision by an authority set this value. Says nothing about availability. */
    POLICY_DECISION,
}

/**
 * Ties a revision to an artifact and to the one thing that artifact establishes about it.
 *
 * [locator] says where in the artifact to look: a JSON Pointer for JSON, or a URL fragment such as
 * `page=3` for other formats.
 */
data class Evidence(val retrievalId: String, val claim: EvidenceClaim, val locator: String? = null) {
    init {
        require(locator == null || locator.isNotBlank()) { "A locator cannot be blank" }
    }
}

/**
 * One immutable version of one observation, exactly as recorded at ingestion.
 *
 * Record a new version when the value, [kind] or [stage] changes, including when a scheduled value
 * is later confirmed as observed. A withdrawal is a new [ValueKind.MISSING] version.
 *
 * Every fact here must have [evidence]. [publishedOn] alone is provenance: see [availabilityOf].
 */
data class RecordedRevision(
    val seriesId: String,
    val period: ReferencePeriod,
    val value: BigDecimal?,
    val kind: ValueKind,
    val evidence: List<Evidence>,
    val stage: ReleaseStage = ReleaseStage.UNSPECIFIED,
    val publishedOn: LocalDate? = null,
    val sourceModifiedOn: LocalDate? = null,
    val methodologyId: String? = null,
) {
    init {
        val label = "$seriesId ${period.start}"
        require((value == null) == (kind == ValueKind.MISSING)) {
            "$label: a value must be absent exactly when its kind is MISSING"
        }
        require(evidence.size == evidence.toSet().size) { "$label: duplicate evidence" }
        require(claims(EvidenceClaim.OBSERVATION_VALUE)) { "$label: no evidence for the value" }
        require(
            (publishedOn != null) ==
                (claims(EvidenceClaim.PUBLICATION_TIMING) || claims(EvidenceClaim.VERSION_AVAILABILITY)),
        ) { "$label: publishedOn and its evidence must come together" }
        require((sourceModifiedOn != null) == claims(EvidenceClaim.MODIFICATION_TIMING)) {
            "$label: sourceModifiedOn and its evidence must come together"
        }
        require((methodologyId != null) == claims(EvidenceClaim.METHODOLOGY)) {
            "$label: methodologyId and its evidence must come together"
        }
    }

    fun claims(claim: EvidenceClaim): Boolean = evidence.any { it.claim == claim }
}
