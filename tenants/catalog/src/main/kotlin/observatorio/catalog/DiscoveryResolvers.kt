package observatorio.catalog

import observatorio.catalog.resolverbases.CatalogResolvers
import observatorio.catalog.resolverbases.DatasetResolvers
import observatorio.catalog.resolverbases.IndicatorResolvers
import observatorio.catalog.resolverbases.SourceResolvers
import observatorio.knowledge.CatalogReader
import observatorio.knowledge.DimensionFilter
import observatorio.knowledge.Frequency
import observatorio.knowledge.ObservationReader
import observatorio.knowledge.SeriesFilter
import viaduct.api.grts.Dataset
import viaduct.api.grts.DimensionFacet
import viaduct.api.grts.DimensionValue
import viaduct.api.grts.DimensionValuePage
import viaduct.api.grts.Indicator
import viaduct.api.grts.IndicatorPage
import viaduct.api.grts.RecordingSpan
import viaduct.api.grts.Series
import viaduct.api.grts.SeriesFilter as GraphFilter
import viaduct.api.grts.SeriesPage
import viaduct.api.grts.Source
import viaduct.api.resolver.Resolver

private const val MAX_LIST = 500

internal fun listLimit(limit: Int): Int {
    require(limit in 1..MAX_LIST) { "limit must be between 1 and $MAX_LIST" }
    return limit
}

internal fun listOffset(offset: Int): Int {
    require(offset >= 0) { "offset must not be negative" }
    return offset
}

private fun known(filter: GraphFilter?) = SeriesFilter(
    indicatorId = filter?.indicatorId?.internalID,
    datasetId = filter?.datasetId?.internalID,
    frequency = filter?.frequency?.let { Frequency.valueOf(it.name) },
    dimensions = filter?.dimensions.orEmpty().map { DimensionFilter(it.dimension, it.code, it.scheme) },
)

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
        catalog.indicators(ctx.arguments.search, listLimit(ctx.arguments.limit), listOffset(ctx.arguments.offset))
            .map { ctx.ref(ctx.globalIDFor(Indicator.Reflection, it.id)) }
}

@Resolver
class CatalogSeriesResolver(private val catalog: CatalogReader) : CatalogResolvers.Series() {
    override suspend fun resolve(ctx: Context) =
        catalog.series(known(ctx.arguments.filter), listLimit(ctx.arguments.limit), listOffset(ctx.arguments.offset))
            .map { ctx.ref(ctx.globalIDFor(Series.Reflection, it.id)) }
}

@Resolver
class CatalogSearchResolver(private val catalog: CatalogReader) : CatalogResolvers.Search() {
    override suspend fun resolve(ctx: Context): SeriesPage {
        val args = ctx.arguments
        val page = catalog.searchSeries(args.text, known(args.filter), listLimit(args.limit), listOffset(args.offset))
        return SeriesPage.Builder(ctx)
            .total(page.total)
            .offset(args.offset)
            .series(page.items.map { ctx.ref(ctx.globalIDFor(Series.Reflection, it)) })
            .build()
    }
}

@Resolver
class CatalogIndicatorPageResolver(private val catalog: CatalogReader) : CatalogResolvers.IndicatorPage() {
    override suspend fun resolve(ctx: Context): IndicatorPage {
        val args = ctx.arguments
        val page = catalog.searchIndicators(args.search, listLimit(args.limit), listOffset(args.offset))
        return IndicatorPage.Builder(ctx)
            .total(page.total)
            .offset(args.offset)
            .indicators(page.items.map { ctx.ref(ctx.globalIDFor(Indicator.Reflection, it)) })
            .build()
    }
}

@Resolver
class CatalogDimensionsResolver(private val catalog: CatalogReader) : CatalogResolvers.Dimensions() {
    override suspend fun resolve(ctx: Context) = catalog.dimensions(known(ctx.arguments.filter)).map {
        DimensionFacet.Builder(ctx)
            .dimension(it.dimension)
            .scheme(it.scheme)
            .valueCount(it.valueCount)
            .seriesCount(it.seriesCount)
            .build()
    }
}

@Resolver
class CatalogDimensionValuesResolver(private val catalog: CatalogReader) : CatalogResolvers.DimensionValues() {
    override suspend fun resolve(ctx: Context): DimensionValuePage {
        val args = ctx.arguments
        val page = catalog.dimensionValues(
            args.dimension, args.scheme, known(args.filter), args.search, listLimit(args.limit), listOffset(args.offset),
        )
        return DimensionValuePage.Builder(ctx)
            .total(page.total)
            .offset(args.offset)
            .values(
                page.items.map {
                    DimensionValue.Builder(ctx)
                        .dimension(it.dimension)
                        .scheme(it.scheme)
                        .code(it.code)
                        .label(it.label)
                        .seriesCount(it.seriesCount)
                        .build()
                },
            )
            .build()
    }
}

@Resolver
class CatalogRecordingSpanResolver(private val observations: ObservationReader) : CatalogResolvers.RecordingSpan() {
    override suspend fun resolve(ctx: Context): RecordingSpan {
        val span = observations.recordingSpan()
        return RecordingSpan.Builder(ctx).first(span?.first).last(span?.last).build()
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
