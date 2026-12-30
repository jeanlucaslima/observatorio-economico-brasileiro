package observatorio.ingestion

import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.time.InstantSource
import java.time.temporal.ChronoUnit
import java.util.UUID
import observatorio.knowledge.Distribution
import observatorio.knowledge.Retrieval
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
    /** Throws [AnotherWriter] if an ingestion or another capture is going on. One failure does not stop the rest. */
    suspend fun run(distribution: Distribution, actor: String, requests: List<CaptureRequest>): List<CaptureResult> = store.exclusively {
        val held = store.acquired(distribution.datasetId).filter { it.retrieval.distributionId == distribution.id }
            .mapTo(mutableSetOf()) { it.retrieval.contentSha256 }
        requests.map { asked ->
            val request = SourceRequest(distribution.id, asked.uri)
            val result = when (val answer = fetcher.fetch(request)) {
                is FetchResult.Failure -> CaptureResult.NotKept(asked.uri, answer.message)
                is FetchResult.Answer -> {
                    val local = asked.uri.scheme == "file"
                    val now = clock.instant().truncatedTo(ChronoUnit.MICROS)
                    val retrieval = Retrieval(
                        UUID.randomUUID().toString(), distribution.datasetId, distribution.id, now, asked.uri.toString(), artifacts.put(answer.bytes),
                        answer.headers["content-type"], answer.bytes.size.toLong(), retained = true, httpStatus = answer.status.takeUnless { local },
                        responseHeaders = answer.headers.filterKeys { it in Retrieval.KEPT_HEADERS },
                    )
                    val acquisition = Acquisition(
                        retrieval.id, actor, asked.acquiredAt?.takeIf { local } ?: now, asked.sourcePage, asked.originUrl?.takeIf { local },
                        asked.fileName ?: asked.uri.path?.substringAfterLast('/')?.takeIf { it.isNotBlank() }, asked.note,
                    )
                    try {
                        store.record(retrieval, request.key, acquisition)
                        CaptureResult.Kept(asked.uri, retrieval, seenBefore = !held.add(retrieval.contentSha256))
                    } catch (e: IllegalArgumentException) {
                        CaptureResult.NotKept(asked.uri, e.message ?: e.toString())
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
            result
        }
    }
}

/**
 * Reads `file` requests: what a person or an agent downloaded and put under [inbox].
 *
 * Nothing outside [inbox] can be read, whatever the address says, and the size limit is that of a download.
 */
class FileFetcher(private val inbox: Path, private val maxBytes: Int = 32 * 1024 * 1024) : Fetcher {
    override suspend fun fetch(request: SourceRequest): FetchResult {
        if (request.uri.scheme != "file") return FetchResult.Failure("Not a file: ${request.uri}", permanent = true)
        return try {
            val file = Path.of(request.uri).toRealPath()
            when {
                !Files.isDirectory(inbox) || !file.startsWith(inbox.toRealPath()) -> FetchResult.Failure("Only files under $inbox can be read: ${request.uri}", permanent = true)
                !Files.isRegularFile(file) -> FetchResult.Failure("Not a regular file: ${request.uri}", permanent = true)
                Files.size(file) > maxBytes -> FetchResult.Failure("The file is larger than $maxBytes bytes", permanent = true)
                else -> FetchResult.Answer(200, Files.readAllBytes(file))
            }
        } catch (e: java.io.IOException) {
            FetchResult.Failure("${e.javaClass.simpleName}: ${e.message ?: "no details"}", permanent = true)
        } catch (e: IllegalArgumentException) {
            FetchResult.Failure("Not a usable file address: ${request.uri}", permanent = true)
        }
    }
}

/** Sends `file` requests to [files] and everything else to [network]. */
class RoutingFetcher(private val network: Fetcher, private val files: Fetcher) : Fetcher {
    override suspend fun fetch(request: SourceRequest) = if (request.uri.scheme == "file") files.fetch(request) else network.fetch(request)
}
