package observatorio.ingestion

import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.security.MessageDigest
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import observatorio.knowledge.CurrentBasis
import observatorio.knowledge.Finding
import observatorio.knowledge.Freshness
import observatorio.knowledge.Frequency
import observatorio.knowledge.Indicator
import observatorio.knowledge.MeasurementUnit
import observatorio.knowledge.Observation
import observatorio.knowledge.ObservationQuery
import observatorio.knowledge.PeriodStatus
import observatorio.knowledge.QualityDimension
import observatorio.knowledge.Series
import observatorio.knowledge.Severity
import observatorio.knowledge.Source
import observatorio.knowledge.Transformation
import observatorio.memory.InMemoryKnowledgeStore
import observatorio.source.Artifact
import observatorio.source.Interpretation
import observatorio.source.NeedReason
import observatorio.source.ObservationCandidate
import observatorio.source.SourceRequest
import observatorio.source.SourceService
import observatorio.source.SyncNeed
import observatorio.source.Synthetic
import observatorio.source.SyntheticApiService
import observatorio.source.SyntheticFileService
import observatorio.source.SyntheticUpstream
import observatorio.source.TestClock

/** Stands for the process ending. Unchecked, because a proxy cannot throw anything else. */
private class Interruption : RuntimeException("interrupted")

class IngestionTest {
    private val clock = TestClock("2025-04-10T12:00:00Z")
    private val upstream = SyntheticUpstream().apply {
        publish("AAA", "2025-01", "1.0", at = "2025-02-07T12:00:00Z")
        publish("AAA", "2025-02", "2.0", at = "2025-03-07T12:00:00Z")
        publish("AAA", "2025-03", "3.0", at = "2025-04-07T12:00:00Z")
        publish("BBB", "2025-01", "10", at = "2025-02-07T12:00:00Z")
        publish("BBB", "2025-02", null, at = "2025-03-07T12:00:00Z")
    }
    private val memory = InMemoryKnowledgeStore().also { store ->
        runBlocking {
            store.register(
                CatalogEntries(
                    listOf(Source("synthetic-office", "SO", "Synthetic office")), listOf(Synthetic.dataset), listOf(Synthetic.api, Synthetic.file),
                    listOf(Indicator("i", "I", "Index", "synthetic-office")),
                    series = Synthetic.series.map { (code, id) ->
                        Series(id, code, code, "i", "synthetic", Frequency.MONTHLY, Transformation.NONE, MeasurementUnit("index", "Index", ""))
                    },
                ),
            )
        }
    }
    private val artifacts = MemoryArtifacts()
    private var fetched = 0
    private var fetch: (SourceRequest) -> FetchResult = ::answer

    private fun answer(request: SourceRequest) = FetchResult.Answer(200, upstream.answer(request, clock.instant()), mapOf("content-type" to "text/csv", "set-cookie" to "secret", "etag" to "x"))

    private fun engine(store: IngestionStore = memory, artifacts: ArtifactStore = this.artifacts) =
        Ingestion(store, artifacts, { fetched++; fetch(it) }, clock)

    private fun task(service: SourceService = SyntheticApiService(), from: String = "2025-01-01", to: String = "2025-12-31") = IngestionTask(
        service,
        SyncNeed("synthetic", service.datasets.single().distributions.single().distribution.id, Synthetic.series.values.toList(), LocalDate.parse(from), LocalDate.parse(to), setOf(NeedReason.REQUESTED)),
    )

    private fun ingest(service: SourceService = SyntheticApiService(), store: IngestionStore = memory) = runBlocking { engine(store).run(listOf(task(service)), "test") }

    private fun observations(series: String = "syn-aaa", recordedBy: Instant? = null): List<Observation> =
        runBlocking { memory.observations(ObservationQuery(series, limit = 100, recordedBy = recordedBy)).observations }

    private fun values(series: String = "syn-aaa", recordedBy: Instant? = null) = observations(series, recordedBy).map { it.current?.recorded?.value?.toPlainString() }

    private fun findings() = runBlocking { memory.findings("synthetic").map { it.item.ruleId } }

    private fun pending() = runBlocking { memory.uninterpretedGroups("synthetic") }

    private fun damage(change: (String) -> String) {
        fetch = { request -> answer(request).let { FetchResult.Answer(200, change(it.bytes.decodeToString()).toByteArray()) } }
    }

    // Normal

    @Test
    fun `publishes what a source serves, traceable to kept bytes`() = runBlocking {
        val run = ingest()
        assertEquals(ExecutionOutcome.SUCCEEDED, run.outcome)
        assertEquals(5, run.counts["new"])
        assertEquals(listOf("1.0", "2.0", "3.0"), values())
        assertEquals(listOf("10", null), values("syn-bbb"))
        observations().flatMap { it.current!!.evidence }.forEach {
            val retrieval = memory.retrievalsById(setOf(it.evidence.retrievalId)).values.single()
            assertNotNull(artifacts.get(retrieval.contentSha256))
            assertEquals(200, retrieval.httpStatus)
            assertEquals(mapOf("etag" to "x"), retrieval.responseHeaders, "cookies are not kept")
        }
        assertEquals(run, memory.executions().single())
        assertEquals(emptyList(), pending())
    }

    @Test
    fun `identical artifacts add a check and nothing else`() = runBlocking {
        ingest()
        val before = observations().map { it.revisions }
        val hashes = artifacts.size
        clock.advance(Duration.ofDays(1))
        val run = ingest()
        assertEquals(5, run.counts["unchanged"])
        assertEquals(null, run.counts["new"] ?: run.counts["revised"])
        assertEquals(before, observations().map { it.revisions }, "no revision and no evidence was added")
        assertEquals(hashes, artifacts.size)
        assertEquals(2, memory.checks("syn-aaa").size)
    }

    @Test
    fun `a revision, and a return to an older value, are new versions`() {
        ingest()
        val first = runBlocking { memory.observations(ObservationQuery("syn-aaa", limit = 1)).recordedBy }
        listOf("1.1" to "2025-05-07T12:00:00Z", "1.0" to "2025-06-07T12:00:00Z").forEach { (value, at) ->
            upstream.publish("AAA", "2025-01", value, at)
            clock.set(at)
            clock.advance(Duration.ofHours(1))
            assertEquals(1, ingest().counts["revised"])
            assertEquals(value, values().first())
        }
        assertEquals(listOf("1.0", "1.1", "1.0"), observations().first().revisions.map { it.recorded.value!!.toPlainString() })
        assertEquals(CurrentBasis.INFERRED_ORDER, observations().first().currentBasis)
        assertEquals(listOf("1.0", "2.0", "3.0"), values(recordedBy = first), "earlier answers do not change")
    }

    @Test
    fun `a second distribution confirms versions instead of inventing revisions`() {
        ingest()
        clock.advance(Duration.ofDays(2))
        val run = ingest(SyntheticFileService())
        assertEquals(5, run.counts["confirmed elsewhere"])
        assertEquals(1, observations().first().revisions.size)
        assertEquals("2025-02-07", observations().first().current!!.availability.knownFrom.toString(), "the file proves when it was public")
        clock.advance(Duration.ofDays(1))
        val evidence = observations().first().current!!.evidence
        ingest(SyntheticFileService())
        assertEquals(evidence, observations().first().current!!.evidence, "the same proof is not added again")

        // The API moves on while the file is out of date. The file saying the old value again changes nothing.
        upstream.publish("AAA", "2025-01", "1.1", "2025-05-07T12:00:00Z")
        clock.set("2025-05-08T12:00:00Z")
        ingest()
        assertEquals("1.1", values().first())
    }

    @Test
    fun `past editions are reported, not guessed at`() {
        upstream.publish("AAA", "2025-01", "1.1", "2025-04-08T12:00:00Z")
        ingest(SyntheticFileService())
        assertEquals("1.1", values().first())
        assertContains(findings(), "ingestion.past-editions")
    }

    // Damage

    @Test
    fun `a damaged answer publishes nothing, keeps its bytes and does not block the next one`() {
        damage { it.dropLast(8) }
        val run = ingest()
        assertEquals(ExecutionOutcome.FAILED, run.outcome)
        assertEquals(emptyList(), values())
        assertTrue(artifacts.size > 0)
        assertEquals(emptyList(), pending())
        assertEquals(AttemptOutcome.FAILED, runBlocking { memory.attempts("synthetic").last().outcome })
        fetch = ::answer
        clock.advance(Duration.ofMinutes(1))
        assertEquals(5, ingest().counts["new"])
    }

    @Test
    fun `one unreadable record is reported without calling its period absent`() = runBlocking {
        ingest()
        clock.advance(Duration.ofDays(1))
        damage { it.replace("AAA,2025-02,2.0", "AAA,2025-02,2,O") }
        val run = ingest()
        assertEquals(1, run.counts["groups published"])
        assertEquals(null, run.counts["absent"])
        assertEquals(1, memory.checks("syn-aaa").size, "we cannot say what this look confirmed")
        assertEquals(listOf("1.0", "2.0", "3.0"), values())
    }

    @Test
    fun `a parser that throws concludes its group`() {
        val broken = object : SourceService by SyntheticApiService() {
            override fun interpret(artifacts: List<Artifact>): Interpretation = throw IllegalStateException("bug\u0000")
        }
        assertEquals(1, ingest(broken).counts["groups set aside"])
        assertEquals(listOf("ingestion.parser-failed"), findings())
        assertEquals(emptyList(), pending())
    }

    private fun changing(change: (List<ObservationCandidate>) -> List<ObservationCandidate>) = object : SourceService by SyntheticApiService() {
        override fun interpret(artifacts: List<Artifact>) = SyntheticApiService().interpret(artifacts).let { it.copy(candidates = change(it.candidates)) }
    }

    @Test
    fun `one bad value is quarantined and the rest published`() = runBlocking {
        val run = ingest(changing { all -> all + all.first().copy(value = "9".toBigDecimal()) + all[1].copy(seriesId = "nope") })
        assertEquals(2, run.counts["quarantined"])
        assertEquals(listOf("2.0", "3.0"), values(), "neither of two contradictory values is published")
        assertEquals(setOf("syn-aaa", "nope"), memory.quarantine("synthetic").map { it.item.seriesId }.toSet())
        assertEquals(setOf(LocalDate.parse("2025-01-01")), memory.checks("syn-aaa").single().except)
        val assessed = memory.assess(SyntheticApiService().datasets.single(), Synthetic.descriptor("syn-aaa", Synthetic.api), clock.instant())
        assertEquals(PeriodStatus.QUARANTINED, assessed.periods.first().status)
        clock.advance(Duration.ofDays(1))
        ingest()
        val after = memory.assess(SyntheticApiService().datasets.single(), Synthetic.descriptor("syn-aaa", Synthetic.api), clock.instant())
        assertEquals(PeriodStatus.RECORDED to Freshness.UP_TO_DATE, after.periods.first().status to after.freshness)
    }

    @Test
    fun `a value that disappears stays, with a finding`() = runBlocking {
        ingest()
        clock.advance(Duration.ofDays(1))
        val run = ingest(changing { it.drop(1) })
        assertEquals(1, run.counts["absent"])
        assertEquals(listOf("1.0", "2.0", "3.0"), values())
        assertEquals(setOf(LocalDate.parse("2025-01-01")), memory.checks("syn-aaa").last().except)
    }

    // Order and clocks

    @Test
    fun `a late group cannot reverse history`() = runBlocking {
        ingest()
        upstream.publish("AAA", "2025-01", "9.9", "2025-04-11T12:00:00Z")
        clock.set("2025-04-12T12:00:00Z")
        // Captured but never concluded, by a service that is then not run.
        val other = object : SourceService by SyntheticApiService() {
            override val interpreter = SyntheticApiService().interpreter.copy(serviceId = "other")
        }
        assertFailsWith<Interruption> { runBlocking { engine(failing("commit", before = true)).run(listOf(task(other)), "test") } }
        upstream.publish("AAA", "2025-01", "1.0", "2025-04-13T12:00:00Z")
        clock.set("2025-04-14T12:00:00Z")
        ingest()
        assertEquals("1.0", values().first())
        assertEquals(1, pending().size)

        clock.advance(Duration.ofDays(1))
        val run = ingest(other)
        assertEquals(1, run.counts["groups set aside"])
        assertContains(findings(), "ingestion.late")
        assertEquals("1.0", values().first())
        assertEquals(emptyList(), pending())
    }

    @Test
    fun `refuses to capture with a wrong clock`() {
        ingest()
        clock.set("2025-04-09T12:00:00Z")
        assertContains(ingest().missing.single(), "clock")
        clock.set("2025-05-01T12:00:00Z")
        fetch = { FetchResult.Answer(200, answer(it).bytes, mapOf("date" to "Thu, 10 Apr 2025 12:00:00 GMT")) }
        assertContains(ingest().missing.single(), "apart")
        assertEquals(1, runBlocking { memory.groups("synthetic").size })
    }

    @Test
    fun `an answer a cache has held is as old as the cache says, and no older`() {
        clock.set("2025-05-01T12:00:00Z")
        val made = "Thu, 01 May 2025 00:00:00 GMT"
        fetch = { FetchResult.Answer(200, answer(it).bytes, mapOf("date" to made, "age" to "0", "x-varnish-age" to "600")) }
        assertContains(ingest().missing.single(), "apart")
        fetch = { FetchResult.Answer(200, answer(it).bytes, mapOf("date" to made, "age" to "0", "x-varnish-age" to "999999999")) }
        assertContains(ingest().missing.single(), "apart")
        fetch = { FetchResult.Answer(200, answer(it).bytes, mapOf("date" to made, "age" to "0", "x-varnish-age" to "43200")) }
        assertEquals(emptyList(), ingest().missing)
        // Another cache gives the date of now with the age: the present is then the date itself.
        fetch = { FetchResult.Answer(200, answer(it).bytes, mapOf("date" to "Thu, 01 May 2025 12:00:00 GMT", "age" to "545070")) }
        assertEquals(emptyList(), ingest().missing)
        fetch = { FetchResult.Answer(200, answer(it).bytes, mapOf("date" to "Thu, 01 May 2025 14:00:00 GMT", "age" to "545070")) }
        assertContains(ingest().missing.single(), "apart")
        // Two caches in a row: the first held it twelve hours and says so its way, the second three more.
        fetch = { FetchResult.Answer(200, answer(it).bytes, mapOf("date" to "Wed, 30 Apr 2025 21:00:00 GMT", "age" to "10800", "x-varnish-age" to "43200")) }
        assertEquals(emptyList(), ingest().missing)
        // A file that seldom changes may be held for months.
        fetch = { FetchResult.Answer(200, answer(it).bytes, mapOf("date" to "Tue, 01 Apr 2025 12:00:00 GMT", "x-varnish-age" to "2592000")) }
        assertEquals(emptyList(), ingest().missing)
        // The present is one of the two, not anything between them: this clock would be three days wrong either way.
        fetch = { FetchResult.Answer(200, answer(it).bytes, mapOf("date" to "Mon, 28 Apr 2025 12:00:00 GMT", "age" to "545070")) }
        assertContains(ingest().missing.single(), "apart")
    }

    @Test
    fun `an older copy than the one captured before is not read as today's`() {
        clock.set("2025-05-01T12:00:00Z")
        upstream.publish("AAA", "2025-01", "1.5", "2025-05-01T00:00:00Z")
        val revised = answer(task().let { SyntheticApiService().plan(it.need).first().requests.first() }).bytes
        fetch = { FetchResult.Answer(200, answer(it).bytes, mapOf("date" to "Thu, 01 May 2025 11:00:00 GMT", "x-varnish-age" to "3600")) }
        assertEquals(emptyList(), ingest().missing)
        val before = values()
        // The next night another machine of the cache answers with what it has held for ten days: the figures before the revision.
        clock.set("2025-05-02T12:00:00Z")
        fetch = { FetchResult.Answer(200, "old".toByteArray() + revised, mapOf("date" to "Tue, 22 Apr 2025 12:00:00 GMT", "x-varnish-age" to "864000")) }
        assertContains(ingest().missing.single(), "older than the different one")
        assertEquals(before, values())
        // So does a cache that gives the date of now and an age, however long it has held the copy.
        fetch = { FetchResult.Answer(200, "old".toByteArray() + revised, mapOf("date" to "Fri, 02 May 2025 12:00:00 GMT", "age" to "${500L * 24 * 3600}")) }
        assertContains(ingest().missing.single(), "older than the different one")
        // The same bytes from an older copy change nothing, and are accepted.
        fetch = { FetchResult.Answer(200, answer(it).bytes, mapOf("date" to "Tue, 22 Apr 2025 12:00:00 GMT", "x-varnish-age" to "864000")) }
        assertEquals(emptyList(), ingest().missing)
        assertEquals(before, values())
    }

    @Test
    fun `what a run left captured is concluded by a run that has no task for its service`() {
        assertFailsWith<Interruption> { ingest(store = failing("commit", before = true)) }
        assertEquals(1, pending().size)
        val run = runBlocking { engine().run(emptyList(), "test", resuming = listOf(SyntheticApiService())) }
        assertEquals(1, run.counts["groups resumed"])
        assertEquals(emptyList(), pending())
    }

    // Failure to fetch

    @Test
    fun `failures leave data alone, and requests are not repeated before the source allows`() = runBlocking {
        ingest()
        clock.advance(Duration.ofDays(1))
        fetch = { FetchResult.Failure("busy", retryAfter = Duration.ofHours(2)) }
        assertEquals(ExecutionOutcome.FAILED, ingest().outcome)
        assertEquals(listOf("1.0", "2.0", "3.0"), values())
        val before = fetched
        clock.advance(Duration.ofHours(1))
        assertContains(ingest().missing.single(), "wait until")
        assertEquals(before, fetched)
        clock.advance(Duration.ofHours(2))
        fetch = { FetchResult.Failure("gone", permanent = true) }
        ingest()
        assertEquals(AttemptOutcome.REFUSED, memory.attempts("synthetic").last().outcome)
    }

    @Test
    fun `a failed page keeps the others for the next run, and an optional request may fail`() {
        fetch = { if ("page=2" in it.uri.toString()) FetchResult.Failure("down") else answer(it) }
        ingest()
        assertEquals(emptyList(), values())
        fetch = { if ("/index" in it.uri.path) FetchResult.Failure("down") else answer(it) }
        clock.advance(Duration.ofMinutes(5))
        val run = ingest()
        assertEquals(1, run.counts["artifacts reused"]?.coerceAtMost(1))
        assertEquals(5, run.counts["new"])
    }

    // Interruption

    @Test
    fun `interrupted at any write, before or after it, the next run ends with the same history`() {
        val expected = IngestionTest().apply { ingest(); clock.advance(Duration.ofMinutes(1)); ingest() }.history()
        val tested = mutableListOf<String>()
        for (before in listOf(true, false)) for (n in 1..100) {
            val case = IngestionTest()
            var name: String? = null
            val store = case.failing(null, before, n) { name = it }
            try {
                case.ingest(store = store)
            } catch (_: Interruption) {
            }
            if (name == null) break
            tested += name!!
            case.clock.advance(Duration.ofMinutes(1))
            case.ingest()
            case.clock.advance(Duration.ofMinutes(1))
            case.ingest()
            assertEquals(expected, case.history(), "interrupted ${if (before) "before" else "after"} write $n, $name")
            assertEquals(emptyList(), case.pending())
        }
        assertEquals(setOf("open", "record", "close", "commit", "finish"), tested.toSet())
    }

    /** What was published, without IDs and times, which differ between runs. */
    private fun history() = Synthetic.series.values.map { series ->
        observations(series).map { o -> o.period to o.revisions.map { r -> r.recorded.value to r.recorded.evidence.map { it.claim to it.locator } } }
    }

    @Test
    fun `captured data is concluded without the network`() {
        assertFailsWith<Interruption> { ingest(store = failing("commit", before = true)) }
        assertEquals(1, pending().size)
        fetch = { FetchResult.Failure("offline") }
        clock.advance(Duration.ofDays(3))
        val run = ingest()
        assertEquals(1, run.counts["groups resumed"])
        assertEquals(listOf("1.0", "2.0", "3.0"), values())
    }

    @Test
    fun `a commit whose confirmation was lost is not repeated`() {
        assertFailsWith<Interruption> { ingest(store = failing("commit", before = false)) }
        assertEquals(listOf("1.0", "2.0", "3.0"), values())
        clock.advance(Duration.ofDays(1))
        assertEquals(5, ingest().counts["unchanged"])
    }

    @Test
    fun `a group that keeps failing is set aside in the end`() {
        repeat(2) {
            assertFailsWith<Interruption> { ingest(store = failing("logs", before = true)) }
            clock.advance(Duration.ofMinutes(1))
        }
        assertEquals(1, pending().size)
        fetch = { FetchResult.Failure("offline") }
        assertEquals(1, ingest(store = failing("logs", before = true)).counts["groups set aside"])
        assertContains(findings(), "ingestion.gave-up")
        assertEquals(emptyList(), pending())
        fetch = ::answer
        clock.advance(Duration.ofMinutes(1))
        assertEquals(5, ingest().counts["new"])
    }

    @Test
    fun `lost or corrupt bytes are never interpreted`() {
        assertFailsWith<Interruption> { ingest(store = failing("commit", before = true)) }
        artifacts.clear()
        fetch = { FetchResult.Failure("offline") }
        ingest()
        assertContains(findings(), "ingestion.lost-artifact")
        assertEquals(emptyList(), values())
    }

    @Test
    fun `classification refuses nothing a database would`() {
        val finding = Finding("r", QualityDimension.VALIDITY, Severity.ERROR, "synthetic", "a\u0000b\uD800")
        val broken = object : SourceService by SyntheticApiService() {
            override fun interpret(artifacts: List<Artifact>) = SyntheticApiService().interpret(artifacts).copy(problems = listOf(finding))
        }
        ingest(broken)
        assertEquals("a b ", runBlocking { memory.findings("synthetic").single().item.message })
    }

    /** The store, failing at the [nth] call of [method], or of any write if null, before or after it takes effect. */
    private fun failing(method: String?, before: Boolean, nth: Int = 1, onFailure: (String) -> Unit = {}): IngestionStore {
        var calls = 0
        val writes = setOf("open", "record", "close", "commit", "finish")
        return Proxy.newProxyInstance(javaClass.classLoader, arrayOf(IngestionStore::class.java)) { _, called, arguments ->
            val counts = if (method == null) called.name in writes else called.name == method
            val fails = counts && ++calls == nth
            fun fail(): Nothing {
                onFailure(called.name)
                throw Interruption()
            }
            if (fails && before) fail()
            val result = try {
                called.invoke(memory, *arguments.orEmpty())
            } catch (e: InvocationTargetException) {
                throw e.targetException
            }
            if (fails) fail()
            result
        } as IngestionStore
    }

    private class MemoryArtifacts : ArtifactStore {
        private val blobs = mutableMapOf<String, ByteArray>()
        val size get() = blobs.size

        fun clear() = blobs.clear()

        override suspend fun put(bytes: ByteArray) =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }.also { blobs[it] = bytes }

        override suspend fun get(sha256: String) = blobs[sha256]

        override suspend fun adopt(file: java.nio.file.Path, sha256: String) {
            blobs[sha256] = java.nio.file.Files.readAllBytes(file)
        }

        override suspend fun content(sha256: String) = blobs[sha256]?.let { observatorio.source.BytesContent(it) }

        override suspend fun check(sha256: String) = if (sha256 in blobs) ArtifactCondition.INTACT else ArtifactCondition.MISSING
    }
}
