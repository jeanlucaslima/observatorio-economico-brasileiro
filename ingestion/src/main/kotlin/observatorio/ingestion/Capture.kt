package observatorio.ingestion

import java.net.URI
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.time.Instant
import java.time.InstantSource
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import observatorio.knowledge.Distribution
import observatorio.knowledge.Retrieval
import observatorio.source.Allowance
import observatorio.source.SourceRequest

/** A file to keep, and how it was found. [uri] is `https` for a download, or `file` for bytes already on this machine. */
data class CaptureRequest(
    val uri: URI,
    val sourcePage: String? = null,
    val fileName: String? = null,
    /** Where a local file was downloaded from. */
    val originUrl: String? = null,
    /** When the actor obtained a local file, if not just now. */
    val acquiredAt: Instant? = null,
    val note: String? = null,
    /** What the file must hash to, if known beforehand. Anything else is not kept. */
    val sha256: String? = null,
)

sealed interface CaptureResult {
    val uri: URI

    /** [seenBefore] is true if this distribution already holds the same bytes. */
    data class Kept(override val uri: URI, val retrieval: Retrieval, val seenBefore: Boolean) : CaptureResult

    data class NotKept(override val uri: URI, val reason: String) : CaptureResult
}

/**
 * Keeps files as they are, without reading them: the bytes, their hash and how they were acquired.
 *
 * For files that a publisher overwrites before a parser exists, and for what a person or an agent downloaded.
 * Nothing here becomes an observation. A kept artifact waits, unclaimed, until a source service interprets it.
 */
class Capture(
    private val store: IngestionStore,
    private val artifacts: ArtifactStore,
    private val fetcher: Fetcher,
    private val clock: InstantSource = InstantSource.system(),
    private val events: EventLog = EventLog.None,
) {
    /**
     * With an [allowance] the files are large, so each is downloaded first, while others may write, and the lock is taken
     * only to record it. If another run holds it at that moment the file stays downloaded, and the next capture of the
     * same address finishes it.
     *
     * Without one, all is done under the lock. Throws [AnotherWriter] if an ingestion or another capture is going on. One failure does not stop the rest. */
    suspend fun run(distribution: Distribution, actor: String, requests: List<CaptureRequest>, allowance: Allowance? = null): List<CaptureResult> =
        if (allowance == null) store.exclusively { requests.map { capture(distribution, actor, it, null) { block -> block() } } }
        else requests.map { asked -> capture(distribution, actor, asked, allowance) { block -> store.exclusively(block) } }

    private suspend fun capture(
        distribution: Distribution, actor: String, asked: CaptureRequest, allowance: Allowance?, locked: suspend (suspend () -> CaptureResult) -> CaptureResult,
    ): CaptureResult {
        val request = SourceRequest(distribution.id, asked.uri)
        val result = when (val answer = fetch(request, asked, distribution, allowance)) {
            is FetchResult.Failure -> CaptureResult.NotKept(asked.uri, answer.message)
            is FetchResult.Answer ->
                if (asked.sha256 != null && asked.sha256 != answer.sha256) CaptureResult.NotKept(asked.uri, "The file hashes to ${answer.sha256}, not to the ${asked.sha256} expected")
                else locked { keep(distribution, actor, asked, request, answer) { artifacts.put(answer.bytes) } }
            is FetchResult.Spooled -> answer.file.use { file ->
                try {
                    locked {
                        keep(distribution, actor, asked, request, answer) {
                            artifacts.adopt(file.path, file.sha256)
                            file.discard()
                        }
                    }
                } catch (e: AnotherWriter) {
                    CaptureResult.NotKept(asked.uri, "Downloaded, but not recorded: ${e.message}. Capture it again later, and only its last byte is asked for")
                }
            }
        }
        events.record(
            "raw-capture",
            mapOf("distribution" to distribution.id, "url" to asked.uri, "actor" to actor) + when (result) {
                is CaptureResult.Kept -> mapOf("retrieval" to result.retrieval.id, "sha256" to result.retrieval.contentSha256, "bytes" to result.retrieval.byteCount, "seenBefore" to result.seenBefore)
                is CaptureResult.NotKept -> mapOf("failure" to result.reason)
            },
        )
        return result
    }

    private suspend fun fetch(request: SourceRequest, asked: CaptureRequest, distribution: Distribution, allowance: Allowance?): FetchResult {
        if (allowance == null) return fetcher.fetch(request)
        val left = allowance.inAll - store.heldBytes(distribution.datasetId, distribution.id)
        if (left <= 0) return FetchResult.Failure("The files kept of ${distribution.id} already take the ${allowance.inAll} bytes allowed", permanent = true)
        return fetcher.fetch(request.copy(maxBytes = minOf(allowance.perFile, left), sha256 = asked.sha256))
    }

    /** The artifact first, then the row that names it. [store] makes the bytes durable. */
    private suspend fun keep(
        distribution: Distribution, actor: String, asked: CaptureRequest, request: SourceRequest, answer: FetchResult.Served, store: suspend () -> Unit,
    ): CaptureResult {
        val local = asked.uri.scheme == "file"
        val now = clock.instant().truncatedTo(ChronoUnit.MICROS)
        val retrieval = Retrieval(
            UUID.randomUUID().toString(), distribution.datasetId, distribution.id, now, asked.uri.toString(), answer.sha256,
            answer.headers["content-type"], answer.size, retained = true, httpStatus = answer.status.takeUnless { local },
            responseHeaders = answer.headers.filterKeys { it in Retrieval.KEPT_HEADERS },
        )
        val acquisition = Acquisition(
            retrieval.id, actor, asked.acquiredAt?.takeIf { local } ?: now, asked.sourcePage, asked.originUrl?.takeIf { local },
            asked.fileName ?: asked.uri.path?.substringAfterLast('/')?.takeIf { it.isNotBlank() }, asked.note,
        )
        return try {
            checkAcquisition(retrieval, acquisition)
            val seenBefore = this.store.acquired(distribution.datasetId).any { it.retrieval.distributionId == distribution.id && it.retrieval.contentSha256 == answer.sha256 }
            store()
            this.store.record(retrieval, request.key, acquisition)
            CaptureResult.Kept(asked.uri, retrieval, seenBefore)
        } catch (e: IllegalArgumentException) {
            CaptureResult.NotKept(asked.uri, e.message ?: e.toString())
        }
    }
}

/** Bytes of all the different files we keep of a distribution. */
internal suspend fun IngestionStore.heldBytes(datasetId: String, distributionId: String): Long {
    val read = groups(datasetId).filter { it.distributionId == distributionId }.flatMap { it.retrievalIds }.toSet()
    val kept = acquired(datasetId).map { it.retrieval }.filter { it.distributionId == distributionId }
    return (kept + retrievalsById(read).values).distinctBy { it.contentSha256 }.sumOf { it.byteCount ?: 0 }
}

/**
 * Reads `file` requests: what a person or an agent downloaded and put under [inbox].
 *
 * Nothing outside [inbox] can be read, whatever the address says, and the size limit is that of a download. A large file is
 * copied to [spool] in pieces, and the one in the inbox stays.
 */
class FileFetcher(private val inbox: Path, private val maxBytes: Int = 32 * 1024 * 1024, private val spool: Spool? = null) : Fetcher {
    override suspend fun fetch(request: SourceRequest): FetchResult {
        if (request.uri.scheme != "file") return FetchResult.Failure("Not a file: ${request.uri}", permanent = true)
        return try {
            val file = Path.of(request.uri).toRealPath()
            when {
                !Files.isDirectory(inbox) || !file.startsWith(inbox.toRealPath()) -> FetchResult.Failure("Only files under $inbox can be read: ${request.uri}", permanent = true)
                !Files.isRegularFile(file) -> FetchResult.Failure("Not a regular file: ${request.uri}", permanent = true)
                request.maxBytes != null -> copy(file, request, request.maxBytes!!)
                Files.size(file) > maxBytes -> FetchResult.Failure("The file is larger than $maxBytes bytes", permanent = true)
                else -> FetchResult.Answer(200, Files.readAllBytes(file))
            }
        } catch (e: java.io.IOException) {
            FetchResult.Failure("${e.javaClass.simpleName}: ${e.message ?: "no details"}", permanent = true)
        } catch (e: IllegalArgumentException) {
            FetchResult.Failure("Not a usable file address: ${request.uri}", permanent = true)
        }
    }

    private suspend fun copy(file: Path, request: SourceRequest, limit: Long): FetchResult = runInterruptible(Dispatchers.IO) {
        val spool = spool ?: return@runInterruptible FetchResult.Failure("There is nowhere to put a large file", permanent = true)
        val part = spool.begin(request.key, request.uri.toString(), limit)
        var given = false
        try {
            FileChannel.open(file, StandardOpenOption.READ).use { source ->
                val size = source.size()
                part.startOver(null, size)
                val buffer = ByteBuffer.allocate(1 shl 20)
                while (source.read(buffer) >= 0) {
                    part.write(buffer.flip())
                    buffer.clear()
                }
                if (part.size != size) throw java.io.IOException("${request.uri} changed while it was read")
            }
            val copied = part.finish()
            if (request.sha256 != null && copied.sha256 != request.sha256) {
                FetchResult.Failure("The file hashes to ${copied.sha256}, not to the ${request.sha256} expected", permanent = true)
            } else {
                given = true
                FetchResult.Spooled(200, copied)
            }
        } finally {
            // A copy is made again sooner than it is gone on with.
            if (!given) part.discard()
        }
    }
}

/** Sends `file` requests to [files] and everything else to [network]. */
class RoutingFetcher(private val network: Fetcher, private val files: Fetcher) : Fetcher {
    override suspend fun fetch(request: SourceRequest) = if (request.uri.scheme == "file") files.fetch(request) else network.fetch(request)
}
