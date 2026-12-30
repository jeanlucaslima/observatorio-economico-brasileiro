package observatorio.economy

import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import observatorio.economy.resolverbases.EconomyResolvers
import observatorio.economy.resolverbases.NodeResolvers
import viaduct.api.context.ResolverExecutionContext
import viaduct.api.documents.GraphQLOperation
import viaduct.api.documents.QueryFromAnnotation
import viaduct.api.grts.ConsumerPriceIndex
import viaduct.api.grts.ExPostRealInterestRate
import viaduct.api.grts.Indicator
import viaduct.api.grts.PolicyRate
import viaduct.api.grts.RealRateUnavailableReason
import viaduct.api.grts.ReferencePeriod
import viaduct.api.grts.ReleaseStage
import viaduct.api.grts.Series
import viaduct.api.grts.ValueKind
import viaduct.api.resolver.Resolver

/** The catalog series this tenant treats as canonical. */
private object CanonicalSeries {
    const val SELIC_TARGET = "bcb-sgs-432"
    const val SELIC_EFFECTIVE = "bcb-sgs-11"
    const val IPCA_MONTHLY = "ibge-sidra-1737-63"
    const val IPCA_12_MONTHS = "ibge-sidra-1737-2265"
    const val IPCA_INDEX = "ibge-sidra-1737-2266"
}

private const val IPCA = "IPCA"

private fun ResolverExecutionContext<*>.series(id: String): Series = ref(globalIDFor(Series.Reflection, id))

@Resolver
class PolicyRateResolver : EconomyResolvers.PolicyRate() {
    override suspend fun resolve(ctx: Context): PolicyRate =
        PolicyRate.Builder(ctx)
            .name("Selic")
            .target(ctx.series(CanonicalSeries.SELIC_TARGET))
            .effective(ctx.series(CanonicalSeries.SELIC_EFFECTIVE))
            .build()
}

@Resolver
class ConsumerPriceIndexResolver : EconomyResolvers.ConsumerPriceIndex() {
    override suspend fun resolve(ctx: Context): ConsumerPriceIndex? =
        if (ctx.arguments.code == IPCA) ctx.ref(ctx.globalIDFor(ConsumerPriceIndex.Reflection, IPCA)) else null
}

@Resolver
class ConsumerPriceIndexNodeResolver : NodeResolvers.ConsumerPriceIndex() {
    override suspend fun resolve(ctx: Context): ConsumerPriceIndex {
        if (ctx.id.internalID != IPCA) throw NoSuchElementException("No consumer price index '${ctx.id.internalID}'")
        return ConsumerPriceIndex.Builder(ctx)
            .id(ctx.id)
            .code(IPCA)
            .name("Índice Nacional de Preços ao Consumidor Amplo")
            .indicator(ctx.ref(ctx.globalIDFor(Indicator.Reflection, "ipca")))
            .monthlyChange(ctx.series(CanonicalSeries.IPCA_MONTHLY))
            .twelveMonthChange(ctx.series(CanonicalSeries.IPCA_12_MONTHS))
            .indexLevel(ctx.series(CanonicalSeries.IPCA_INDEX))
            .build()
    }
}

@GraphQLOperation(
    """
    query(${'$'}series: ID!, ${'$'}from: Date!, ${'$'}to: Date!, ${'$'}asOf: Date, ${'$'}recordedBy: DateTime) {
      node(id: ${'$'}series) {
        ... on Series {
          observations(from: ${'$'}from, to: ${'$'}to, asOf: ${'$'}asOf, recordedBy: ${'$'}recordedBy) {
            truncated recordedBy periodStarts values kinds stages knownFrom
          }
        }
      }
    }
    """,
)
private object ObservationsQuery : QueryFromAnnotation()

@Resolver
class ExPostRealInterestRateResolver : EconomyResolvers.ExPostRealInterestRate() {
    private class Inputs(val rates: List<RateInput>, val stages: List<ReleaseStage>, val knownFrom: List<LocalDate>, val recordedBy: Instant?)

    override suspend fun resolve(ctx: Context): ExPostRealInterestRate {
        val month = YearMonth.from(ctx.arguments.month)
        val window = realRateWindow(month)
        val selic = ctx.read(CanonicalSeries.SELIC_EFFECTIVE, window, ctx.arguments.recordedBy)
        // Both inputs must come from the same state of the log, even if a commit lands in between.
        val ipca = ctx.read(CanonicalSeries.IPCA_12_MONTHS, month.atDay(1)..month.atDay(1), selic.recordedBy)

        val result = ExPostRealInterestRate.Builder(ctx)
            .period(ReferencePeriod.Builder(ctx).start(window.start).end(window.endInclusive).startAt(null).endAt(null).build())
            .asOf(ctx.arguments.asOf)
            .recordedBy(selic.recordedBy)
            .formula(REAL_RATE_FORMULA)
            .inputs(listOf(ctx.series(CanonicalSeries.SELIC_EFFECTIVE), ctx.series(CanonicalSeries.IPCA_12_MONTHS)))

        return when (val rate = exPostRealRate(window, selic.rates, ipca.rates.singleOrNull())) {
            is RealRate.Available -> result
                .nominalPercent(rate.nominalPercent)
                .inflationPercent(rate.inflationPercent)
                .realPercent(rate.realPercent)
                .stage(combine(selic.stages + ipca.stages))
                .knownFrom((selic.knownFrom + ipca.knownFrom).max())
                .unavailableReason(null)
                .build()
            is RealRate.Missing -> result
                .nominalPercent(null)
                .inflationPercent(null)
                .realPercent(null)
                .stage(null)
                .knownFrom(null)
                .unavailableReason(RealRateUnavailableReason.valueOf(rate.reason.name))
                .build()
        }
    }

    private suspend fun Context.read(series: String, window: ClosedRange<LocalDate>, recordedBy: Instant?): Inputs {
        val variables = mapOf(
            "series" to globalIDStringFor(Series.Reflection, series),
            "from" to window.start,
            "to" to window.endInclusive,
            "asOf" to arguments.asOf,
            "recordedBy" to recordedBy,
        )
        val node = query(ObservationsQuery, variables).getNodeOrThrow() as Series
        val table = checkNotNull(node.getObservationsOrThrow()) { "Series $series returned no table" }
        check(!table.getTruncatedOrThrow()) { "Series $series has more observations than expected" }
        val values = table.getValuesOrThrow()
        val kinds = table.getKindsOrThrow()
        val rates = table.getPeriodStartsOrThrow().mapIndexed { i, date ->
            RateInput(date, values[i], kinds[i] == ValueKind.OBSERVED)
        }
        return Inputs(rates, table.getStagesOrThrow(), table.getKnownFromOrThrow(), table.getRecordedByOrThrow())
    }

    private fun combine(stages: List<ReleaseStage>) = when {
        ReleaseStage.PROVISIONAL in stages -> ReleaseStage.PROVISIONAL
        stages.all { it == ReleaseStage.FINAL } -> ReleaseStage.FINAL
        else -> ReleaseStage.UNSPECIFIED
    }
}
