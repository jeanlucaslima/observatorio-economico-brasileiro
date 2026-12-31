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
    /**
     * Measured, or in force. What was measured had already ended when the value was retrieved, which can be before
     * the period does: see [MeasuredThrough].
     */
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

/** Why a [ValueKind.MISSING] observation has no value, as far as the source says. */
enum class MissingReason {
    /** The source gives no reason. */
    NOT_STATED,

    /** The source says no value exists. */
    UNAVAILABLE,

    /** A value exists but is withheld, for example for confidentiality. */
    SUPPRESSED,

    /** A value was published and then removed. */
    WITHDRAWN,

    /** We would have calculated it, but inputs are missing. The [Derivation] names them. */
    INCOMPLETE_INPUTS,
}

/** Whether the source expects to revise a value. Independent of [ValueKind]. */
enum class ReleaseStage { UNSPECIFIED, PROVISIONAL, FINAL }

/** What one retrieved artifact establishes about a revision. */
enum class EvidenceClaim(
    val dated: Boolean = false,
    val refers: Boolean = false,
    /** Gives the value that stood when the artifact was made, and not one of the past. */
    val present: Boolean = false,
) {
    /** The distribution served this value, or no value, as its present answer when it was retrieved. */
    OBSERVATION_VALUE(present = true),

    /**
     * We calculated this value, or found that it cannot be calculated. The artifact is our own snapshot of the inputs,
     * from which the calculation can be repeated.
     */
    DERIVED_VALUE(present = true),

    /** The artifact states this value as that of a past edition. Not that it was still served. */
    PAST_EDITION_VALUE,

    /** The source published something for this period on `date`. Not which version it was. */
    PUBLICATION_TIMING(dated = true),

    /** This exact version was public on `date`, for example a dated release that states the value. */
    VERSION_AVAILABILITY(dated = true),

    /** The source reports `date` as when it last modified this period. */
    MODIFICATION_TIMING(dated = true),

    /** The source itself says this version replaced revision `refersTo`. */
    SUPERSEDES(refers = true),

    /** This version was produced with methodology `refersTo`. */
    METHODOLOGY(refers = true),

    /** A decision by an authority set this value. Says nothing about availability. */
    POLICY_DECISION,
}

/**
 * Ties a revision to an artifact and to the one thing that artifact establishes about it.
 *
 * [locator] says where in the artifact to look: a JSON Pointer for JSON, or a URL fragment such as
 * `page=3` for other formats. [date] and [refersTo] are set exactly for the claims that need them.
 */
data class Evidence(
    val retrievalId: String,
    val claim: EvidenceClaim,
    val locator: String? = null,
    val date: LocalDate? = null,
    val refersTo: String? = null,
) {
    init {
        require(locator == null || locator.isNotBlank()) { "A locator cannot be blank" }
        require((date != null) == claim.dated) { "$claim evidence ${if (claim.dated) "needs" else "cannot have"} a date" }
        require((refersTo != null) == claim.refers) {
            "$claim evidence ${if (claim.refers) "needs" else "cannot have"} something it refers to"
        }
    }
}

/** One revision that a calculation used, and what it was then. */
data class DerivationInput(val revisionId: String, val seriesId: String)

/**
 * What a revision of a [SeriesOrigin.DERIVED] series was calculated from. The method, with its version, is the
 * revision's methodology.
 *
 * [expected] counts what the method asks for in this period: each is in [inputs], or named in [missing] because it
 * should exist and does not, or in [notApplicable] because the method says it may be left out. Both name institutions.
 */
data class Derivation(
    val inputs: List<DerivationInput>,
    val expected: Int,
    val missing: List<String> = emptyList(),
    val notApplicable: List<String> = emptyList(),
) {
    init {
        require(inputs.distinctBy { it.revisionId }.size == inputs.size && inputs.distinctBy { it.seriesId }.size == inputs.size) { "An input is counted twice" }
        require(expected == inputs.size + missing.size + notApplicable.size) { "$expected inputs were expected, but the ones named are not as many" }
    }

    val complete: Boolean get() = missing.isEmpty() && notApplicable.isEmpty()

    fun sameAs(other: Derivation) =
        expected == other.expected && inputs.map { it.revisionId }.toSet() == other.inputs.map { it.revisionId }.toSet() &&
            missing.toSet() == other.missing.toSet() && notApplicable.toSet() == other.notApplicable.toSet()
}

/**
 * One immutable version of one observation, exactly as recorded at ingestion.
 *
 * Record a new version when the value, [kind], [stage] or [missingReason] changes, including when a
 * scheduled value is later confirmed as observed. A withdrawal is a new [ValueKind.MISSING] version.
 *
 * Dates and methodology exist only as [evidence]. More evidence can be added later: see [EvidenceEntry].
 */
data class RecordedRevision(
    val seriesId: String,
    val period: ReferencePeriod,
    val value: BigDecimal?,
    val kind: ValueKind,
    val evidence: List<Evidence>,
    val stage: ReleaseStage = ReleaseStage.UNSPECIFIED,
    val missingReason: MissingReason? = if (kind == ValueKind.MISSING) MissingReason.NOT_STATED else null,
    /** Set exactly for a value we calculated. */
    val derivation: Derivation? = null,
) {
    init {
        val label = "$seriesId ${period.start}"
        require((value == null) == (kind == ValueKind.MISSING)) {
            "$label: a value must be absent exactly when its kind is MISSING"
        }
        require((missingReason != null) == (kind == ValueKind.MISSING)) {
            "$label: a missing reason must be given exactly when the kind is MISSING"
        }
        require(evidence.size == evidence.toSet().size) { "$label: duplicate evidence" }
        require(evidence.any { it.claim.present } || claims(EvidenceClaim.PAST_EDITION_VALUE)) {
            "$label: no evidence for the value"
        }
        require((derivation != null) == claims(EvidenceClaim.DERIVED_VALUE) && !(claims(EvidenceClaim.DERIVED_VALUE) && claims(EvidenceClaim.OBSERVATION_VALUE))) {
            "$label: a value is either stated by a source or derived by us from named inputs"
        }
        if (derivation != null) {
            require(methodologyId != null) { "$label: a derived value must name its method" }
            require(value == null || derivation.missing.isEmpty() && derivation.inputs.isNotEmpty()) { "$label: an aggregate with missing inputs has no value" }
        }
        require((missingReason == MissingReason.INCOMPLETE_INPUTS) == (derivation?.missing?.isNotEmpty() == true)) { "$label: missing inputs must be named, and mean that there is no value" }
        require(evidence.any { it.claim.present } || claims(EvidenceClaim.VERSION_AVAILABILITY)) {
            "$label: a past edition needs proof of when it was public"
        }
        require(evidence.filter { it.claim == EvidenceClaim.METHODOLOGY }.distinctBy { it.refersTo }.size <= 1) {
            "$label: evidence for more than one methodology"
        }
    }

    /** When this version was first shown to be public or, failing that, when anything was published. */
    val publishedOn: LocalDate?
        get() = earliest(EvidenceClaim.VERSION_AVAILABILITY) ?: earliest(EvidenceClaim.PUBLICATION_TIMING)

    val sourceModifiedOn: LocalDate? get() = earliest(EvidenceClaim.MODIFICATION_TIMING)

    val methodologyId: String? get() = evidence.find { it.claim == EvidenceClaim.METHODOLOGY }?.refersTo

    fun claims(claim: EvidenceClaim): Boolean = evidence.any { it.claim == claim }

    fun earliest(claim: EvidenceClaim): LocalDate? = evidence.filter { it.claim == claim }.mapNotNull { it.date }.minOrNull()

    /**
     * True if both state the same thing. 1.0 equals 1.00, and an unknown methodology matches any. The same sum of other
     * input revisions is another version, since it rests on other facts.
     */
    fun sameContentAs(other: RecordedRevision): Boolean =
        kind == other.kind && stage == other.stage && missingReason == other.missingReason &&
            (if (value == null || other.value == null) value == other.value else value.compareTo(other.value) == 0) &&
            (methodologyId == null || other.methodologyId == null || methodologyId == other.methodologyId) &&
            (if (derivation == null || other.derivation == null) derivation == other.derivation else derivation.sameAs(other.derivation))
}
