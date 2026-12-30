package observatorio.knowledge

import java.time.LocalDate

enum class QualityDimension {
    INTEGRITY, VALIDITY, COMPLETENESS, FRESHNESS, CONSISTENCY, UNIQUENESS, PROVENANCE, CROSS_SOURCE_AGREEMENT
}

/** [ERROR] keeps the affected data from being published. [WARNING] publishes it with the finding attached. */
enum class Severity { INFO, WARNING, ERROR }

/** A place in a retrieved artifact. */
data class ArtifactPointer(val retrievalId: String, val locator: String? = null)

/** One thing a validation rule noticed. [seriesId] and [periodStart] narrow what it is about. */
data class Finding(
    val ruleId: String,
    val dimension: QualityDimension,
    val severity: Severity,
    val datasetId: String,
    val message: String,
    val seriesId: String? = null,
    val periodStart: LocalDate? = null,
    val evidence: List<ArtifactPointer> = emptyList(),
)

/** A record that was retrieved but not published. [content] describes it as it was read. */
data class QuarantinedRecord(
    val datasetId: String,
    val seriesId: String?,
    val periodStart: LocalDate?,
    val content: String,
    val reasons: List<String>,
    val evidence: List<ArtifactPointer> = emptyList(),
)

/**
 * The source says it has published or modified a period, whether or not we hold the value.
 *
 * A confirmation, never a plan: neither date can be later than the retrieval of [source].
 */
data class PublicationNotice(
    val seriesId: String,
    val periodStart: LocalDate,
    val source: ArtifactPointer,
    val publishedOn: LocalDate? = null,
    val modifiedOn: LocalDate? = null,
)
