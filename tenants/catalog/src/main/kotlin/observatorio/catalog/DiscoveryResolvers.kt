package observatorio.catalog

import observatorio.catalog.resolverbases.CatalogResolvers
import observatorio.catalog.resolverbases.DatasetResolvers
import observatorio.catalog.resolverbases.IndicatorResolvers
import observatorio.catalog.resolverbases.SourceResolvers
import observatorio.knowledge.CatalogReader
import observatorio.knowledge.DimensionFilter
import observatorio.knowledge.Frequency
import observatorio.knowledge.SeriesFilter
import viaduct.api.grts.Dataset
import viaduct.api.grts.Indicator
import viaduct.api.grts.Series
import viaduct.api.grts.Source
import viaduct.api.resolver.Resolver

private const val MAX_LIST = 500

private fun listLimit(limit: Int): Int {
    require(limit in 1..MAX_LIST) { "limit must be between 1 and $MAX_LIST" }
    return limit
}

@Resolver
class CatalogSourcesResolver(private val catalog: CatalogReader) : CatalogResolvers.Sources() {
    override suspend fun resolve(ctx: Context) =
        catalog.sources().map { ctx.ref(ctx.globalIDFor(Source.Reflection, it.id)) }
}

@Resolver
class CatalogDatasetsResolver(private val catalog: CatalogReader) : CatalogResolvers.Datasets() {
    override suspend fun resolve(ctx: Context) =
        catalog.datasets(ctx.arguments.publisherId?.internalID)
            .map { ctx.ref(ctx.globalIDFor(Dataset.Reflection, it.id)) }
}

@Resolver
class CatalogIndicatorsResolver(private val catalog: CatalogReader) : CatalogResolvers.Indicators() {
    override suspend fun resolve(ctx: Context) =
        catalog.indicators(ctx.arguments.search, listLimit(ctx.arguments.limit))
            .map { ctx.ref(ctx.globalIDFor(Indicator.Reflection, it.id)) }
}

@Resolver
class CatalogSeriesResolver(private val catalog: CatalogReader) : CatalogResolvers.Series() {
    override suspend fun resolve(ctx: Context): List<Series> {
        val filter = ctx.arguments.filter
        val query = SeriesFilter(
            indicatorId = filter?.indicatorId?.internalID,
            datasetId = filter?.datasetId?.internalID,
            frequency = filter?.frequency?.let { Frequency.valueOf(it.name) },
            dimensions = filter?.dimensions.orEmpty().map { DimensionFilter(it.dimension, it.code, it.scheme) },
        )
        return catalog.series(query, listLimit(ctx.arguments.limit))
            .map { ctx.ref(ctx.globalIDFor(Series.Reflection, it.id)) }
    }
}

@Resolver(objectValueFragment = "fragment _ on Source { id }")
class SourceDatasetsResolver(private val catalog: CatalogReader) : SourceResolvers.Datasets() {
    override suspend fun resolve(ctx: Context) =
        catalog.datasets(ctx.getObjectValue().getIdOrThrow().internalID)
            .map { ctx.ref(ctx.globalIDFor(Dataset.Reflection, it.id)) }
}

@Resolver(objectValueFragment = "fragment _ on Dataset { id }")
class DatasetSeriesResolver(private val catalog: CatalogReader) : DatasetResolvers.Series() {
    override suspend fun resolve(ctx: Context) =
        catalog.series(
            SeriesFilter(datasetId = ctx.getObjectValue().getIdOrThrow().internalID),
            listLimit(ctx.arguments.limit),
        ).map { ctx.ref(ctx.globalIDFor(Series.Reflection, it.id)) }
}

@Resolver(objectValueFragment = "fragment _ on Indicator { id }")
class IndicatorSeriesResolver(private val catalog: CatalogReader) : IndicatorResolvers.Series() {
    override suspend fun resolve(ctx: Context) =
        catalog.series(
            SeriesFilter(indicatorId = ctx.getObjectValue().getIdOrThrow().internalID),
            listLimit(ctx.arguments.limit),
        ).map { ctx.ref(ctx.globalIDFor(Series.Reflection, it.id)) }
}
