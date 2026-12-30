package observatorio.ingestion

import java.time.Duration
import java.time.Instant
import java.time.InstantSource
import kotlinx.coroutines.CancellationException
import observatorio.source.SourceRequest

sealed interface FetchResult {
    /** The server gave one of [SourceRequest.answers]. [headers] has lowercase names and is not filtered. */
    class Answer(
        val status: Int,
        val bytes: ByteArray,
        val headers: Map<String, String> = emptyMap(),
    ) : FetchResult

    /** No answer. If [permanent], asking again will not help until something changes. */
    data class Failure(val message: String, val permanent: Boolean = false, val retryAfter: Duration? = null) : FetchResult
}

/** Performs requests. The only way out to the network. Reports problems as [FetchResult.Failure], never by throwing. */
fun interface Fetcher {
    suspend fun fetch(request: SourceRequest): FetchResult
}

/** Bounds on what one run may do. */
data class FetchLimits(
    /** Between the end of one request to a host and the start of the next. */
    val pause: Duration = Duration.ofSeconds(1),
    val attempts: Int = 3,
    /** Before the first retry. Doubles each time. */
    val backoff: Duration = Duration.ofSeconds(2),
    /** The longest a run waits because a server asked it to. Beyond that the request fails, to be retried later. */
    val longestWait: Duration = Duration.ofSeconds(60),
    /** Requests in one run, counting retries. */
    val requests: Int = 500,
    /** Once a run is this old it makes no more requests. */
    val runTime: Duration = Duration.ofHours(2),
    /** After this many requests in a row have failed, retries included, a host is left alone for the rest of the run. */
    val failuresPerHost: Int = 3,
) {
    init {
        require(attempts > 0 && requests > 0 && failuresPerHost > 0) { "Limits must allow at least one request" }
    }
}

/** Adds pacing, bounded retries and a budget to [delegate]. Make a new one for each run. */
class BoundedFetcher(
    private val delegate: Fetcher,
    private val limits: FetchLimits,
    private val clock: InstantSource,
    private val events: EventLog = EventLog.None,
    private val sleep: suspend (Duration) -> Unit = { kotlinx.coroutines.delay(it.toMillis()) },
) : Fetcher {
    private class Host(var lastRequestAt: Instant? = null, var failures: Int = 0)

    private val deadline = clock.instant() + limits.runTime
    private val hosts = mutableMapOf<String, Host>()
    private var requests = 0

    override suspend fun fetch(request: SourceRequest): FetchResult {
        val host = hosts.getOrPut(request.uri.host.orEmpty()) { Host() }
        if (host.failures >= limits.failuresPerHost) return FetchResult.Failure("${request.uri.host} failed repeatedly in this run")
        var backoff = limits.backoff
        for (attempt in 1..limits.attempts) {
            if (requests >= limits.requests) return FetchResult.Failure("The run's budget of ${limits.requests} requests is used up")
            pace(host)
            if (clock.instant() >= deadline) return FetchResult.Failure("The run's time of ${limits.runTime} is used up")
            requests++
            val started = clock.instant()
            val result = try {
                delegate.fetch(request)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                FetchResult.Failure("${e.javaClass.simpleName}: ${e.message}")
            }
            host.lastRequestAt = clock.instant()
            events.record(
                "request",
                mapOf("url" to request.uri, "attempt" to attempt, "millis" to Duration.between(started, clock.instant()).toMillis()) +
                    when (result) {
                        is FetchResult.Answer -> mapOf("status" to result.status, "bytes" to result.bytes.size)
                        is FetchResult.Failure -> mapOf("failure" to result.message, "permanent" to result.permanent)
                    },
            )
            if (result is FetchResult.Answer || result is FetchResult.Failure && result.permanent) {
                host.failures = 0
                return result
            }
            val wait = maxOf(backoff, (result as FetchResult.Failure).retryAfter ?: Duration.ZERO)
            if (attempt == limits.attempts || wait > limits.longestWait) {
                host.failures++
                return result
            }
            sleep(wait)
            backoff = backoff.multipliedBy(2)
        }
        error("unreachable")
    }

    private suspend fun pace(host: Host) {
        val ready = (host.lastRequestAt ?: return) + limits.pause
        val now = clock.instant()
        // Never longer than the pause itself, even if the clock went back.
        if (now < ready) sleep(minOf(Duration.between(now, ready), limits.pause))
    }
}
