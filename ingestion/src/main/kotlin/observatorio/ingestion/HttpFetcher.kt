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
 * An answer is held in memory, unless the request has a [SourceRequest.maxBytes]: then it goes to [spool] as it
 * arrives. A download that is cut leaves what it got, and the next try of the same request asks for the rest if the
 * source gave a way to tell that the file is still the same.
 *
 * Plain HTTP is refused except to this machine, for tests. Credentials are not supported yet.
 */
class HttpFetcher(
    private val timeout: Duration = Duration.ofSeconds(60),
    private val maxBytes: Int = 32 * 1024 * 1024,
    private val clock: InstantSource = InstantSource.system(),
    private val spool: Spool? = null,
    /** How long a large file may arrive without a single byte. */
    private val stall: Duration = Duration.ofSeconds(60),
    /** Bytes per second that a large file must reach on average, or it would hold the run for hours. */
    private val slowest: Long = 128 * 1024,
) : Fetcher {
    private val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).followRedirects(HttpClient.Redirect.NORMAL).build()

    override suspend fun fetch(request: SourceRequest): FetchResult {
        val local = request.uri.scheme == "http" && request.uri.host in setOf("localhost", "127.0.0.1")
        if (request.uri.scheme != "https" && !local) return FetchResult.Failure("Only https is allowed: ${request.uri}", permanent = true)
        if (request.credential != null) return FetchResult.Failure("Credentials are not supported yet", permanent = true)
        if (request.maxBytes != null) return fetchLarge(request, request.maxBytes!!)
        return try {
            read(request, runInterruptible(Dispatchers.IO) { send(asked(request).build()) })
        } catch (e: TooLarge) {
            FetchResult.Failure("The answer is larger than $maxBytes bytes", permanent = true)
        } catch (e: IOException) {
            // A certificate we cannot trust stays untrusted however often we ask. Checking is never turned off.
            FetchResult.Failure("${e.javaClass.simpleName}: ${e.message ?: "no details"}", permanent = isCertificateFailure(e))
        }
    }

    private fun asked(request: SourceRequest) = HttpRequest.newBuilder(request.uri).timeout(timeout).apply {
        request.headers.forEach { (name, value) -> header(name, value) }
        request.body?.let { POST(HttpRequest.BodyPublishers.ofString(it)) }
    }

    // Large files

    private suspend fun fetchLarge(request: SourceRequest, limit: Long): FetchResult {
        val spool = spool ?: return FetchResult.Failure("There is nowhere to put a large file", permanent = true)
        return try {
            runInterruptible(Dispatchers.IO) {
                val part = spool.begin(request.key, request.uri.toString(), limit)
                var given = false
                try {
                    download(request, part, limit).also { given = it is FetchResult.Spooled }
                } finally {
                    if (!given) part.close()
                }
            }
        } catch (e: TooLarge) {
            FetchResult.Failure("The answer is larger than $limit bytes", permanent = true)
        } catch (e: NoRoom) {
            FetchResult.Failure(e.message!!, permanent = true)
        } catch (e: IOException) {
            FetchResult.Failure("${e.javaClass.simpleName}: ${e.message ?: "no details"}", permanent = isCertificateFailure(e))
        }
    }

    private fun download(request: SourceRequest, part: Spool.Part, limit: Long): FetchResult {
        // What a body asks for has no address of its own that a validator could speak for.
        val resume = part.resume?.takeIf { request.body == null }
        val http = asked(request).apply { resume?.let { header("Range", "bytes=${it.offset}-").header("If-Range", it.validator) } }.build()
        val progress = Progress()
        val pending = client.sendAsync(http) { info ->
            val headers = info.headers().map().entries.associate { it.key.lowercase() to it.value.first() }
            val length = headers["content-length"]?.toLongOrNull()
            try {
                when {
                    info.statusCode() == 200 && 200 in request.answers -> {
                        part.startOver(validator(headers), length)
                        ToDisk(part, progress)
                    }
                    info.statusCode() == 206 && resume != null -> {
                        part.goOn(confirmed(headers, resume))
                        ToDisk(part, progress)
                    }
                    else -> LimitedBody(minOf(maxBytes.toLong(), limit).toInt())
                }
            } catch (e: IOException) {
                Refused(e)
            }
        }
        val started = System.nanoTime()
        val response = try {
            progress.await(pending, started)
            pending.get()
        } catch (e: ExecutionException) {
            val cause = generateSequence<Throwable>(e) { it.cause }.firstOrNull { it is TooLarge || it is NoRoom || it is NotTheSame } ?: e.cause as? IOException ?: IOException(e.cause)
            // Neither can be gone on with. Anything else can.
            if (cause is TooLarge || cause is NotTheSame) part.discard()
            throw cause
        } finally {
            pending.cancel(true)
        }

        val bytes = response.body()
        if (bytes != null) {
            // The part no longer fits what the source has.
            if (response.statusCode() == 416 && resume != null) {
                part.discard()
                return FetchResult.Failure("HTTP 416: the source has nothing after byte ${resume.offset}, so the download starts over")
            }
            return read(request, response)
        }
        val headers = response.headers().map().entries.associate { it.key.lowercase() to it.value.first() }
        val total = if (response.statusCode() == 206) confirmed(headers, resume!!) else headers["content-length"]?.toLongOrNull()
        if (total != null && part.size != total) {
            if (part.size > total) part.discard()
            return FetchResult.Failure("Cut short: got ${part.size} of $total bytes")
        }
        val file = part.finish()
        if (request.sha256 != null && file.sha256 != request.sha256) {
            file.discard()
            return FetchResult.Failure("The file hashes to ${file.sha256}, not to the ${request.sha256} expected", permanent = true)
        }
        return FetchResult.Spooled(response.statusCode(), file, headers)
    }

    /** The whole length, if this is the rest of the very file we have the start of. */
    private fun confirmed(headers: Map<String, String>, resume: Spool.Resume): Long {
        val (from, to, total) = CONTENT_RANGE.matchEntire(headers["content-range"].orEmpty().trim())?.destructured
            ?: throw NotTheSame("The source did not say which part it sent")
        val same = from.toLongOrNull() == resume.offset && total.toLongOrNull() != null && to.toLongOrNull() == total.toLong() - 1 &&
            (resume.total == null || resume.total == total.toLong()) && (validator(headers) ?: resume.validator) == resume.validator
        if (!same) throw NotTheSame("The source sent another part, or of another file")
        return total.toLong()
    }

    /** What can prove later that the file is still the same byte for byte: a strong tag, or a date well before the answer's own. */
    private fun validator(headers: Map<String, String>): String? {
        headers["etag"]?.let { tag -> return tag.takeIf { it.startsWith("\"") } }
        val modified = headers["last-modified"] ?: return null
        val made = headers["date"]?.let(::parseHttpDate) ?: return null
        return modified.takeIf { text -> parseHttpDate(text)?.let { it.plusSeconds(60) <= made } == true }
    }

    private class NotTheSame(message: String) : IOException(message)

    /** Says whether a large file still arrives fast enough. */
    private inner class Progress {
        @Volatile
        var received = 0L

        @Volatile
        var last = System.nanoTime()

        fun await(pending: java.util.concurrent.CompletableFuture<*>, started: Long) {
            while (true) {
                try {
                    pending.get(200, TimeUnit.MILLISECONDS)
                    return
                } catch (_: TimeoutException) {
                    val now = System.nanoTime()
                    val elapsed = Duration.ofNanos(now - started)
                    if (now - last > stall.toNanos()) throw IOException("Nothing arrived within $stall. ${received} bytes had")
                    val due = (elapsed - timeout).takeUnless { it.isNegative }?.toMillis() ?: 0
                    if (received < slowest * due / 1000) throw IOException("Slower than $slowest bytes per second: $received bytes within $elapsed")
                }
            }
        }
    }

    /** One batch of buffers at a time, so what has arrived and is not on disk yet stays small. */
    private class ToDisk(private val part: Spool.Part, private val progress: Progress) : BodySubscriber<ByteArray?> {
        private val done = java.util.concurrent.CompletableFuture<ByteArray?>()
        private lateinit var subscription: Flow.Subscription

        override fun getBody() = done

        override fun onSubscribe(subscription: Flow.Subscription) {
            this.subscription = subscription
            subscription.request(1)
        }

        override fun onNext(item: List<ByteBuffer>) {
            try {
                item.forEach {
                    progress.received += it.remaining()
                    part.write(it)
                }
                progress.last = System.nanoTime()
                subscription.request(1)
            } catch (e: Throwable) {
                subscription.cancel()
                done.completeExceptionally(e)
            }
        }

        override fun onError(throwable: Throwable) {
            done.completeExceptionally(throwable)
        }

        override fun onComplete() {
            done.complete(null)
        }
    }

    private class Refused(private val reason: IOException) : BodySubscriber<ByteArray?> {
        override fun getBody() = java.util.concurrent.CompletableFuture.failedFuture<ByteArray?>(reason)

        override fun onSubscribe(subscription: Flow.Subscription) = subscription.cancel()

        override fun onNext(item: List<ByteBuffer>) = Unit

        override fun onError(throwable: Throwable) = Unit

        override fun onComplete() = Unit
    }

    // Ordinary answers

    private fun send(request: HttpRequest): HttpResponse<ByteArray?> {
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

    private fun read(request: SourceRequest, response: HttpResponse<ByteArray?>): FetchResult {
        val headers = response.headers().map().entries.associate { it.key.lowercase() to it.value.first() }
        val bytes = response.body()!!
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

    private class LimitedBody(private val limit: Int) : BodySubscriber<ByteArray?> {
        private val all: BodySubscriber<ByteArray?> = BodySubscribers.mapping(BodySubscribers.ofByteArray()) { it }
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
                all.onError(TooLarge(limit.toLong()))
            } else {
                all.onNext(item)
            }
        }

        override fun onError(throwable: Throwable) = all.onError(throwable)

        override fun onComplete() = all.onComplete()
    }

    private companion object {
        val CONTENT_RANGE = Regex("bytes ([0-9]{1,18})-([0-9]{1,18})/([0-9]{1,18})")
        val TRANSIENT = setOf(408, 425, 429)
    }
}

/** True if [failure] came from a certificate that could not be verified, and not from the connection. */
internal fun isCertificateFailure(failure: Throwable): Boolean =
    generateSequence(failure) { it.cause }.take(20).any { it is java.security.cert.CertificateException || it is java.security.cert.CertPathValidatorException }

/** Reads a date as HTTP headers write it, or gives null. */
internal fun parseHttpDate(value: String): Instant? =
    runCatching { ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant() }.getOrNull()
