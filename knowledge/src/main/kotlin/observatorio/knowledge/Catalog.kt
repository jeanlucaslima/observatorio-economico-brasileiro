package observatorio.knowledge

import java.time.Instant
import java.time.LocalDate

/** An organization that produces or publishes data. */
data class Source(val id: String, val code: String, val name: String, val url: String? = null)

/** A collection published by one source, reachable through one or more [Distribution]s. */
data class Dataset(
    val id: String,
    val code: String,
    val title: String,
    val publisherId: String,
    val url: String? = null,
    val license: String? = null,
)

/** One way to access a dataset. Two distributions of a dataset may be out of step with each other. */
data class Distribution(val id: String, val datasetId: String, val title: String, val url: String? = null)

/** What is measured, independent of who republishes it. */
data class Indicator(
    val id: String,
    val code: String,
    val name: String,
    val producerId: String,
    val description: String? = null,
    val methodologyIds: List<String> = emptyList(),
)

data class Methodology(
    val id: String,
    val title: String,
    val summary: String? = null,
    val url: String? = null,
    val effectiveFrom: LocalDate? = null,
    val effectiveTo: LocalDate? = null,
)

enum class Frequency { HOURLY, DAILY, BUSINESS_DAILY, WEEKLY, MONTHLY, QUARTERLY, YEARLY, IRREGULAR }

/** Who arrived at a series' values. Never both in one series, even where they agree. */
enum class SeriesOrigin {
    /** The publisher states them, and we read them. */
    STATED,

    /** We calculate them from other series. Each revision says from what: see [Derivation]. */
    DERIVED,
}

enum class Transformation { NONE, CHANGE_ON_PREVIOUS_PERIOD, CHANGE_OVER_12_MONTHS, CHANGE_YEAR_TO_DATE }

data class MeasurementUnit(val code: String, val name: String, val symbol: String)

/** One fixed coordinate of a series. [scheme] names the code list that [code] belongs to. */
data class Dimension(val dimension: String, val scheme: String, val code: String, val label: String) {
    init {
        if (dimension == GEOGRAPHY) {
            val known = GeographyScheme.entries.find { it.code == scheme }
            requireNotNull(known) { "Unknown geography scheme '$scheme'" }
            require(known.pattern.matches(code)) { "'$code' is not a valid $scheme code" }
        }
        if (dimension == INSTITUTION) {
            val known = requireNotNull(InstitutionScheme.entries.find { it.code == scheme }) { "Unknown institution scheme '$scheme'" }
            require(known.pattern.matches(code)) { "'$code' is not a valid $scheme code" }
        }
    }

    companion object {
        const val GEOGRAPHY = "geography"

        /** Whom the figures are about, by an [InstitutionScheme]. */
        const val INSTITUTION = "institution"

        /** The register whose perimeter the figures have. Figures of two of these must never be added. */
        const val CONSOLIDATION = "consolidation"

        fun geography(scheme: GeographyScheme, code: String, label: String) =
            Dimension(GEOGRAPHY, scheme.code, code, label)
    }
}

/** Stable public identifiers accepted for geography, so a future Place entity can adopt them as is. */
enum class GeographyScheme(val code: String, val pattern: Regex) {
    COUNTRY("iso-3166-1-alpha-2", Regex("[A-Z]{2}")),
    STATE("ibge-uf", Regex("\\d{2}")),
    MUNICIPALITY("ibge-municipality", Regex("\\d{7}")),
}

/**
 * The last day of a period that a value depends on, where the period's name covers more days than were measured.
 *
 * IBGE's population estimate "of 2026" is the population on 1 July, and the IPCA-15 "of December" compares prices
 * collected until about the 15th. Both are rightly published before the year or the month ends. [month] counts
 * from January, and is null for a day of the period's own month.
 */
data class MeasuredThrough(val day: Int, val month: Int? = null) {
    init {
        require(day in 1..31 && (month == null || month in 1..12)) { "Not a day of a period: $this" }
    }

    /** That day in [period]. Never outside it. */
    fun within(period: ReferencePeriod): LocalDate {
        val first = if (month == null) period.start else period.start.withDayOfMonth(1).withMonth(month)
        return first.withDayOfMonth(day.coerceAtMost(first.lengthOfMonth())).coerceIn(period.start, period.end)
    }

    /** `07-01` or `15`. */
    override fun toString() = listOfNotNull(month, day).joinToString("-") { "%02d".format(it) }

    companion object {
        fun parse(text: String): MeasuredThrough =
            text.split('-').map(String::toInt).let { if (it.size == 1) MeasuredThrough(it[0]) else MeasuredThrough(it[1], it[0]) }
    }
}

/** The last day whose events the value of [this] period depends on. */
fun ReferencePeriod.measuredEnd(through: MeasuredThrough?): LocalDate = through?.within(this) ?: end

/** One indicator, from one dataset, with fixed unit, frequency, transformation and dimensions. */
data class Series(
    val id: String,
    val externalCode: String,
    val title: String,
    val indicatorId: String,
    val datasetId: String,
    val frequency: Frequency,
    val transformation: Transformation,
    val unit: MeasurementUnit,
    val dimensions: List<Dimension> = emptyList(),
    /** Null if a value depends on its whole period, which is the usual case. */
    val measuredThrough: MeasuredThrough? = null,
    val origin: SeriesOrigin = SeriesOrigin.STATED,
)

/**
 * One fetched artifact. The hash is also the storage reference of its unmodified bytes.
 *
 * Who interpreted the artifact is not recorded here, because that can happen many times: see [Commit].
 */
data class Retrieval(
    val id: String,
    val datasetId: String,
    val distributionId: String,
    val retrievedAt: Instant,
    /** Never contains credentials. */
    val requestUrl: String,
    val contentSha256: String,
    val contentType: String? = null,
    val byteCount: Long? = null,
    /** False if the bytes were not kept, so nothing citing this artifact can be verified again. */
    val retained: Boolean = false,
    /** Null if the artifact did not come over HTTP, or was recorded before this was kept. */
    val httpStatus: Int? = null,
    /** Only the response headers in [KEPT_HEADERS], by lowercase name. Never cookies or credentials. */
    val responseHeaders: Map<String, String> = emptyMap(),
) {
    init {
        require(responseHeaders.keys.all { it in KEPT_HEADERS }) { "$id: only $KEPT_HEADERS may be kept" }
    }

    companion object {
        val KEPT_HEADERS = setOf("date", "age", "x-varnish-age", "etag", "last-modified", "content-encoding", "retry-after")
    }
}
