package observatorio.catalog

import observatorio.catalog.resolverbases.SeriesResolvers
import observatorio.knowledge.ObservationQuery
import observatorio.knowledge.ObservationReader
import observatorio.knowledge.Revision as KnownRevision
import viaduct.api.context.ResolverExecutionContext
import viaduct.api.grts.Evidence
import viaduct.api.grts.EvidenceClaim
import viaduct.api.grts.KnownFromBasis
import viaduct.api.grts.Methodology
import viaduct.api.grts.Observation
import viaduct.api.grts.ObservationTable
import viaduct.api.grts.ReferencePeriod
import viaduct.api.grts.ReleaseStage
import viaduct.api.grts.Retrieval
import viaduct.api.grts.Revision
import viaduct.api.grts.ValueKind
import viaduct.api.resolver.Resolver

private const val MAX_OBSERVATIONS = 10_000

@Resolver(objectValueFragment = "fragment _ on Series { id }")
class SeriesObservationsResolver(private val observations: ObservationReader) : SeriesResolvers.Observations() {
    override suspend fun resolve(ctx: Context): ObservationTable {
        val args = ctx.arguments
        require(args.limit in 1..MAX_OBSERVATIONS) { "limit must be between 1 and $MAX_OBSERVATIONS" }
        val page = observations.observations(
            ObservationQuery(ctx.getObjectValue().getIdOrThrow().internalID, args.from, args.to, args.asOf, args.limit),
        )
        // Every column maps the same rows, which is what guarantees alignment.
        val rows = page.observations
        return ObservationTable.Builder(ctx)
            .count(rows.size)
            .truncated(page.truncated)
            .asOf(args.asOf)
            .periodStarts(rows.map { it.period.start })
            .periodEnds(rows.map { it.period.end })
            .startTimes(rows.map { it.period.startAt })
            .values(rows.map { it.current.recorded.value })
            .kinds(rows.map { ValueKind.valueOf(it.current.recorded.kind.name) })
            .stages(rows.map { ReleaseStage.valueOf(it.current.recorded.stage.name) })
            .knownFrom(rows.map { it.current.availability.knownFrom })
            .build()
    }
}

@Resolver(objectValueFragment = "fragment _ on Series { id }")
class SeriesObservationResolver(private val observations: ObservationReader) : SeriesResolvers.Observation() {
    override suspend fun resolve(ctx: Context): Observation? {
        val args = ctx.arguments
        val observation = observations.observation(
            ctx.getObjectValue().getIdOrThrow().internalID,
            args.periodStart,
            args.startAt,
            args.asOf,
        ) ?: return null
        val revisions = observation.revisions.map { it.toGraph(ctx) }
        val current = observation.current.recorded
        return Observation.Builder(ctx)
            .period(
                ReferencePeriod.Builder(ctx)
                    .start(observation.period.start)
                    .end(observation.period.end)
                    .startAt(observation.period.startAt)
                    .endAt(observation.period.endAt)
                    .build(),
            )
            .value(current.value)
            .kind(ValueKind.valueOf(current.kind.name))
            .stage(ReleaseStage.valueOf(current.stage.name))
            .revision(revisions.last())
            .revisions(revisions)
            .build()
    }
}

private fun KnownRevision.toGraph(ctx: ResolverExecutionContext<*>): Revision =
    Revision.Builder(ctx)
        .number(number)
        .value(recorded.value)
        .kind(ValueKind.valueOf(recorded.kind.name))
        .stage(ReleaseStage.valueOf(recorded.stage.name))
        .publishedOn(recorded.publishedOn)
        .sourceModifiedOn(recorded.sourceModifiedOn)
        .knownFrom(availability.knownFrom)
        .knownFromBasis(KnownFromBasis.valueOf(availability.basis.name))
        .methodology(recorded.methodologyId?.let { ctx.ref(ctx.globalIDFor(Methodology.Reflection, it)) })
        .evidence(
            recorded.evidence.map {
                Evidence.Builder(ctx)
                    .claim(EvidenceClaim.valueOf(it.claim.name))
                    .locator(it.locator)
                    .retrieval(ctx.ref(ctx.globalIDFor(Retrieval.Reflection, it.retrievalId)))
                    .build()
            },
        )
        .build()
