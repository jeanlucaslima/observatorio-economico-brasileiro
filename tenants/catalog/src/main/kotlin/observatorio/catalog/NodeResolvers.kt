package observatorio.catalog

import observatorio.catalog.resolverbases.NodeResolvers
import observatorio.knowledge.CatalogReader
import viaduct.api.FieldValue
import viaduct.api.grts.Dataset
import viaduct.api.grts.Distribution
import viaduct.api.grts.Frequency
import viaduct.api.grts.Indicator
import viaduct.api.grts.Methodology
import viaduct.api.grts.Retrieval
import viaduct.api.grts.Series
import viaduct.api.grts.SeriesDimension
import viaduct.api.grts.SeriesOrigin
import viaduct.api.grts.Source
import viaduct.api.grts.Transformation
import viaduct.api.grts.Unit
import viaduct.api.resolver.Resolver

/** Loads every requested ID in one call and reports each unknown ID as an error on its own node. */
internal suspend fun <C, T, R> loadNodes(
    contexts: List<C>,
    id: (C) -> String,
    load: suspend (Set<String>) -> Map<String, T>,
    build: (C, T) -> R,
): Map<C, FieldValue<R>> {
    // Nothing has an ID that cannot be read, so it is as unknown as any other.
    val found = load(contexts.map(id).filterTo(mutableSetOf()) { '\u0000' !in it })
    return contexts.associateWith { ctx ->
        found[id(ctx)]?.let { FieldValue.ofValue(build(ctx, it)) }
            ?: FieldValue.ofError(NoSuchElementException("Nothing found with ID '${id(ctx)}'"))
    }
}

@Resolver
class SourceNodeResolver(private val catalog: CatalogReader) : NodeResolvers.Source() {
    override suspend fun batchResolve(contexts: List<Context>) =
        loadNodes(contexts, { it.id.internalID }, catalog::sourcesById) { ctx, source ->
            Source.Builder(ctx).id(ctx.id).code(source.code).name(source.name).url(source.url).build()
        }
}

@Resolver
class DatasetNodeResolver(private val catalog: CatalogReader) : NodeResolvers.Dataset() {
    override suspend fun batchResolve(contexts: List<Context>) =
        loadNodes(contexts, { it.id.internalID }, catalog::datasetsById) { ctx, dataset ->
            Dataset.Builder(ctx)
                .id(ctx.id)
                .code(dataset.code)
                .title(dataset.title)
                .url(dataset.url)
                .license(dataset.license)
                .publisher(ctx.ref(ctx.globalIDFor(Source.Reflection, dataset.publisherId)))
                .build()
        }
}

@Resolver
class DistributionNodeResolver(private val catalog: CatalogReader) : NodeResolvers.Distribution() {
    override suspend fun batchResolve(contexts: List<Context>) =
        loadNodes(contexts, { it.id.internalID }, catalog::distributionsById) { ctx, distribution ->
            Distribution.Builder(ctx)
                .id(ctx.id)
                .title(distribution.title)
                .url(distribution.url)
                .dataset(ctx.ref(ctx.globalIDFor(Dataset.Reflection, distribution.datasetId)))
                .build()
        }
}

@Resolver
class IndicatorNodeResolver(private val catalog: CatalogReader) : NodeResolvers.Indicator() {
    override suspend fun batchResolve(contexts: List<Context>) =
        loadNodes(contexts, { it.id.internalID }, catalog::indicatorsById) { ctx, indicator ->
            Indicator.Builder(ctx)
                .id(ctx.id)
                .code(indicator.code)
                .name(indicator.name)
                .description(indicator.description)
                .producer(ctx.ref(ctx.globalIDFor(Source.Reflection, indicator.producerId)))
                .methodologies(indicator.methodologyIds.map { ctx.ref(ctx.globalIDFor(Methodology.Reflection, it)) })
                .build()
        }
}

@Resolver
class MethodologyNodeResolver(private val catalog: CatalogReader) : NodeResolvers.Methodology() {
    override suspend fun batchResolve(contexts: List<Context>) =
        loadNodes(contexts, { it.id.internalID }, catalog::methodologiesById) { ctx, methodology ->
            Methodology.Builder(ctx)
                .id(ctx.id)
                .title(methodology.title)
                .summary(methodology.summary)
                .url(methodology.url)
                .effectiveFrom(methodology.effectiveFrom)
                .effectiveTo(methodology.effectiveTo)
                .build()
        }
}

@Resolver
class SeriesNodeResolver(private val catalog: CatalogReader) : NodeResolvers.Series() {
    override suspend fun batchResolve(contexts: List<Context>) =
        loadNodes(contexts, { it.id.internalID }, catalog::seriesById) { ctx, series ->
            Series.Builder(ctx)
                .id(ctx.id)
                .externalCode(series.externalCode)
                .title(series.title)
                .frequency(Frequency.valueOf(series.frequency.name))
                .transformation(Transformation.valueOf(series.transformation.name))
                .unit(Unit.Builder(ctx).code(series.unit.code).name(series.unit.name).symbol(series.unit.symbol).build())
                .dimensions(
                    series.dimensions.map {
                        SeriesDimension.Builder(ctx)
                            .dimension(it.dimension)
                            .scheme(it.scheme)
                            .code(it.code)
                            .label(it.label)
                            .build()
                    },
                )
                .indicator(ctx.ref(ctx.globalIDFor(Indicator.Reflection, series.indicatorId)))
                .dataset(ctx.ref(ctx.globalIDFor(Dataset.Reflection, series.datasetId)))
                .measuredThrough(series.measuredThrough?.toString())
                .origin(SeriesOrigin.valueOf(series.origin.name))
                .build()
        }
}

@Resolver
class RetrievalNodeResolver(private val catalog: CatalogReader) : NodeResolvers.Retrieval() {
    override suspend fun batchResolve(contexts: List<Context>) =
        loadNodes(contexts, { it.id.internalID }, catalog::retrievalsById) { ctx, retrieval ->
            Retrieval.Builder(ctx)
                .id(ctx.id)
                .retrievedAt(retrieval.retrievedAt)
                .requestUrl(retrieval.requestUrl)
                .contentSha256(retrieval.contentSha256)
                .contentType(retrieval.contentType)
                .byteCount(retrieval.byteCount)
                .httpStatus(retrieval.httpStatus)
                .retained(retrieval.retained)
                .distribution(ctx.ref(ctx.globalIDFor(Distribution.Reflection, retrieval.distributionId)))
                .dataset(ctx.ref(ctx.globalIDFor(Dataset.Reflection, retrieval.datasetId)))
                .build()
        }
}
