package observatorio.ingestion

import java.io.IOException
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.HttpResponse.BodySubscriber
import java.net.http.HttpResponse.BodySubscribers
import java.nio.ByteBuffer
import java.time.Duration
import java.time.Instant
import java.time.InstantSource
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.ExecutionException
import java.util.concurrent.Flow
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import observatorio.source.SourceRequest

/**
 * One request over HTTPS, with a limit on time and size. No retries: see [BoundedFetcher].
 *
 * Plain HTTP is refused except to this machine, for tests. Credentials are not supported yet.
 */
class HttpFetcher(
    private val timeout: Duration = Duration.ofSeconds(60),
    private val maxBytes: Int = 32 * 1024 * 1024,
    private val clock: InstantSource = InstantSource.system(),
) : Fetcher {
    private val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).followRedirects(HttpClient.Redirect.NORMAL).build()

    override suspend fun fetch(request: SourceRequest): FetchResult {
        val local = request.uri.scheme == "http" && request.uri.host in setOf("localhost", "127.0.0.1")
        if (request.uri.scheme != "https" && !local) return FetchResult.Failure("Only https is allowed: ${request.uri}", permanent = true)
        if (request.credential != null) return FetchResult.Failure("Credentials are not supported yet", permanent = true)
        val http = HttpRequest.newBuilder(request.uri).timeout(timeout).apply {
            request.headers.forEach { (name, value) -> header(name, value) }
            request.body?.let { POST(HttpRequest.BodyPublishers.ofString(it)) }
        }.build()
        return try {
            read(request, runInterruptible(Dispatchers.IO) { send(http) })
        } catch (e: TooLarge) {
            FetchResult.Failure("The answer is larger than $maxBytes bytes", permanent = true)
        } catch (e: IOException) {
            // A certificate we cannot trust stays untrusted however often we ask. Checking is never turned off.
            FetchResult.Failure("${e.javaClass.simpleName}: ${e.message ?: "no details"}", permanent = isCertificateFailure(e))
        }
    }

    private fun send(request: HttpRequest): HttpResponse<ByteArray> {
        // The request's own timeout ends with the headers. This one covers the body too.
        val pending = client.sendAsync(request) { LimitedBody(maxBytes) }
        try {
            return pending.get(timeout.toMillis(), TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            throw IOException("No complete answer within $timeout")
        } catch (e: ExecutionException) {
            throw generateSequence<Throwable>(e) { it.cause }.firstOrNull { it is TooLarge } ?: e.cause as? IOException ?: IOException(e.cause)
        } finally {
            pending.cancel(true)
        }
    }

    private fun read(request: SourceRequest, response: HttpResponse<ByteArray>): FetchResult {
        val headers = response.headers().map().entries.associate { it.key.lowercase() to it.value.first() }
        val bytes = response.body()
        val declared = headers["content-length"]?.toLongOrNull()
        val status = response.statusCode()
        return when {
            declared != null && declared != bytes.size.toLong() -> FetchResult.Failure("Cut short: got ${bytes.size} of $declared bytes")
            status in request.answers -> FetchResult.Answer(status, bytes, headers)
            else -> FetchResult.Failure(
                "HTTP $status: ${bytes.toString(Charsets.UTF_8).take(300)}",
                permanent = status !in TRANSIENT && status < 500,
                retryAfter = headers["retry-after"]?.let(::parseRetryAfter),
            )
        }
    }

    private fun parseRetryAfter(value: String): Duration? =
        value.trim().toLongOrNull()?.let(Duration::ofSeconds)
            ?: parseHttpDate(value)?.let { Duration.between(clock.instant(), it) }?.takeUnless { it.isNegative }

    private class TooLarge : IOException()

    private class LimitedBody(private val limit: Int) : BodySubscriber<ByteArray> {
        private val all = BodySubscribers.ofByteArray()
        private lateinit var subscription: Flow.Subscription
        private var size = 0L

        override fun getBody() = all.body

        override fun onSubscribe(subscription: Flow.Subscription) {
            this.subscription = subscription
            all.onSubscribe(subscription)
        }

        override fun onNext(item: List<ByteBuffer>) {
            size += item.sumOf { it.remaining() }
            if (size > limit) {
                subscription.cancel()
                all.onError(TooLarge())
            } else {
                all.onNext(item)
            }
        }

        override fun onError(throwable: Throwable) = all.onError(throwable)

        override fun onComplete() = all.onComplete()
    }

    private companion object {
        val TRANSIENT = setOf(408, 425, 429)
    }
}

/** True if [failure] came from a certificate that could not be verified, and not from the connection. */
internal fun isCertificateFailure(failure: Throwable): Boolean =
    generateSequence(failure) { it.cause }.take(20).any { it is java.security.cert.CertificateException || it is java.security.cert.CertPathValidatorException }

/** Reads a date as HTTP headers write it, or gives null. */
internal fun parseHttpDate(value: String): Instant? =
    runCatching { ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant() }.getOrNull()
