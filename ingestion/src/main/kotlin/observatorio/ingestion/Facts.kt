package observatorio.ingestion

import java.time.Instant
import observatorio.knowledge.SeriesAssessment
import observatorio.knowledge.observation
import observatorio.source.DatasetDescriptor
import observatorio.source.Held
import observatorio.source.SeriesDescriptor
import observatorio.source.SeriesFacts
import observatorio.source.assess

/** Gathers from the log what bears on what is missing from one series. */
suspend fun IngestionStore.facts(datasetId: String, series: SeriesDescriptor): SeriesFacts {
    val logs = logs(series.seriesId)
    val cited = logs.values.flatMapTo(mutableSetOf()) { log ->
        log.revisions.flatMap { it.revision.evidence }.map { it.retrievalId } + log.evidence.map { it.evidence.retrievalId }
    }
    val retrievals = retrievalsById(cited)
    val checks = checks(series.seriesId)
    return SeriesFacts(
        held = logs.mapNotNull { (period, log) ->
            log.observation(retrieval = retrievals::getValue)?.let { period to it.candidates.last().recorded }
        }.associate { (period, it) -> period to Held(it.kind, it.missingReason) },
        checks = checks,
        notices = notices(series.seriesId),
        // Superseded once a later look found the period in order.
        quarantined = quarantine(datasetId).filter { (record, commit) ->
            record.seriesId == series.seriesId && record.periodStart != null &&
                checks.none { it.checkedAt > commit.recordedAt && record.periodStart!! in it.from..it.to && record.periodStart!! !in it.except }
        }.mapTo(mutableSetOf()) { it.item.periodStart!! },
        lastFailedAt = attempts(datasetId)
            .filter { it.distributionId == series.distributionId && series.seriesId in it.seriesIds && it.outcome != AttemptOutcome.SUCCEEDED }
            .maxOfOrNull { it.at },
    )
}

/** What is missing, late or out of date in [dataset], as one of its series sees it. For reports: nothing is fetched because of it yet. */
suspend fun IngestionStore.assess(dataset: DatasetDescriptor, series: SeriesDescriptor, now: Instant): SeriesAssessment =
    series.assess(facts(dataset.dataset.id, series), now, dataset.distribution(series.distributionId).delay)
