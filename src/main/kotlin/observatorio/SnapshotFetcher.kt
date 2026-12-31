package observatorio

import com.fasterxml.jackson.databind.json.JsonMapper
import java.time.LocalDate
import observatorio.connectors.SegmentSumService
import observatorio.ingestion.FetchResult
import observatorio.ingestion.Fetcher
import observatorio.ingestion.IngestionStore
import observatorio.knowledge.InstitutionStatement
import observatorio.knowledge.MissingReason
import observatorio.knowledge.Observation
import observatorio.knowledge.ObservationQuery
import observatorio.knowledge.ValueKind
import observatorio.source.CalculatesSeries
import observatorio.source.SourceRequest
import observatorio.source.SourceService

/**
 * Answers the requests of services that calculate, from [store] and without the network. Passes on all others.
 *
 * The same knowledge gives the same bytes, so a night that brings nothing new keeps no new artifact.
 */
class SnapshotFetcher(private val store: IngestionStore, services: List<SourceService>, private val others: Fetcher) : Fetcher {
    private val calculators = services.filterIsInstance<CalculatesSeries>().associateBy { service -> service.datasets.single().distributions.single().distribution.id }

    override suspend fun fetch(request: SourceRequest): FetchResult {
        val service = calculators[request.distributionId] ?: return others.fetch(request)
        return FetchResult.Answer(200, json.writeValueAsBytes(snapshot(service, service.window(request))), mapOf("content-type" to "application/json"))
    }

    private suspend fun snapshot(service: CalculatesSeries, window: ClosedRange<LocalDate>): Map<String, Any> {
        val series = service.sums.flatMapTo(sortedSetOf()) { it.inputs.values }
        // A quarter each, so far below the limit. If ever not, a period would lack inputs and have no total.
        val held = series.associateWith { id ->
            store.observations(ObservationQuery(id, window.start, window.endInclusive, limit = MAX_PERIODS)).observations.associateBy { it.period.start }
        }
        val periods = service.sums.map { it.register }.distinct().sorted().flatMap { register ->
            store.registerPeriods(register).filter { it in window }.map { start -> period(service, register, start, held) }
        }
        return linkedMapOf("snapshot" to 1, "periods" to periods)
    }

    private suspend fun period(service: CalculatesSeries, register: String, start: LocalDate, held: Map<String, Map<LocalDate, Observation>>): Map<String, Any> {
        val sums = service.sums.filter { it.register == register }
        val segments = sums.flatMapTo(mutableSetOf()) { it.segments }
        val listed = store.register(register, start).map { it.item }
        val members = listed.filter { it.attributes[InstitutionStatement.SEGMENT] in segments }
        // Of the members and of whatever they belong to, in any register.
        val groups = service.registers.flatMap { store.register(it, start) }.groupBy({ it.item.institutionId }, { it.item.groupIds }).mapValues { (_, all) -> all.flatten().toSortedSet() }
        val related = sortedSetOf<String>()
        val open = ArrayDeque(members.map { it.institutionId })
        while (open.isNotEmpty()) open.removeFirst().let { if (related.add(it)) open += groups[it].orEmpty() }
        val inputs = members.flatMap { member -> sums.mapNotNull { sum -> sum.inputs[member.institutionId]?.let { it to member.institutionId } } }.distinct().sortedBy { it.first }
        return linkedMapOf(
            "register" to register, "start" to "$start", "end" to "${listed.first().period.end}",
            "institutions" to members.map { linkedMapOf("id" to it.institutionId, "name" to it.name, "segment" to it.attributes[InstitutionStatement.SEGMENT]) },
            "memberships" to related.filter { !groups[it].isNullOrEmpty() }.map { linkedMapOf("id" to it, "groups" to groups.getValue(it)) },
            "values" to inputs.map { (series, member) -> linkedMapOf("series" to series, "institution" to member) + state(held.getValue(series)[start]) },
        )
    }

    private fun state(observation: Observation?): Map<String, String> {
        val current = observation?.current ?: return mapOf("state" to if (observation == null) SegmentSumService.NOT_HELD else SegmentSumService.UNSETTLED)
        val recorded = current.recorded
        val state = when {
            recorded.kind == ValueKind.OBSERVED -> SegmentSumService.VALUE
            recorded.kind == ValueKind.MISSING && recorded.missingReason in setOf(MissingReason.NOT_STATED, MissingReason.UNAVAILABLE) -> SegmentSumService.NOT_REPORTED
            else -> SegmentSumService.UNSETTLED
        }
        return linkedMapOf("state" to state, "revision" to current.id) + (recorded.value?.let { mapOf("value" to it.toPlainString()) }.orEmpty())
    }

    private companion object {
        const val MAX_PERIODS = 1000
        val json: JsonMapper = JsonMapper.builder().build()
    }
}
