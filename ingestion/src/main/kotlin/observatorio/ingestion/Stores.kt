package observatorio.ingestion

import java.nio.file.Path
import java.time.Instant
import java.time.LocalDate
import observatorio.knowledge.CatalogReader
import observatorio.knowledge.Check
import observatorio.knowledge.Commit
import observatorio.knowledge.Dataset
import observatorio.knowledge.Distribution
import observatorio.knowledge.Evidence
import observatorio.knowledge.Finding
import observatorio.knowledge.Indicator
import observatorio.knowledge.Institution
import observatorio.knowledge.InstitutionReader
import observatorio.knowledge.InstitutionStatement
import observatorio.knowledge.Interpreter
import observatorio.knowledge.Methodology
import observatorio.knowledge.ModificationDateMeaning
import observatorio.knowledge.ObservationLog
import observatorio.knowledge.ObservationReader
import observatorio.knowledge.PublicationNotice
import observatorio.knowledge.QuarantinedRecord
import observatorio.knowledge.RecordedRevision
import observatorio.knowledge.ReferencePeriod
import observatorio.knowledge.Retrieval
import observatorio.knowledge.Series
import observatorio.knowledge.Source
import observatorio.source.Content

/** Keeps artifact bytes under their SHA-256. Bytes are never changed or removed. */
interface ArtifactStore {
    /** Returns the hash once the bytes are durable. Storing the same bytes again has no effect. */
    suspend fun put(bytes: ByteArray): String

    /** Returns the bytes, or null if they are not here. Throws [CorruptArtifact] if they no longer match the hash. */
    suspend fun get(sha256: String): ByteArray?

    /**
     * Takes [file], which is complete and flushed, by moving it: afterwards it is an artifact, or still where it was.
     * Throws [CorruptArtifact], taking nothing, if it does not hash to [sha256]. It must be on the store's filesystem.
     */
    suspend fun adopt(file: Path, sha256: String)

    /** The bytes without holding or checking them, or null if they are not here. Ask [check] first. */
    suspend fun content(sha256: String): Content?

    /** Reads all the bytes again, in small pieces. */
    suspend fun check(sha256: String): ArtifactCondition
}

enum class ArtifactCondition { INTACT, DAMAGED, MISSING }

class CorruptArtifact(sha256: String) : IllegalStateException("Stored bytes no longer match $sha256")

data class CatalogEntries(
    val sources: List<Source> = emptyList(),
    val datasets: List<Dataset> = emptyList(),
    val distributions: List<Distribution> = emptyList(),
    val indicators: List<Indicator> = emptyList(),
    val methodologies: List<Methodology> = emptyList(),
    val series: List<Series> = emptyList(),
)

interface CatalogWriter {
    /**
     * Adds entries, or updates the descriptions of existing ones. All or nothing.
     *
     * Rejects changes to what an entry is: a series' unit, for example, or a dataset's publisher.
     */
    suspend fun register(entries: CatalogEntries)
}

data class NewRevision(val id: String, val revision: RecordedRevision)

data class NewEvidence(val revisionId: String, val evidence: Evidence)

data class Retraction(val revisionId: String, val reason: String)

/** Everything one interpretation adds, published together or not at all. */
data class PublicationBatch(
    /** The same for the same work, so repeating a commit after a crash has no effect. */
    val id: String,
    val datasetId: String,
    val interpreter: Interpreter,
    val executionId: String? = null,
    /** The [RetrievalGroup] this concludes, if any. */
    val groupId: String? = null,
    val revisions: List<NewRevision> = emptyList(),
    /** For revisions of earlier commits only. */
    val evidence: List<NewEvidence> = emptyList(),
    val retractions: List<Retraction> = emptyList(),
    val modificationDateMeaning: ModificationDateMeaning? = null,
    val checks: List<Check> = emptyList(),
    val notices: List<PublicationNotice> = emptyList(),
    val findings: List<Finding> = emptyList(),
    val quarantine: List<QuarantinedRecord> = emptyList(),
    /** Where to resume, by distribution, for sources that can only be followed with a cursor. */
    val cursors: Map<String, String> = emptyMap(),
    /** Identities that [statements] need. Those already known are left as they are. */
    val institutions: List<Institution> = emptyList(),
    val statements: List<InstitutionStatement> = emptyList(),
)

sealed interface CommitResult {
    data class Committed(val commit: Commit) : CommitResult

    /** This batch had already been committed. Nothing was added. */
    data class AlreadyCommitted(val commit: Commit) : CommitResult

    /** Someone else committed to the dataset first. Nothing was added. */
    data class Stale(val head: Long) : CommitResult
}

/** The only way to publish. A batch becomes visible as a whole or never. */
interface KnowledgeWriter {
    /** The sequence of the dataset's latest commit, or 0. */
    suspend fun head(datasetId: String): Long

    /**
     * Publishes [batch] if the dataset's head is still [basedOn]. Throws [IllegalArgumentException],
     * adding nothing, if the batch contradicts itself or refers to something unknown.
     *
     * The commit is dated [now], or just after the previous commit if the clock went backwards.
     */
    suspend fun commit(batch: PublicationBatch, basedOn: Long, now: Instant): CommitResult
}

/** The raw log, for deciding what new evidence means. */
interface LogReader {
    /** Ordered by period. Contains only periods that have revisions. */
    suspend fun logs(seriesId: String, from: LocalDate? = null, to: LocalDate? = null): Map<ReferencePeriod, ObservationLog>
}

/** Artifacts fetched together, ready to be interpreted. Closed only once every required one is stored. */
data class RetrievalGroup(
    val id: String,
    val datasetId: String,
    val distributionId: String,
    val serviceId: String,
    val seriesIds: List<String>,
    val from: LocalDate,
    val to: LocalDate,
    val capturedAt: Instant,
    val retrievalIds: List<String>,
)

interface RetrievalLog {
    /** [requestKey] identifies the request, so an interrupted run can reuse the artifact. */
    suspend fun record(retrieval: Retrieval, requestKey: String)

    /** The latest artifact for each request since [since] that no group has claimed yet. */
    suspend fun unclaimed(requestKeys: Set<String>, since: Instant): Map<String, Retrieval>

    suspend fun close(group: RetrievalGroup)

    /** In capture order. */
    suspend fun groups(datasetId: String): List<RetrievalGroup>

    /** Groups no commit has concluded, in capture order. */
    suspend fun uninterpretedGroups(datasetId: String): List<RetrievalGroup>
}

/**
 * How an artifact came to be here when no connector planned its request: a file kept before anything can
 * read it, or one that a person or an agent downloaded. The bytes, their hash and the moment this system first
 * held them belong to the [Retrieval].
 */
data class Acquisition(
    val retrievalId: String,
    /** Who obtained the bytes: `engine` for our own fetcher, otherwise a person or an agent. */
    val actor: String,
    /** When the actor obtained them, as the actor says. Never after the retrieval. */
    val acquiredAt: Instant,
    /** The page that led to the file. */
    val sourcePage: String? = null,
    /** Where the bytes were downloaded from, when the retrieval's own address is a local file. */
    val originUrl: String? = null,
    val fileName: String? = null,
    val note: String? = null,
) {
    init {
        require(actor.isNotBlank()) { "An acquisition needs an actor" }
    }
}

/** An acquired artifact. [claimed] is false while no retrieval group has taken it, so nothing has interpreted it. */
data class Acquired(val retrieval: Retrieval, val acquisition: Acquisition, val claimed: Boolean)

interface AcquisitionLog {
    /** Records the artifact and how it was acquired, together or not at all. */
    suspend fun record(retrieval: Retrieval, requestKey: String, acquisition: Acquisition)

    /** Oldest first. */
    suspend fun acquired(datasetId: String): List<Acquired>
}

enum class AttemptOutcome {
    SUCCEEDED,

    /** May work later: offline, timeout, server error, damaged response. */
    FAILED,

    /** Will not work until something changes: missing permission, unknown address. */
    REFUSED,
}

/** One try at fetching a window, whatever came of it. */
data class Attempt(
    val datasetId: String,
    val distributionId: String,
    val seriesIds: List<String>,
    val from: LocalDate,
    val to: LocalDate,
    val at: Instant,
    val outcome: AttemptOutcome,
    val serviceVersion: String,
    val message: String? = null,
    val retryAt: Instant? = null,
) {
    fun overlaps(series: Collection<String>, from: LocalDate, to: LocalDate) =
        this.from <= to && from <= this.to && series.any { it in seriesIds }
}

interface AttemptLog {
    suspend fun record(attempt: Attempt)

    /** Oldest first. */
    suspend fun attempts(datasetId: String): List<Attempt>
}

/** What earlier commits say about how far synchronization has got. */
interface SyncStateReader {
    suspend fun checks(seriesId: String): List<Check>

    suspend fun notices(seriesId: String): List<PublicationNotice>

    suspend fun cursor(distributionId: String): String?
}

enum class ExecutionOutcome { SUCCEEDED, PARTIAL, FAILED }

/** What one run did, for people. Synchronization never reads it. */
data class Execution(
    val id: String,
    val serviceId: String,
    val trigger: String,
    val startedAt: Instant,
    /** Null while running, and for good if the run was interrupted. */
    val finishedAt: Instant? = null,
    val outcome: ExecutionOutcome? = null,
    val requested: List<String> = emptyList(),
    val counts: Map<String, Int> = emptyMap(),
    val missing: List<String> = emptyList(),
    val conditions: Map<String, String> = emptyMap(),
)

interface ExecutionLog {
    suspend fun open(execution: Execution)

    suspend fun finish(execution: Execution)

    /** Newest first. */
    suspend fun executions(limit: Int = 50): List<Execution>
}

/** A finding or quarantined record, with the commit that recorded it. */
data class Recorded<T>(val item: T, val commit: Commit)

interface QualityReader {
    /** Oldest first. */
    suspend fun findings(datasetId: String): List<Recorded<Finding>>

    /** Oldest first. */
    suspend fun quarantine(datasetId: String): List<Recorded<QuarantinedRecord>>
}

/** Thrown when another run is already writing. */
class AnotherWriter : IllegalStateException("Another ingestion is already running against this store")

interface WriterLock {
    /**
     * Runs [block] while no other writer can. Throws [AnotherWriter] at once if there is one.
     *
     * The lock ends with the process holding it, however that ends. [KnowledgeWriter.commit] still
     * detects a stale writer, in case the lock was lost on the way.
     */
    suspend fun <T> exclusively(block: suspend () -> T): T
}

/** Everything ingestion needs from one database. */
interface IngestionStore :
    CatalogReader, CatalogWriter, ObservationReader, KnowledgeWriter, LogReader, RetrievalLog, AcquisitionLog, AttemptLog,
    SyncStateReader, ExecutionLog, QualityReader, InstitutionReader, WriterLock
