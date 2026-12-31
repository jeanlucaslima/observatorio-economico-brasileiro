package observatorio.source

import java.math.BigDecimal
import java.net.URI
import java.time.LocalDate
import observatorio.knowledge.Derivation
import observatorio.knowledge.Evidence
import observatorio.knowledge.Finding
import observatorio.knowledge.Institution
import observatorio.knowledge.InstitutionStatement
import observatorio.knowledge.Interpreter
import observatorio.knowledge.MissingReason
import observatorio.knowledge.PublicationNotice
import observatorio.knowledge.RecordedRevision
import observatorio.knowledge.ReferencePeriod
import observatorio.knowledge.ReleaseStage
import observatorio.knowledge.Retrieval
import observatorio.knowledge.ValueKind
import observatorio.knowledge.stableId

/**
 * Knows how one system distributes data: what to ask it for, and what its answers mean.
 *
 * A service does no I/O. It describes requests and interprets bytes, so fetching, retries, keeping raw
 * artifacts and publishing happen in one place and cannot be skipped. One service may serve several
 * distributions, and one dataset may be served by several services.
 *
 * Every function must be pure: no clock, no randomness, no state. Whatever depends on time must use
 * [Retrieval.retrievedAt], because an artifact may be interpreted long after it was fetched.
 */
interface SourceService {
    val interpreter: Interpreter

    val datasets: List<DatasetDescriptor>

    /** How to fetch [need]. Each group is fetched and published on its own, so large needs should be split. */
    fun plan(need: SyncNeed): List<RequestGroup>

    /** Further requests that only [artifact] reveals, such as the next page. They join its group. */
    fun followUps(artifact: Artifact): List<SourceRequest> = emptyList()

    /** Reads the artifacts of one group. Records it cannot read become [Interpretation.problems]. */
    fun interpret(artifacts: List<Artifact>): Interpretation
}

/** A service that can also list what its system offers. */
interface DiscoversDatasets {
    fun discoveryRequests(): List<SourceRequest>

    /** Proposals only. Someone must decide which indicator each series measures before it is registered. */
    fun discovered(artifacts: List<Artifact>): List<DatasetProposal>
}

data class DatasetProposal(val externalCode: String, val title: String, val seriesCodes: List<String>, val url: String? = null)

/** Why a window is needed. */
enum class NeedReason { NEVER_CHECKED, DUE, ANNOUNCED, REVISION_CHECK, POLL, REQUESTED }

/** Data we are missing: periods of [seriesIds] starting within [from]..[to]. Not a job to run. */
data class SyncNeed(
    val datasetId: String,
    val distributionId: String,
    val seriesIds: List<String>,
    val from: LocalDate,
    val to: LocalDate,
    val reasons: Set<NeedReason>,
    /** What [Interpretation.nextCursor] last returned, for sources that can only be followed. */
    val cursor: String? = null,
) {
    init {
        require(seriesIds.isNotEmpty()) { "A need must name a series" }
        require(from <= to) { "A need cannot end ($to) before it starts ($from)" }
    }
}

/** Names a secret without containing it. Only the component that sends requests can resolve it. */
@JvmInline
value class CredentialRef(val name: String)

/**
 * One request, safe to store and log as it is. Secrets belong in [credential] and nowhere else.
 *
 * Use an `https` address for an API or download, and `file` for something a person downloaded.
 */
data class SourceRequest(
    val distributionId: String,
    val uri: URI,
    val headers: Map<String, String> = emptyMap(),
    /** Sent with POST if present. */
    val body: String? = null,
    val credential: CredentialRef? = null,
    /** If false, the group is still usable without the answer. */
    val required: Boolean = true,
    /**
     * HTTP statuses that are an answer, to be kept and interpreted. Any other is a failed request.
     *
     * Some sources say "nothing for this window" with an error status. A service that lists one must
     * look at [Retrieval.httpStatus] and at the content before believing it.
     */
    val answers: Set<Int> = setOf(200),
    /**
     * Set only for a distribution with an [Allowance]: the answer goes to disk as it arrives, up to this many bytes.
     * Otherwise it is held in memory, up to the ordinary limit. Not part of what is asked, so not of [key].
     */
    val maxBytes: Long? = null,
    /** What the file must hash to, if known beforehand. Only with [maxBytes]. */
    val sha256: String? = null,
) {
    init {
        require(maxBytes == null || maxBytes in 0..ArtifactSize.CEILING) { "No request may take more than ${ArtifactSize.CEILING} bytes" }
        require(sha256 == null || maxBytes != null && SHA256.matches(sha256)) { "An expected hash is 64 lower-case hexadecimal digits, for a file with an allowance" }
        require(answers.isNotEmpty()) { "A request needs a status that counts as an answer" }
        require(uri.isAbsolute) { "Not an absolute address: $uri" }
        require(uri.rawUserInfo == null) { "Credentials do not belong in an address" }
        headers.keys.find { it.lowercase() in SECRET_HEADERS }?.let {
            throw IllegalArgumentException("Header '$it' carries a secret. Use a CredentialRef")
        }
    }

    /** The same for the same question, so an interrupted run can reuse an answer it already has. */
    val key: String
        get() = stableId(distributionId, uri, headers.toSortedMap(), body, credential?.name)

    private companion object {
        val SHA256 = Regex("[0-9a-f]{64}")
        val SECRET_HEADERS = setOf("authorization", "proxy-authorization", "cookie", "x-api-key", "api-key", "x-auth-token")
    }
}

/** Requests whose answers are interpreted together. */
data class RequestGroup(
    val seriesIds: List<String>,
    val from: LocalDate,
    val to: LocalDate,
    val requests: List<SourceRequest>,
) {
    init {
        require(seriesIds.isNotEmpty() && requests.any { it.required }) { "A group needs a series and a required request" }
        require(from <= to) { "A group cannot end ($to) before it starts ($from)" }
        require(requests.map { it.distributionId }.distinct().size == 1) { "A group must use one distribution" }
    }
}

/** A stored artifact with its bytes, in memory or, if it is large, on disk. */
class Artifact private constructor(val retrieval: Retrieval, val content: Content, private val held: ByteArray?, val scratch: Scratch) {
    constructor(retrieval: Retrieval, bytes: ByteArray) : this(retrieval, BytesContent(bytes), bytes, Scratch.MEMORY)

    /** [scratch] is where a reader may unpack an archive inside the archive. */
    constructor(retrieval: Retrieval, content: Content, scratch: Scratch) : this(retrieval, content, null, scratch)

    /** The whole of it. A large artifact refuses, and has to be read through [content]. */
    val bytes: ByteArray
        get() = held ?: throw IllegalStateException("${retrieval.id} takes ${content.size} bytes: read it as a stream, not whole")

    fun text(): String = bytes.toString(Charsets.UTF_8)
}

/**
 * One reading of one period, before anything has been checked.
 *
 * Holds the same facts as [RecordedRevision] but accepts contradictory ones, so that a bad record can
 * be quarantined and shown as it was read. Whether the source serves the value now or states it as a
 * past edition is said by the claim: OBSERVATION_VALUE or PAST_EDITION_VALUE.
 */
data class ObservationCandidate(
    val seriesId: String,
    val period: ReferencePeriod,
    val value: BigDecimal?,
    val kind: ValueKind,
    val evidence: List<Evidence>,
    val stage: ReleaseStage = ReleaseStage.UNSPECIFIED,
    val missingReason: MissingReason? = if (kind == ValueKind.MISSING) MissingReason.NOT_STATED else null,
    /** Set only if the source itself says which value this one replaced. */
    val replaces: ReplacedValue? = null,
    /** Set only for a value we calculated. */
    val derivation: Derivation? = null,
) {
    /** Throws [IllegalArgumentException] if the facts contradict each other. */
    fun toRevision() = RecordedRevision(seriesId, period, value, kind, evidence, stage, missingReason, derivation)
}

/** "This replaces the earlier figure of [value]", and where the source says so. */
data class ReplacedValue(val value: BigDecimal, val retrievalId: String, val locator: String? = null)

/** The artifacts state everything they have for these periods, so a period without a value is known to be absent. */
data class StatedCoverage(val seriesId: String, val from: LocalDate, val to: LocalDate) {
    init {
        require(from <= to) { "Coverage cannot end ($to) before it starts ($from)" }
    }
}

data class Interpretation(
    val candidates: List<ObservationCandidate>,
    val covers: List<StatedCoverage>,
    /** Records that could not be read at all. */
    val problems: List<Finding> = emptyList(),
    /** What the source says it has already published or modified. Never what it plans to. */
    val notices: List<PublicationNotice> = emptyList(),
    val nextCursor: String? = null,
    /** Registers that the artifacts state in full, so an institution they leave out is no longer listed. */
    val registers: List<RegisterReading> = emptyList(),
)

/** All that [register] says for [period]. [institutions] has every identity that [statements] name. */
data class RegisterReading(
    val register: String,
    val period: ReferencePeriod,
    val institutions: List<Institution>,
    val statements: List<InstitutionStatement>,
) {
    init {
        require(statements.isNotEmpty() && statements.all { it.register == register && it.period == period && it.listed }) { "$register: statements of another register or period, or none" }
    }
}
