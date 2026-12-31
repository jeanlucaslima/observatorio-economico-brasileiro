package observatorio.catalog

import java.time.Instant
import java.time.LocalDate
import observatorio.catalog.resolverbases.SeriesResolvers
import observatorio.knowledge.CatalogReader
import observatorio.knowledge.Commit as KnownCommit
import observatorio.knowledge.EvidenceClaim as KnownClaim
import observatorio.knowledge.MissingReason as KnownReason
import observatorio.knowledge.Observation as KnownObservation
import observatorio.knowledge.ObservationQuery
import observatorio.knowledge.ObservationReader
import observatorio.knowledge.Retrieval as KnownRetrieval
import observatorio.knowledge.Revision as KnownRevision
import observatorio.knowledge.RevisionOrigin as KnownOrigin
import observatorio.knowledge.originOf
import observatorio.knowledge.retrievalsForOrigins
import viaduct.api.FieldValue
import viaduct.api.context.ResolverExecutionContext
import viaduct.api.grts.Commit
import viaduct.api.grts.CurrentBasis
import viaduct.api.grts.Derivation
import viaduct.api.grts.DerivationInput
import viaduct.api.grts.Evidence
import viaduct.api.grts.EvidenceClaim
import viaduct.api.grts.Institution
import viaduct.api.grts.KnownFromBasis
import viaduct.api.grts.Methodology
import viaduct.api.grts.MissingReason
import viaduct.api.grts.Observation
import viaduct.api.grts.ObservationTable
import viaduct.api.grts.ReferencePeriod
import viaduct.api.grts.ReleaseStage
import viaduct.api.grts.Retrieval
import viaduct.api.grts.Revision
import viaduct.api.grts.RevisionOrigin
import viaduct.api.grts.Series
import viaduct.api.grts.ValueKind
import viaduct.api.resolver.Resolver

private const val MAX_OBSERVATIONS = 10_000
private const val MAX_DETAILS = 200

/** The latest [last] periods if given, otherwise the earliest [limit]. */
private fun observationQuery(
    seriesId: String, from: LocalDate?, to: LocalDate?, asOf: LocalDate?, recordedBy: Instant?, limit: Int, last: Int?, max: Int,
): ObservationQuery {
    require(limit in 1..max) { "limit must be between 1 and $max" }
    require(last == null || last in 1..max) { "last must be between 1 and $max" }
    return ObservationQuery(seriesId, from, to, asOf, last ?: limit, recordedBy, latest = last != null)
}

@Resolver(objectValueFragment = "fragment _ on Series { id }")
class SeriesObservationsResolver(private val observations: ObservationReader) : SeriesResolvers.Observations() {
    override suspend fun resolve(ctx: Context): ObservationTable {
        val args = ctx.arguments
        val page = observations.observations(
            observationQuery(
                ctx.getObjectValue().getIdOrThrow().internalID, args.from, args.to, args.asOf, args.recordedBy, args.limit, args.last,
                MAX_OBSERVATIONS,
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
            .missingReasons(rows.map { it.current?.recorded?.missingReason?.toGraph() })
            .stages(rows.map { it.graphStage() })
            .knownFrom(rows.map { row -> row.candidates.maxOf { it.availability.knownFrom } })
            .revisionCounts(rows.map { it.revisions.size })
            .build()
    }
}

@Resolver(objectValueFragment = "fragment _ on Series { id }")
class SeriesObservationResolver(
    private val observations: ObservationReader,
    private val catalog: CatalogReader,
) : SeriesResolvers.Observation() {
    override suspend fun resolve(ctx: Context): Observation? {
        val args = ctx.arguments
        val observation = observations.observation(
            ctx.getObjectValue().getIdOrThrow().internalID,
            args.periodStart,
            args.startAt,
            args.asOf,
            args.recordedBy,
        ) ?: return null
        return observation.toGraph(ctx, catalog.retrievalsById(retrievalsForOrigins(listOf(observation))))
    }
}

@Resolver(objectValueFragment = "fragment _ on Series { id }")
class SeriesObservationDetailsResolver(
    private val observations: ObservationReader,
    private val catalog: CatalogReader,
) : SeriesResolvers.ObservationDetails() {
    override suspend fun resolve(ctx: Context): List<Observation> {
        val args = ctx.arguments
        val found = observations.observations(
            observationQuery(
                ctx.getObjectValue().getIdOrThrow().internalID, args.from, args.to, args.asOf, args.recordedBy, args.limit, args.last,
                MAX_DETAILS,
            ),
        ).observations
        val retrievals = catalog.retrievalsById(retrievalsForOrigins(found))
        return found.map { it.toGraph(ctx, retrievals) }
    }
}

@Resolver(objectValueFragment = "fragment _ on Series { id }")
class SeriesLatestResolver(private val observations: ObservationReader, private val catalog: CatalogReader) : SeriesResolvers.Latest() {
    override suspend fun batchResolve(contexts: List<Context>): List<FieldValue<Observation?>> {
        val series = contexts.associateWith { it.getObjectValue().getIdOrThrow().internalID }
        val found = contexts.groupBy { it.arguments.asOf to it.arguments.recordedBy }.mapValues { (times, asking) ->
            observations.latest(asking.mapTo(mutableSetOf(), series::getValue), times.first, times.second)
        }
        val retrievals = catalog.retrievalsById(retrievalsForOrigins(found.values.flatMap { it.values }))
        return contexts.map { ctx ->
            val observation = found.getValue(ctx.arguments.asOf to ctx.arguments.recordedBy)[series.getValue(ctx)]
            FieldValue.ofValue(observation?.toGraph(ctx, retrievals))
        }
    }
}

private fun KnownObservation.toGraph(ctx: ResolverExecutionContext<*>, retrievals: Map<String, KnownRetrieval>): Observation {
    val origins = revisions.mapIndexed { i, it -> it to originOf(it, revisions.getOrNull(i - 1), retrievals::getValue) }.toMap()
    val graph = revisions.associateWith { it.toGraph(ctx, origins.getValue(it)) }
    return Observation.Builder(ctx)
        .period(
            ReferencePeriod.Builder(ctx)
                .start(period.start)
                .end(period.end)
                .startAt(period.startAt)
                .endAt(period.endAt)
                .build(),
        )
        .value(current?.recorded?.value)
        .kind(graphKind())
        .stage(graphStage())
        .revision(current?.let(graph::getValue))
        .currentBasis(CurrentBasis.valueOf(currentBasis.name))
        .candidates(candidates.map(graph::getValue))
        .revisions(graph.values.toList())
        .build()
}

private fun KnownObservation.graphKind() =
    current?.let { ValueKind.valueOf(it.recorded.kind.name) } ?: ValueKind.AMBIGUOUS

private fun KnownObservation.graphStage() =
    current?.let { ReleaseStage.valueOf(it.recorded.stage.name) } ?: ReleaseStage.UNSPECIFIED

private fun KnownReason.toGraph() = MissingReason.valueOf(name)

internal fun KnownCommit.toGraph(ctx: ResolverExecutionContext<*>): Commit =
    Commit.Builder(ctx)
        .commitId(id)
        .recordedAt(recordedAt)
        .serviceId(interpreter.serviceId)
        .parserVersion(interpreter.version)
        .build()

private fun KnownRevision.toGraph(ctx: ResolverExecutionContext<*>, origin: KnownOrigin): Revision =
    Revision.Builder(ctx)
        .revisionId(id)
        .number(number)
        .origin(RevisionOrigin.valueOf(origin.name))
        .value(recorded.value)
        .kind(ValueKind.valueOf(recorded.kind.name))
        .missingReason(recorded.missingReason?.toGraph())
        .stage(ReleaseStage.valueOf(recorded.stage.name))
        .publishedOn(recorded.publishedOn)
        .sourceModifiedOn(recorded.sourceModifiedOn)
        .knownFrom(availability.knownFrom)
        .knownFromBasis(KnownFromBasis.valueOf(availability.basis.name))
        .methodology(recorded.methodologyId?.let { ctx.ref(ctx.globalIDFor(Methodology.Reflection, it)) })
        .derivation(
            recorded.derivation?.let {
                fun institutions(ids: List<String>) = ids.map { id -> ctx.ref(ctx.globalIDFor(Institution.Reflection, id)) }
                Derivation.Builder(ctx)
                    .expected(it.expected)
                    .used(it.inputs.size)
                    .inputs(
                        it.inputs.map { input ->
                            DerivationInput.Builder(ctx).revisionId(input.revisionId).series(ctx.ref(ctx.globalIDFor(Series.Reflection, input.seriesId))).build()
                        },
                    )
                    .missing(institutions(it.missing))
                    .notApplicable(institutions(it.notApplicable))
                    .build()
            },
        )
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
