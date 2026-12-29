package observatorio.knowledge

import java.time.Instant
import java.time.LocalDate

/** An organization that produces or publishes data. */
data class Source(val id: String, val code: String, val name: String, val url: String? = null)

/**
 * What a dataset's "last modified" date says about one specific revision.
 *
 * [UNVERIFIED] dates are kept as provenance but never used to decide what was known when.
 */
enum class ModificationDateMeaning { UNVERIFIED, REVISION_AVAILABILITY }

/** A collection published by one source, with one access method and release process. */
data class Dataset(
    val id: String,
    val code: String,
    val title: String,
    val publisherId: String,
    val url: String? = null,
    val license: String? = null,
    val modificationDateMeaning: ModificationDateMeaning = ModificationDateMeaning.UNVERIFIED,
)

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
    }

    companion object {
        const val GEOGRAPHY = "geography"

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
)

/** One fetch from a source, linked by hash to its unmodified raw snapshot. */
data class Retrieval(
    val id: String,
    val datasetId: String,
    val retrievedAt: Instant,
    val requestUrl: String,
    val contentSha256: String,
    val parserVersion: String,
)
