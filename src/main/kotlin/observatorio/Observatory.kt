package observatorio

import java.nio.file.Path
import java.time.InstantSource
import java.time.LocalDate
import observatorio.artifacts.FileArtifactStore
import observatorio.connectors.Portfolio
import observatorio.ingestion.BoundedFetcher
import observatorio.ingestion.CatalogEntries
import observatorio.ingestion.CorruptArtifact
import observatorio.ingestion.Execution
import observatorio.ingestion.FetchLimits
import observatorio.ingestion.Fetcher
import observatorio.ingestion.HttpFetcher
import observatorio.ingestion.Ingestion
import observatorio.ingestion.IngestionStore
import observatorio.ingestion.IngestionTask
import observatorio.ingestion.assess
import observatorio.knowledge.KNOWLEDGE_ZONE
import observatorio.knowledge.PeriodStatus
import observatorio.source.NeedReason
import observatorio.source.SyncNeed

/** The whole system on one database and one directory. Commands are thin wrappers around it. */
class Observatory(
    private val store: IngestionStore,
    home: Path,
    private val portfolio: Portfolio = Portfolio(),
    private val limits: FetchLimits = FetchLimits(),
    private val clock: InstantSource = InstantSource.system(),
    private val http: Fetcher = HttpFetcher(),
) {
    private val artifacts = FileArtifactStore(home.resolve("artifacts"))
    private val events = JsonLines(home.resolve("logs"), clock)

    /** Fetches periods starting within [from]..[to], or everything up to today, for [series] or for all. */
    suspend fun ingest(series: Set<String> = emptySet(), from: LocalDate? = null, to: LocalDate? = null, trigger: String = "manual"): Execution {
        val today = clock.instant().atZone(KNOWLEDGE_ZONE).toLocalDate()
        val known = portfolio.series.map { it.id }.toSet()
        require(known.containsAll(series)) { "Unknown series ${series - known}. Known: $known" }
        val tasks = portfolio.services.flatMap { service ->
            service.datasets.flatMap { dataset ->
                dataset.series.filter { series.isEmpty() || it.seriesId in series }.map {
                    val need = SyncNeed(
                        dataset.dataset.id, it.distributionId, listOf(it.seriesId), from ?: it.coverage.from, to ?: today, setOf(NeedReason.REQUESTED),
                    )
                    IngestionTask(service, need)
                }
            }
        }
        return try {
            store.register(
                CatalogEntries(portfolio.sources, portfolio.datasets, portfolio.distributions, portfolio.indicators, series = portfolio.series),
            )
            Ingestion(store, artifacts, BoundedFetcher(http, limits, clock, events), clock, events).run(tasks, trigger)
        } catch (e: Exception) {
            events.record("run-aborted", mapOf("failure" to e))
            throw e
        }
    }

    /** What the last run did, what is wrong, and how complete each series is. For people. */
    suspend fun report(): String = buildString {
        val now = clock.instant()
        val runs = store.executions(20)
        val last = runs.firstOrNull() ?: return "Nothing has been ingested yet."
        appendLine("Last run     ${last.id}")
        appendLine("             ${last.trigger}, started ${last.startedAt}, ${last.finishedAt?.let { "finished $it" } ?: "NEVER FINISHED"}, ${last.outcome ?: "INTERRUPTED"}")
        last.requested.forEach { appendLine("  asked for  $it") }
        last.counts.forEach { (name, count) -> appendLine("  %-24s %d".format(name, count)) }
        last.missing.forEach { appendLine("  MISSING    $it") }
        runs.drop(1).count { it.finishedAt == null }.takeIf { it > 0 }?.let { appendLine("$it of the ${runs.size - 1} runs before it were interrupted") }

        for (dataset in portfolio.services.flatMap { it.datasets }) {
            val id = dataset.dataset.id
            appendLine().appendLine(id)
            val waiting = store.uninterpretedGroups(id).size
            appendLine("  ${store.groups(id).size} captures, $waiting waiting to be concluded, ${store.quarantine(id).size} quarantined records in all")
            store.findings(id).filter { it.commit.executionId == last.id }.groupBy { it.item.severity to it.item.ruleId }.forEach { (kind, found) ->
                appendLine("  ${kind.first} ${kind.second} x${found.size}, for example: ${found.first().item.message}")
            }
            for (series in dataset.series) {
                val state = store.assess(dataset, series, now)
                appendLine("  ${series.seriesId}: ${state.freshness}, complete: ${state.isComplete ?: "cannot tell"}")
                state.periods.groupBy { it.status }.toSortedMap().forEach { (status, periods) ->
                    val detail = if (status in SETTLED) "${periods.first().period.start} to ${periods.last().period.start}"
                    else periods.takeLast(5).joinToString { it.period.start.toString() }.let { if (periods.size > 5) "latest: $it" else it }
                    appendLine("    %-14s %6d  %s".format(status, periods.size, detail))
                }
                state.periods.count { !it.onCalendar }.takeIf { it > 0 }?.let { appendLine("    off calendar   %6d".format(it)) }
                if (state.revisit.isNotEmpty()) appendLine("    due for a revision check: ${state.revisit.size}")
                state.nextExpectedAt?.let { appendLine("    next expected from $it") }
            }
        }
    }

    /** Hashes every captured artifact again. Gives the number intact, and the IDs of those lost or damaged. */
    suspend fun verify(): Pair<Int, List<String>> {
        val retrievals = portfolio.datasets.flatMap { store.groups(it.id) }.flatMap { it.retrievalIds }.toSet().let { store.retrievalsById(it) }
        val bad = retrievals.values.filter { retrieval ->
            try {
                artifacts.get(retrieval.contentSha256) == null
            } catch (_: CorruptArtifact) {
                true
            }
        }.map { it.id }
        return retrievals.size - bad.size to bad
    }

    private companion object {
        val SETTLED = setOf(PeriodStatus.RECORDED, PeriodStatus.UNAVAILABLE, PeriodStatus.SUPPRESSED)
    }
}
