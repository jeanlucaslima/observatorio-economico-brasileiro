package observatorio.source

import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import observatorio.knowledge.Retrieval
import observatorio.knowledge.dateRevision

/** What every [SourceService] must do. Real services should run this too, with recorded answers. */
abstract class SourceServiceContract {
    protected abstract val service: SourceService

    /** A window for which [answer] has data. */
    protected abstract val need: SyncNeed

    protected abstract val retrievedAt: Instant

    protected abstract fun answer(request: SourceRequest): ByteArray

    /** Fetches a group as an engine would, following up until nothing new is asked for. */
    protected fun fetch(group: RequestGroup, at: Instant = retrievedAt): List<Artifact> {
        val artifacts = LinkedHashMap<String, Artifact>()
        val pending = ArrayDeque(group.requests)
        while (pending.isNotEmpty()) {
            val request = pending.removeFirst()
            if (request.key in artifacts) continue
            val bytes = answer(request)
            val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            val dataset = service.datasets.single { d -> d.distributions.any { it.distribution.id == request.distributionId } }.dataset.id
            val retrieval = Retrieval("r${artifacts.size + 1}", dataset, request.distributionId, at, request.uri.toString(), hash)
            artifacts[request.key] = Artifact(retrieval, request.key, bytes).also { pending += service.followUps(it) }
        }
        return artifacts.values.toList()
    }

    @Test
    fun `plans groups that cover the whole need`() {
        val groups = service.plan(need)
        assertEquals(groups, service.plan(need), "planning must be repeatable")
        need.seriesIds.forEach { series ->
            val windows = groups.filter { series in it.seriesIds }.sortedBy { it.from }
            var covered: LocalDate = need.from.minusDays(1)
            windows.forEach {
                assertTrue(it.from <= covered.plusDays(1), "$series has a hole before ${it.from}")
                covered = maxOf(covered, it.to)
            }
            assertTrue(covered >= need.to, "$series is only planned up to $covered")
        }
        groups.flatMap { it.requests }.forEach { assertEquals(need.distributionId, it.distributionId) }
    }

    @Test
    fun `interprets the same artifacts the same way`() {
        service.plan(need).forEach { group ->
            val artifacts = fetch(group)
            val before = artifacts.map { it.bytes.copyOf() }
            val first = service.interpret(artifacts)
            assertEquals(first, service.interpret(artifacts))
            artifacts.zip(before) { artifact, bytes -> assertContentEquals(bytes, artifact.bytes, "artifacts must not be changed") }
        }
    }

    @Test
    fun `emits only valid, traceable values for series it describes`() {
        val interpretations = service.plan(need).map { it to service.interpret(fetch(it)) }
        assertTrue(interpretations.any { it.second.candidates.isNotEmpty() }, "the sample answer has no data")
        interpretations.forEach { (group, result) ->
            assertEquals(emptyList(), result.problems)
            val artifacts = fetch(group).associate { it.retrieval.id to it.retrieval }
            val described = service.datasets.flatMap { dataset -> dataset.series.map { it.seriesId to dataset.dataset } }.toMap()
            result.candidates.forEach { candidate ->
                dateRevision(candidate.toRevision(), described.getValue(candidate.seriesId)) { artifacts.getValue(it) }
            }
            result.covers.forEach { assertTrue(it.seriesId in described) }
        }
    }
}
