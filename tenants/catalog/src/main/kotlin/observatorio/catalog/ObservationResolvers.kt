package observatorio.catalog

import observatorio.catalog.resolverbases.SeriesResolvers
import observatorio.knowledge.Commit as KnownCommit
import observatorio.knowledge.EvidenceClaim as KnownClaim
import observatorio.knowledge.Observation as KnownObservation
import observatorio.knowledge.ObservationQuery
import observatorio.knowledge.ObservationReader
import observatorio.knowledge.Revision as KnownRevision
import viaduct.api.context.ResolverExecutionContext
import viaduct.api.grts.Commit
import viaduct.api.grts.CurrentBasis
import viaduct.api.grts.Evidence
import viaduct.api.grts.EvidenceClaim
import viaduct.api.grts.KnownFromBasis
import viaduct.api.grts.Methodology
import viaduct.api.grts.MissingReason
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
            ObservationQuery(
                ctx.getObjectValue().getIdOrThrow().internalID, args.from, args.to, args.asOf, args.limit, args.recordedBy,
            ),
        )
        // Every column maps the same rows, which is what guarantees alignment.
        val rows = page.observations
        return ObservationTable.Builder(ctx)
            .count(rows.size)
            .truncated(page.truncated)
            .asOf(args.asOf)
            .recordedBy(page.recordedBy)
            .periodStarts(rows.map { it.period.start })
            .periodEnds(rows.map { it.period.end })
            .startTimes(rows.map { it.period.startAt })
            .values(rows.map { it.current?.recorded?.value })
            .kinds(rows.map { it.graphKind() })
            .stages(rows.map { it.graphStage() })
            .knownFrom(rows.map { row -> row.candidates.maxOf { it.availability.knownFrom } })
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
            args.recordedBy,
        ) ?: return null
        val revisions = observation.revisions.associateWith { it.toGraph(ctx) }
        return Observation.Builder(ctx)
            .period(
                ReferencePeriod.Builder(ctx)
                    .start(observation.period.start)
                    .end(observation.period.end)
                    .startAt(observation.period.startAt)
                    .endAt(observation.period.endAt)
                    .build(),
            )
            .value(observation.current?.recorded?.value)
            .kind(observation.graphKind())
            .stage(observation.graphStage())
            .revision(observation.current?.let(revisions::getValue))
            .currentBasis(CurrentBasis.valueOf(observation.currentBasis.name))
            .candidates(observation.candidates.map(revisions::getValue))
            .revisions(revisions.values.toList())
            .build()
    }
}

private fun KnownObservation.graphKind() =
    current?.let { ValueKind.valueOf(it.recorded.kind.name) } ?: ValueKind.AMBIGUOUS

private fun KnownObservation.graphStage() =
    current?.let { ReleaseStage.valueOf(it.recorded.stage.name) } ?: ReleaseStage.UNSPECIFIED

private fun KnownCommit.toGraph(ctx: ResolverExecutionContext<*>): Commit =
    Commit.Builder(ctx)
        .commitId(id)
        .recordedAt(recordedAt)
        .serviceId(interpreter.serviceId)
        .parserVersion(interpreter.version)
        .build()

private fun KnownRevision.toGraph(ctx: ResolverExecutionContext<*>): Revision =
    Revision.Builder(ctx)
        .revisionId(id)
        .number(number)
        .value(recorded.value)
        .kind(ValueKind.valueOf(recorded.kind.name))
        .missingReason(recorded.missingReason?.let { MissingReason.valueOf(it.name) })
        .stage(ReleaseStage.valueOf(recorded.stage.name))
        .publishedOn(recorded.publishedOn)
        .sourceModifiedOn(recorded.sourceModifiedOn)
        .knownFrom(availability.knownFrom)
        .knownFromBasis(KnownFromBasis.valueOf(availability.basis.name))
        .methodology(recorded.methodologyId?.let { ctx.ref(ctx.globalIDFor(Methodology.Reflection, it)) })
        .recordedIn(recordedIn?.toGraph(ctx))
        .evidence(
            evidence.map { entry ->
                val it = entry.evidence
                Evidence.Builder(ctx)
                    .claim(EvidenceClaim.valueOf(it.claim.name))
                    .locator(it.locator)
                    .date(it.date)
                    .supersededRevisionId(it.refersTo.takeIf { _ -> it.claim == KnownClaim.SUPERSEDES })
                    .recordedIn(entry.commit.toGraph(ctx))
                    .retrieval(ctx.ref(ctx.globalIDFor(Retrieval.Reflection, it.retrievalId)))
                    .build()
            },
        )
        .build()
