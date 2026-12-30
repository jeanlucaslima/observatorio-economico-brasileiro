package observatorio.connectors

import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.json.JsonMapper
import java.time.LocalDate
import observatorio.knowledge.ArtifactPointer
import observatorio.knowledge.Finding
import observatorio.knowledge.QualityDimension
import observatorio.knowledge.Severity
import observatorio.source.Artifact
import observatorio.source.Interpretation

private val json = JsonMapper.builder().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build()

/** The whole artifact as JSON, or null if it is anything else, such as a maintenance page or half an answer. */
internal fun Artifact.json(): JsonNode? = try {
    json.readTree(bytes)?.takeUnless { it.isMissingNode }
} catch (_: JsonProcessingException) {
    null
}

/** Something in [artifact] that cannot be read. Name the [period] if it is known, so only that one is in doubt. */
internal fun problem(rule: String, artifact: Artifact, message: String, locator: String? = null, series: String? = null, period: LocalDate? = null) = Finding(
    rule, QualityDimension.VALIDITY, Severity.ERROR, artifact.retrieval.datasetId, message, series, period,
    listOf(ArtifactPointer(artifact.retrieval.id, locator)),
)

/** Nothing in the answer can be trusted, so no coverage is claimed. */
internal fun unusable(rule: String, artifact: Artifact, message: String) =
    Interpretation(emptyList(), emptyList(), listOf(problem(rule, artifact, "$message: ${artifact.text().take(200)}")))
