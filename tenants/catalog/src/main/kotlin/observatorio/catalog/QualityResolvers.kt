package observatorio.catalog

import observatorio.catalog.resolverbases.RetrievalResolvers
import observatorio.catalog.resolverbases.SeriesResolvers
import observatorio.knowledge.ArtifactPointer as KnownPointer
import observatorio.knowledge.CatalogReader
import observatorio.knowledge.Freshness
import observatorio.knowledge.FreshnessReader
import observatorio.knowledge.FreshnessReport
import observatorio.knowledge.ObservationReader
import viaduct.api.FieldValue
import viaduct.api.context.ResolverExecutionContext
import viaduct.api.grts.Acquisition
import viaduct.api.grts.ArtifactPointer
import viaduct.api.grts.Dataset
import viaduct.api.grts.Finding
import viaduct.api.grts.FindingSeverity
import viaduct.api.grts.FreshnessAssessment
import viaduct.api.grts.FreshnessStatus
import viaduct.api.grts.QuarantinedRecord
import viaduct.api.grts.Retrieval
import viaduct.api.grts.SeriesCoverage
import viaduct.api.resolver.Resolver
import viaduct.apiannotations.ExperimentalApi

@OptIn(ExperimentalApi::class)
@Resolver(objectValueFragment = "fragment _ on Series { id }")
class SeriesCoverageResolver(
    private val observations: ObservationReader,
    private val freshness: FreshnessReader,
) : SeriesResolvers.Coverage() {
    override suspend fun batchResolve(contexts: List<Context>): List<FieldValue<SeriesCoverage?>> {
        val series = contexts.map { it.getObjectValue().getIdOrThrow().internalID }
        val found = observations.coverage(series.toSet())
        // Assessing takes a good deal longer than the rest, so only on demand.
        val asked = contexts.zip(series).filter { (ctx, _) -> ctx.selections().selectedFieldCoordinates().any { it.fieldName == "freshness" } }
        val reports = if (asked.isEmpty()) emptyMap() else freshness.freshness(asked.mapTo(mutableSetOf()) { it.second })
        return contexts.zip(series).map { (ctx, id) ->
            val coverage = found[id] ?: return@map FieldValue.ofValue(null)
            val result = SeriesCoverage.Builder(ctx)
                .firstPeriodStart(coverage.firstPeriodStart)
                .lastPeriodStart(coverage.lastPeriod?.start)
                .lastPeriodEnd(coverage.lastPeriod?.end)
                .lastValuePeriodStart(coverage.lastValuePeriodStart)
                .periodCount(coverage.periodCount)
                .missingCount(coverage.missingCount)
                .lastRecordedAt(coverage.lastRecordedAt)
                .lastCheckedAt(coverage.lastCheckedAt)
            reports[id]?.let { result.freshness(it.toGraph(ctx)) }
            FieldValue.ofValue(result.build())
        }
    }
}

@Resolver(objectValueFragment = "fragment _ on Series { id }")
class SeriesFindingsResolver(private val observations: ObservationReader) : SeriesResolvers.Findings() {
    override suspend fun resolve(ctx: Context) = observations.findingsAbout(
        ctx.getObjectValue().getIdOrThrow().internalID, ctx.arguments.periodStart, listLimit(ctx.arguments.limit),
    ).map { (it, commit) ->
        Finding.Builder(ctx)
            .ruleId(it.ruleId)
            .dimension(it.dimension.name)
            .severity(FindingSeverity.valueOf(it.severity.name))
            .message(it.message)
            .periodStart(it.periodStart)
            .dataset(ctx.ref(ctx.globalIDFor(Dataset.Reflection, it.datasetId)))
            .evidence(it.evidence.toGraph(ctx))
            .recordedIn(commit.toGraph(ctx))
            .build()
    }
}

@Resolver(objectValueFragment = "fragment _ on Series { id }")
class SeriesQuarantinedResolver(private val observations: ObservationReader) : SeriesResolvers.Quarantined() {
    override suspend fun resolve(ctx: Context) = observations.quarantinedOf(
        ctx.getObjectValue().getIdOrThrow().internalID, ctx.arguments.periodStart, listLimit(ctx.arguments.limit),
    ).map { (it, commit) ->
        QuarantinedRecord.Builder(ctx)
            .periodStart(it.periodStart)
            .content(it.content)
            .reasons(it.reasons)
            .evidence(it.evidence.toGraph(ctx))
            .recordedIn(commit.toGraph(ctx))
            .build()
    }
}

@Resolver(objectValueFragment = "fragment _ on Retrieval { id }")
class RetrievalAcquisitionResolver(private val catalog: CatalogReader) : RetrievalResolvers.Acquisition() {
    override suspend fun batchResolve(contexts: List<Context>): List<FieldValue<Acquisition?>> {
        val ids = contexts.map { it.getObjectValue().getIdOrThrow().internalID }
        val found = catalog.acquisitionsOf(ids.toSet())
        return contexts.zip(ids).map { (ctx, id) ->
            FieldValue.ofValue(
                found[id]?.let {
                    Acquisition.Builder(ctx)
                        .actor(it.actor)
                        .acquiredAt(it.acquiredAt)
                        .sourcePage(it.sourcePage)
                        .originUrl(it.originUrl)
                        .fileName(it.fileName)
                        .note(it.note)
                        .build()
                },
            )
        }
    }
}

private fun FreshnessReport.toGraph(ctx: ResolverExecutionContext<*>): FreshnessAssessment =
    FreshnessAssessment.Builder(ctx)
        .status(if (freshness == Freshness.FRESHNESS_UNKNOWN) FreshnessStatus.UNKNOWN else FreshnessStatus.valueOf(freshness.name))
        .reason(reason)
        .nextExpectedAt(nextExpectedAt)
        .assessedAt(assessedAt)
        .build()

internal fun List<KnownPointer>.toGraph(ctx: ResolverExecutionContext<*>): List<ArtifactPointer> = map {
    ArtifactPointer.Builder(ctx)
        .retrieval(ctx.ref(ctx.globalIDFor(Retrieval.Reflection, it.retrievalId)))
        .locator(it.locator)
        .build()
}
