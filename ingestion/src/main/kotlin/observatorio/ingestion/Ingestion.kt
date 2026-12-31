package observatorio.ingestion

import java.time.Duration
import java.time.Instant
import java.time.InstantSource
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlinx.coroutines.CancellationException
import observatorio.knowledge.ArtifactPointer
import observatorio.knowledge.EvidenceClaim
import observatorio.knowledge.Finding
import observatorio.knowledge.QualityDimension
import observatorio.knowledge.Retrieval
import observatorio.knowledge.Severity
import observatorio.knowledge.stableId
import observatorio.source.Allowance
import observatorio.source.Artifact
import observatorio.source.ArtifactSize
import observatorio.source.Interpretation
import observatorio.source.RequestGroup
import observatorio.source.Scratch
import observatorio.source.SourceRequest
import observatorio.source.SourceService
import observatorio.source.SyncNeed

/** A window to ingest, and the service that knows how. */
data class IngestionTask(val service: SourceService, val need: SyncNeed)

/**
 * Turns needs into published knowledge: capture, interpret, classify, commit.
 *
 * Artifacts are kept before anyone reads them, and a commit is the only thing that publishes. So a run
 * may stop anywhere, and the next one first concludes what was captured, without the network.
 *
 * Every captured group is concluded by exactly one commit, even if that commit only says why nothing
 * could be published. No group can therefore block the ones after it.
 */
class Ingestion(
    private val store: IngestionStore,
    private val artifacts: ArtifactStore,
    private val fetcher: Fetcher,
    private val clock: InstantSource = InstantSource.system(),
    private val events: EventLog = EventLog.None,
    /** How old an artifact left by an interrupted run may be and still join a new group. */
    private val reuseWithin: Duration = Duration.ofHours(1),
    /** By distribution, for those whose files are too large for memory. */
    private val allowances: Map<String, Allowance> = emptyMap(),
    /** Where a reader may unpack an archive inside a large file. */
    private val scratch: Scratch = Scratch.MEMORY,
) {
    private class Tally(val executionId: String) {
        val counts = sortedMapOf<String, Int>()
        val missing = mutableListOf<String>()

        fun add(name: String, by: Int = 1) {
            counts.merge(name, by, Int::plus)
        }
    }

    /** Throws [AnotherWriter] if a run is already going on. One task's failure does not stop the others. */
    suspend fun run(tasks: List<IngestionTask>, trigger: String, resuming: List<SourceService> = emptyList()): Execution = store.exclusively {
        val services = tasks.map { it.service }.distinct()
        val opened = Execution(
            UUID.randomUUID().toString(), services.joinToString(",") { it.interpreter.serviceId }, trigger, now(),
            requested = tasks.map { (_, need) -> "${need.seriesIds.joinToString("+")} ${need.from}..${need.to}" },
        )
        store.open(opened)
        events.record("run-started", mapOf("execution" to opened.id, "trigger" to trigger, "requested" to opened.requested))
        val tally = Tally(opened.id)

        // Also of the services this run has no task for, or what a run by name left captured would wait for the next by name.
        (services + resuming).distinct().forEach { service ->
            service.datasets.forEach { described ->
                store.uninterpretedGroups(described.dataset.id).filter { it.serviceId == service.interpreter.serviceId }.forEach {
                    tally.add("groups resumed")
                    if (service in services) {
                        conclude(it, service, tally)
                    } else {
                        // What another run left must not stop this one, which asked nothing of that service.
                        try {
                            conclude(it, service, tally)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: ConcurrentWriter) {
                            throw e
                        } catch (e: Exception) {
                            tally.missing += "${label(it)}: could not be concluded. $e"
                        }
                    }
                }
            }
        }
        tasks.forEach { (service, need) ->
            val groups = try {
                service.plan(need)
            } catch (e: IllegalArgumentException) {
                tally.missing += "${need.seriesIds.joinToString("+")} ${need.from}..${need.to}: ${e.message}"
                emptyList()
            }
            groups.forEach { capture(it, need, service, tally)?.let { group -> conclude(group, service, tally) } }
        }

        val published = tally.counts["groups published"] ?: 0
        val finished = opened.copy(
            finishedAt = maxOf(now(), opened.startedAt),
            outcome = when {
                tally.missing.isEmpty() -> ExecutionOutcome.SUCCEEDED
                published > 0 -> ExecutionOutcome.PARTIAL
                else -> ExecutionOutcome.FAILED
            },
            counts = tally.counts, missing = tally.missing,
        )
        store.finish(finished)
        events.record("run-finished", mapOf("execution" to finished.id, "outcome" to finished.outcome, "counts" to finished.counts, "missing" to finished.missing))
        finished
    }

    // Capture

    /** Null if a required request failed. What was captured stays, and a run soon after reuses it. */
    private suspend fun capture(planned: RequestGroup, need: SyncNeed, service: SourceService, tally: Tally): RetrievalGroup? {
        val distributionId = planned.requests.first().distributionId
        suspend fun fail(message: String, outcome: AttemptOutcome = AttemptOutcome.FAILED, retryAfter: Duration? = null) {
            attempt(planned, need.datasetId, distributionId, service, outcome, message, retryAfter)
            tally.add("groups not captured")
            tally.missing += "${label(planned)}: $message"
        }

        val latest = store.groups(need.datasetId).filter { it.distributionId == distributionId }.maxOfOrNull { it.capturedAt }
        if (latest != null && now() < latest) {
            fail("This machine's clock is behind the last capture, made at $latest")
            return null
        }
        val waiting = store.attempts(need.datasetId).lastOrNull { it.distributionId == distributionId && it.overlaps(planned.seriesIds, planned.from, planned.to) }
            ?.retryAt?.takeIf { it > now() }
        if (waiting != null) {
            // Not a new attempt: that would hide the one that says when to come back.
            tally.add("groups not captured")
            tally.missing += "${label(planned)}: the source asked us to wait until $waiting"
            return null
        }

        val captured = LinkedHashMap<String, Artifact>()
        val pending = ArrayDeque(planned.requests)
        while (pending.isNotEmpty()) {
            val request = pending.removeFirst()
            if (request.key in captured) continue
            val artifact = reusable(request)?.also { tally.add("artifacts reused") } ?: when (val result = fetch(request, need.datasetId)) {
                is FetchResult.Served -> {
                    (clockProblem(result) ?: staleProblem(request, result, need.datasetId))?.let {
                        (result as? FetchResult.Spooled)?.file?.discard()
                        fail(it)
                        return null
                    }
                    keep(request, result, need.datasetId).also { tally.add("artifacts fetched") }
                }
                is FetchResult.Failure -> {
                    if (request.required) {
                        fail(result.message, if (result.permanent) AttemptOutcome.REFUSED else AttemptOutcome.FAILED, result.retryAfter)
                        return null
                    }
                    events.record("optional-request-failed", mapOf("url" to request.uri, "failure" to result.message))
                    tally.add("optional requests failed")
                    continue
                }
            }
            captured[request.key] = artifact
            pending += try {
                service.followUps(artifact)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emptyList() // The same damage will show when the group is interpreted.
            }
        }

        val retrievals = captured.values.map { it.retrieval }
        val group = RetrievalGroup(
            stableId(*retrievals.map { it.id }.toTypedArray()), need.datasetId, distributionId, service.interpreter.serviceId,
            planned.seriesIds, planned.from, planned.to, retrievals.maxOf { it.retrievedAt }, retrievals.map { it.id },
        )
        store.close(group)
        events.record("captured", mapOf("group" to group.id, "window" to label(group), "artifacts" to group.retrievalIds.size))
        return group
    }

    private suspend fun reusable(request: SourceRequest): Artifact? {
        val retrieval = store.unclaimed(setOf(request.key), now() - reuseWithin)[request.key]?.takeIf { it.retrievedAt <= now() } ?: return null
        return try {
            load(retrieval)
        } catch (_: CorruptArtifact) {
            null
        }
    }

    private suspend fun fetch(request: SourceRequest, datasetId: String): FetchResult {
        val allowance = allowances[request.distributionId] ?: return fetcher.fetch(request.copy(maxBytes = null, sha256 = null))
        val left = allowance.inAll - store.heldBytes(datasetId, request.distributionId)
        if (left <= 0) return FetchResult.Failure("The files kept of ${request.distributionId} already take the ${allowance.inAll} bytes allowed", permanent = true)
        return fetcher.fetch(request.copy(maxBytes = minOf(allowance.perFile, left)))
    }

    /** Null if the bytes are gone. Throws [CorruptArtifact] if they changed. Only a small artifact comes into memory. */
    private suspend fun load(retrieval: Retrieval): Artifact? {
        val hash = retrieval.contentSha256
        if ((retrieval.byteCount ?: 0) <= ArtifactSize.ORDINARY) return artifacts.get(hash)?.let { Artifact(retrieval, it) }
        return when (artifacts.check(hash)) {
            ArtifactCondition.INTACT -> artifacts.content(hash)?.let { Artifact(retrieval, it, scratch) }
            ArtifactCondition.DAMAGED -> throw CorruptArtifact(hash)
            ArtifactCondition.MISSING -> null
        }
    }

    private suspend fun keep(request: SourceRequest, answer: FetchResult.Served, datasetId: String): Artifact {
        when (answer) {
            is FetchResult.Answer -> artifacts.put(answer.bytes)
            is FetchResult.Spooled -> answer.file.use {
                artifacts.adopt(it.path, it.sha256)
                it.discard()
            }
        }
        val retrieval = Retrieval(
            UUID.randomUUID().toString(), datasetId, request.distributionId, now(), request.uri.toString(), answer.sha256,
            answer.headers["content-type"], answer.size, retained = true, httpStatus = answer.status,
            responseHeaders = answer.headers.filterKeys { it in Retrieval.KEPT_HEADERS },
        )
        store.record(retrieval, request.key)
        return if (answer is FetchResult.Answer) Artifact(retrieval, answer.bytes) else checkNotNull(load(retrieval)) { "${retrieval.id} is gone" }
    }

    /**
     * A capture dated in the future would make every later one look old, for good. So check against the server.
     *
     * A cache may answer with the `Date` of when the origin made the answer and say how long it has held it, or with
     * the `Date` of now and the same age. Both were seen on 2026-12-30: www.gov.br served a file twelve hours old
     * with its old date, `Age: 0` and the real age in `X-Varnish-Age`; thedocs.worldbank.org served one six days old
     * with the date of the moment and `Age: 545070`. So the server's present is its date, or that date plus a stated
     * age, and this clock must be within the tolerance of one of the two. Not of anything between them: a clock days
     * wrong would pass an answer held for a week.
     */
    private fun clockProblem(answer: FetchResult.Served): String? {
        val made = answer.headers["date"]?.let(::parseHttpDate) ?: return null
        val now = now()
        // Two caches in a row each state their own age, and the present is then the date plus both.
        val stated = ages(answer.headers).filter { it <= MAX_CACHE_AGE.seconds }
        val apart = (listOf(0L) + stated + stated.sum()).minOf { Duration.between(made.plusSeconds(it), now).abs() }
        return if (apart > CLOCK_TOLERANCE) "This machine's clock and the server's are $apart apart" else null
    }

    /**
     * A cache of several machines may serve tonight a copy older than the one another of them served last night.
     * Read as today's, it would put back the figures the publisher has since revised, as a revision nobody made.
     * So an answer made before an earlier capture of the same address, and different from it, is not kept.
     */
    private suspend fun staleProblem(request: SourceRequest, answer: FetchResult.Served, datasetId: String): String? {
        val made = madeAt(answer.headers, now())
        if (Duration.between(made, now()) <= CLOCK_TOLERANCE) return null
        val content = answer.sha256
        val since = store.groups(datasetId).filter { it.distributionId == request.distributionId && it.capturedAt > made }
        val newer = store.retrievalsById(since.flatMap { it.retrievalIds }.toSet()).values
            // A fragment is ours, never sent: some addresses carry the window in it, and it differs every night.
            .filter { it.requestUrl.substringBefore('#') == request.uri.toString().substringBefore('#') && it.contentSha256 != content }
            .filter { madeAt(it.responseHeaders, it.retrievedAt) > made + CLOCK_TOLERANCE }
            .maxByOrNull { it.retrievedAt } ?: return null
        return "The source served a copy made at $made, older than the different one captured at ${newer.retrievedAt}"
    }

    /** When the origin made an answer received at [received]: the earliest of what its date and its cache ages say. */
    private fun madeAt(headers: Map<String, String>, received: Instant): Instant {
        val dated = headers["date"]?.let { runCatching { parseHttpDate(it) }.getOrNull() }?.takeIf { it < received } ?: received
        return minOf(dated, received.minusSeconds(ages(headers).sum()))
    }

    /** Every age stated, however long: a copy is no fresher for being held longer than we would believe of a clock. */
    private fun ages(headers: Map<String, String>) =
        CACHE_AGE_HEADERS.mapNotNull { headers[it]?.trim()?.toLongOrNull() }.filter { it in 0..MAX_STATED_AGE }

    // Conclusion

    private suspend fun conclude(group: RetrievalGroup, service: SourceService, tally: Tally) {
        val problem = try {
            publish(group, service, tally)
        } catch (e: CancellationException) {
            throw e
        } catch (e: ConcurrentWriter) {
            throw e
        } catch (e: Exception) {
            // Not the data's fault as far as we can tell: a full disk, a lost connection. So the group waits for
            // the next run. But not for ever, or it would keep everything after it waiting too.
            val marker = "Could not conclude ${group.id}"
            val before = store.attempts(group.datasetId).count { it.message?.startsWith(marker) == true }
            events.record("unexpected-failure", mapOf("group" to group.id, "window" to label(group), "failure" to e.toString(), "times" to before + 1))
            if (before + 1 < TRIES_PER_GROUP) {
                attempt(group, service, AttemptOutcome.FAILED, "$marker: $e")
                throw e
            }
            finding(group, "gave-up", QualityDimension.INTEGRITY, "Failed in $TRIES_PER_GROUP runs. Last: $e")
        }
        if (problem != null) {
            // Shares its ID with the commit it replaces, so it does nothing if that one had succeeded after all.
            when (commit(setAside(group, service.interpreter, problem, tally.executionId), store.head(group.datasetId))) {
                is CommitResult.AlreadyCommitted -> tally.add("groups published")
                else -> {
                    tally.add("groups set aside")
                    tally.missing += "${label(group)}: set aside. ${problem.first().message.storable()}"
                    events.record("set-aside", mapOf("group" to group.id, "window" to label(group), "findings" to problem.map { "${it.ruleId}: ${it.message}" }))
                }
            }
        }
        attempt(group, service, if (problem == null) AttemptOutcome.SUCCEEDED else AttemptOutcome.FAILED, problem?.first()?.message)
    }

    /** Publishes what [group] says. Gives the reason if nothing of it can be. */
    private suspend fun publish(group: RetrievalGroup, service: SourceService, tally: Tally): List<Finding>? {
        // Read before anything else, so a commit made meanwhile cannot go unnoticed.
        val head = store.head(group.datasetId)
        val open = store.uninterpretedGroups(group.datasetId).mapTo(mutableSetOf()) { it.id }
        val later = store.groups(group.datasetId).find {
            it.id !in open && it.capturedAt > group.capturedAt && it.distributionId == group.distributionId &&
                it.seriesIds.any(group.seriesIds::contains) && it.from <= group.to && group.from <= it.to
        }
        if (later != null) {
            return finding(group, "late", QualityDimension.CONSISTENCY, "Captured at ${group.capturedAt}, but a capture of ${later.capturedAt} is already published")
        }

        val retrievals = store.retrievalsById(group.retrievalIds.toSet())
        val read = group.retrievalIds.map { id ->
            val retrieval = retrievals.getValue(id)
            val artifact = try {
                load(retrieval)
            } catch (_: CorruptArtifact) {
                return finding(group, "corrupt-artifact", QualityDimension.INTEGRITY, "The stored bytes of $id no longer match their hash")
            }
            artifact ?: return finding(group, "lost-artifact", QualityDimension.INTEGRITY, "The bytes of $id are gone")
        }

        val interpretation = try {
            service.interpret(read)
        } catch (e: Exception) {
            return finding(group, "parser-failed", QualityDimension.VALIDITY, "The parser failed: $e")
        } catch (e: StackOverflowError) {
            return finding(group, "parser-failed", QualityDimension.VALIDITY, "The parser failed: $e")
        }
        // Without stated coverage we cannot tell damage from brevity, and a number cut short still looks like one.
        val errors = interpretation.problems.filter { it.severity == Severity.ERROR }
        if (errors.isNotEmpty() && interpretation.covers.isEmpty()) return errors

        val classified = classify(group, service.interpreter, interpretation, history(group, service, interpretation, retrievals), tally.executionId)
        try {
            commit(classified.batch, head)
        } catch (e: IllegalArgumentException) {
            return finding(group, "refused", QualityDimension.VALIDITY, "The store refused the batch: ${e.message}")
        }
        classified.counts.forEach { (outcome, count) -> tally.add(outcome.name.lowercase().replace('_', ' '), count) }
        tally.add("findings", classified.batch.findings.size)
        tally.add("groups published")
        events.record("published", mapOf("group" to group.id, "window" to label(group), "counts" to classified.counts, "findings" to classified.batch.findings.size))
        return null
    }

    private suspend fun history(group: RetrievalGroup, service: SourceService, read: Interpretation, own: Map<String, Retrieval>): History {
        val dataset = service.datasets.single { it.dataset.id == group.datasetId }.dataset
        val touched = (read.candidates.map { it.seriesId } + read.covers.map { it.seriesId } + read.notices.map { it.seriesId }).toSet()
        val days = read.candidates.map { it.period.start } + read.covers.flatMap { listOf(it.from, it.to) }
        val series = store.seriesById(touched).filterValues { it.datasetId == dataset.id }
        val logs = series.mapValues { (id, _) -> store.logs(id, days.minOrNull(), days.maxOrNull()) }
        val all = logs.values.flatMap { it.values }
        val stated = read.registers.flatMap { register -> store.register(register.register, register.period.start).map { it.item } }
        val evidence = all.flatMap { log -> log.revisions.flatMap { it.revision.evidence } + log.evidence.map { it.evidence } }
        val methodologies = read.candidates.flatMap { it.evidence }.filter { it.claim == EvidenceClaim.METHODOLOGY }.mapNotNullTo(mutableSetOf()) { it.refersTo }
        return History(dataset, logs, store.methodologiesById(methodologies).keys, own + store.retrievalsById(evidence.mapTo(mutableSetOf()) { it.retrievalId } - own.keys), series, stated)
    }

    private suspend fun commit(batch: PublicationBatch, basedOn: Long): CommitResult {
        val result = store.commit(batch, basedOn, now())
        if (result is CommitResult.Stale) throw ConcurrentWriter()
        return result
    }

    private fun finding(group: RetrievalGroup, rule: String, dimension: QualityDimension, message: String) = listOf(
        Finding("ingestion.$rule", dimension, Severity.ERROR, group.datasetId, message, evidence = group.retrievalIds.map { ArtifactPointer(it) }),
    )

    // Attempts

    private suspend fun attempt(group: RetrievalGroup, service: SourceService, outcome: AttemptOutcome, message: String?) = store.record(
        Attempt(
            group.datasetId, group.distributionId, group.seriesIds, group.from, group.to, now(), outcome,
            service.interpreter.version, message?.storable(),
        ),
    )

    private suspend fun attempt(
        planned: RequestGroup, datasetId: String, distributionId: String, service: SourceService, outcome: AttemptOutcome,
        message: String, retryAfter: Duration?,
    ) {
        events.record("not-captured", mapOf("window" to label(planned), "outcome" to outcome, "message" to message))
        store.record(
            Attempt(
                datasetId, distributionId, planned.seriesIds, planned.from, planned.to, now(), outcome, service.interpreter.version,
                message.storable(), retryAfter?.let { now() + it },
            ),
        )
    }

    private fun label(group: RequestGroup) = "${group.seriesIds.joinToString("+")} ${group.from}..${group.to}"

    private fun label(group: RetrievalGroup) = "${group.seriesIds.joinToString("+")} ${group.from}..${group.to}"

    /** No finer than a database can keep. */
    private fun now(): Instant = clock.instant().truncatedTo(ChronoUnit.MICROS)

    private companion object {
        /** Wide enough for answers served from a cache. */
        val CLOCK_TOLERANCE: Duration = Duration.ofHours(1)
        val CACHE_AGE_HEADERS = listOf("age", "x-varnish-age")

        /** An age beyond this does not vouch for the clock. Long, for a cache may keep a file that seldom changes. */
        val MAX_CACHE_AGE: Duration = Duration.ofDays(400)

        /** Beyond any age a cache states, and small enough to add to a time. */
        const val MAX_STATED_AGE = 100L * 366 * 24 * 3600

        /** Runs in which a group may fail for reasons outside its data before it is set aside. */
        const val TRIES_PER_GROUP = 3
    }
}

/** Someone committed in spite of the lock. The group is left for the next run. */
class ConcurrentWriter : IllegalStateException("Another writer committed during this run")
