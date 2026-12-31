package observatorio

import java.nio.file.Path
import java.time.InstantSource
import java.time.LocalDate
import observatorio.artifacts.FileArtifactStore
import observatorio.connectors.Portfolio
import observatorio.connectors.describe
import observatorio.ingestion.BoundedFetcher
import observatorio.ingestion.Capture
import observatorio.ingestion.CaptureRequest
import observatorio.ingestion.CaptureResult
import observatorio.ingestion.CatalogEntries
import observatorio.ingestion.ArtifactCondition
import observatorio.ingestion.CorruptArtifact
import observatorio.ingestion.Spool
import observatorio.ingestion.Execution
import observatorio.ingestion.FetchLimits
import observatorio.ingestion.Fetcher
import observatorio.ingestion.FileFetcher
import observatorio.ingestion.HttpFetcher
import observatorio.ingestion.Ingestion
import observatorio.ingestion.IngestionStore
import observatorio.ingestion.IngestionTask
import observatorio.ingestion.RoutingFetcher
import observatorio.ingestion.assess
import observatorio.knowledge.KNOWLEDGE_ZONE
import observatorio.knowledge.PeriodStatus
import observatorio.source.NeedReason
import observatorio.source.SyncNeed

/** The whole system on one database and one directory. Commands are thin wrappers around it. */
class Observatory(
    private val store: IngestionStore,
    home: Path,
    // The MDIC's workbooks are read from the inbox, where `ops/acquire-comex.sh` puts them: see `comexStat`.
    private val portfolio: Portfolio = Portfolio(comexUrl = home.toAbsolutePath().resolve("inbox/mdic-comex").toUri().toString().trimEnd('/')),
    private val limits: FetchLimits = FetchLimits(),
    private val clock: InstantSource = InstantSource.system(),
    http: Fetcher? = null,
    /** Beside the artifacts and on their filesystem, but not among them: a backup must not copy what is unfinished. */
    private val spool: Spool = Spool(home.resolve("incoming"), clock = clock),
) {
    private val artifacts = FileArtifactStore(home.resolve("artifacts"))

    /** Where a person or an agent puts files for [capture]. Nothing else on this machine can be read as a source. */
    val inbox: Path = home.resolve("inbox")
    private val fetcher = RoutingFetcher(http ?: HttpFetcher(spool = spool), FileFetcher(inbox, spool = spool))
    private val events = JsonLines(home.resolve("logs"), clock)

    /**
     * Fetches periods starting within [from]..[to], or everything up to today, for [series] or, when none is named, for
     * all but those the portfolio ingests on request only.
     */
    suspend fun ingest(series: Set<String> = emptySet(), from: LocalDate? = null, to: LocalDate? = null, trigger: String = "manual"): Execution {
        val today = clock.instant().atZone(KNOWLEDGE_ZONE).toLocalDate()
        val known = portfolio.series.map { it.id }.toSet()
        require(known.containsAll(series)) { "Unknown series ${series - known}. Known: $known" }
        val tasks = portfolio.services.flatMap { service ->
            service.datasets.flatMap { dataset ->
                // Series that share a distribution and a window are one need, so a file or a table is asked for once.
                dataset.series.filter { if (series.isEmpty()) it.seriesId !in portfolio.onRequest else it.seriesId in series }.groupBy { it.distributionId to (from ?: it.coverage.from) }
                    .map { (shared, described) ->
                        IngestionTask(service, SyncNeed(dataset.dataset.id, shared.first, described.map { it.seriesId }, shared.second, to ?: today, setOf(NeedReason.REQUESTED)))
                    }
            }
        }
        return try {
            store.register(
                CatalogEntries(portfolio.sources, portfolio.datasets, portfolio.distributions, portfolio.indicators, series = portfolio.series),
            )
            Ingestion(store, artifacts, BoundedFetcher(fetcher, limits, clock, events), clock, events, allowances = portfolio.allowances, scratch = spool)
                .run(askedOnce(tasks), trigger, resuming = portfolio.services)
        } catch (e: Exception) {
            events.record("run-aborted", mapOf("failure" to e))
            throw e
        }
    }

    /**
     * Needs of one distribution whose plans ask for exactly the same addresses become one need, from the earliest start.
     *
     * A service that reads a whole file asks for the same file whatever the window, and reads every series in it each
     * time. Its series start in different months, so without this the file would be fetched, read and compared once
     * for each distinct start: the World Bank's workbook fifteen times a night.
     */
    private fun askedOnce(tasks: List<IngestionTask>): List<IngestionTask> =
        tasks.groupBy { (service, need) ->
            val asked = try {
                service.plan(need).map { group -> group.requests.map { it.uri } }
            } catch (e: IllegalArgumentException) {
                null // The run reports it.
            }
            if (asked == null) need else Triple(service, need.distributionId, asked)
        }.values.map { same ->
            val first = same.first()
            if (same.size == 1) first else IngestionTask(first.service, first.need.copy(seriesIds = same.flatMap { it.need.seriesIds }, from = same.minOf { it.need.from }))
        }

    /**
     * Keeps files of [distributionId] as they are, read by nobody: see [Capture]. Each address is an `https` download or a
     * file under this home's `inbox`.
     */
    suspend fun capture(distributionId: String, actor: String, requests: List<CaptureRequest>): List<CaptureResult> {
        val distribution = requireNotNull(portfolio.distributions.find { it.id == distributionId }) {
            "Unknown distribution '$distributionId'. Known: ${portfolio.distributions.map { it.id }}"
        }
        store.register(CatalogEntries(portfolio.sources, portfolio.datasets, portfolio.distributions, portfolio.indicators, series = portfolio.series))
        spool.discardStale().takeIf { it.isNotEmpty() }?.let { events.record("leftovers-discarded", mapOf("files" to it)) }
        return Capture(store, artifacts, BoundedFetcher(fetcher, limits, clock, events), clock, events).run(distribution, actor, requests, portfolio.allowances[distributionId])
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

        val waiting = portfolio.datasets.flatMap { store.acquired(it.id) }.filter { !it.claimed }
        if (waiting.isNotEmpty()) {
            appendLine().appendLine("Kept as files, not interpreted: ${waiting.size} artifacts. None of this is an observation")
            waiting.groupBy { it.retrieval.distributionId }.toSortedMap().forEach { (distribution, kept) ->
                appendLine("  $distribution: ${kept.size} artifacts, ${kept.map { it.retrieval.contentSha256 }.distinct().size} distinct, ${kept.sumOf { it.retrieval.byteCount ?: 0 }} bytes, " +
                    "kept ${kept.first().retrieval.retrievedAt} to ${kept.last().retrieval.retrievedAt}")
            }
        }

        val leftovers = spool.leftovers()
        if (leftovers.isNotEmpty()) {
            appendLine().appendLine("Unfinished files: ${leftovers.size}, ${leftovers.sumOf { it.bytes }} bytes. None of this is an artifact")
            leftovers.forEach {
                val state = if (it.inUse) "being written" else if (it.address == null) "left behind, removed by the next capture" else "resumed if captured again, removed by a capture 7 days after"
                appendLine("  ${it.name}: ${it.bytes}${it.total?.let { total -> " of $total" }.orEmpty()} bytes, last written ${it.changedAt}, $state${it.address?.let { from -> ", from $from" }.orEmpty()}")
            }
        }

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
        val kept = portfolio.datasets.flatMap { store.acquired(it.id) }.map { it.retrieval.id }
        val retrievals = (portfolio.datasets.flatMap { store.groups(it.id) }.flatMap { it.retrievalIds } + kept).toSet().let { store.retrievalsById(it) }
        val bad = retrievals.values.filter { retrieval ->
            artifacts.check(retrieval.contentSha256) != ArtifactCondition.INTACT
        }.map { it.id }
        return retrievals.size - bad.size to bad
    }

    /** What is in a kept file, for deciding how to read it. Records nothing. */
    suspend fun inspect(sha256: String): String = buildString {
        when (artifacts.check(sha256)) {
            ArtifactCondition.INTACT -> Unit
            ArtifactCondition.DAMAGED -> throw CorruptArtifact(sha256)
            ArtifactCondition.MISSING -> throw IllegalArgumentException("No artifact $sha256 here")
        }
        val content = checkNotNull(artifacts.content(sha256))
        appendLine("$sha256: ${content.size} bytes, intact")
        portfolio.datasets.flatMap { store.acquired(it.id) }.filter { it.retrieval.contentSha256 == sha256 }.forEach {
            appendLine("  ${it.retrieval.distributionId}, kept ${it.retrieval.retrievedAt}, ${it.acquisition.originUrl ?: it.retrieval.requestUrl}")
        }
        spool.discardStale()
        appendLine().append(describe(content, spool))
    }

    private companion object {
        val SETTLED = setOf(PeriodStatus.RECORDED, PeriodStatus.UNAVAILABLE, PeriodStatus.SUPPRESSED)
    }
}
