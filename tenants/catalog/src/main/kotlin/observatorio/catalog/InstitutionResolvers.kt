package observatorio.catalog

import observatorio.catalog.resolverbases.CatalogResolvers
import observatorio.catalog.resolverbases.InstitutionResolvers
import observatorio.catalog.resolverbases.NodeResolvers
import observatorio.knowledge.InstitutionFilter
import observatorio.knowledge.InstitutionKind as KnownKind
import observatorio.knowledge.InstitutionReader
import observatorio.knowledge.InstitutionStatement as KnownStatement
import viaduct.api.grts.Institution
import viaduct.api.grts.InstitutionKind
import viaduct.api.grts.InstitutionPage
import viaduct.api.grts.InstitutionStatement
import viaduct.api.grts.ReferencePeriod
import viaduct.api.resolver.Resolver

@Resolver
class InstitutionNodeResolver(private val institutions: InstitutionReader) : NodeResolvers.Institution() {
    override suspend fun batchResolve(contexts: List<Context>) =
        loadNodes(contexts, { it.id.internalID }, institutions::institutionsById) { ctx, (it, name) ->
            Institution.Builder(ctx)
                .id(ctx.id)
                .kind(InstitutionKind.valueOf(it.kind.name))
                .scheme(it.scheme.code)
                .code(it.code)
                .name(name)
                .legalEntity(it.legalEntityId?.let { id -> ctx.ref(ctx.globalIDFor(Institution.Reflection, id)) })
                .build()
        }
}

@Resolver
class CatalogInstitutionPageResolver(private val institutions: InstitutionReader) : CatalogResolvers.InstitutionPage() {
    override suspend fun resolve(ctx: Context): InstitutionPage {
        val args = ctx.arguments
        val filter = InstitutionFilter(kind = args.kind?.let { KnownKind.valueOf(it.name) })
        val page = institutions.institutions(args.search, filter, listLimit(args.limit), listOffset(args.offset))
        return InstitutionPage.Builder(ctx)
            .total(page.total)
            .offset(args.offset)
            .institutions(page.items.map { ctx.ref(ctx.globalIDFor(Institution.Reflection, it.institution.id)) })
            .build()
    }
}

@Resolver(objectValueFragment = "fragment _ on Institution { id }")
class InstitutionStatementsResolver(private val institutions: InstitutionReader) : InstitutionResolvers.Statements() {
    override suspend fun resolve(ctx: Context) =
        institutions.statementsAbout(ctx.getObjectValue().getIdOrThrow().internalID, listLimit(ctx.arguments.limit)).map { (it, commit) ->
            InstitutionStatement.Builder(ctx)
                .register(it.register)
                .period(ReferencePeriod.Builder(ctx).start(it.period.start).end(it.period.end).build())
                .listed(it.listed)
                .name(it.name)
                .segment(it.attributes[KnownStatement.SEGMENT])
                .groups(it.groupIds.map { id -> ctx.ref(ctx.globalIDFor(Institution.Reflection, id)) })
                .evidence(listOf(it.source).toGraph(ctx).single())
                .recordedIn(commit.toGraph(ctx))
                .build()
        }
}

@Resolver(objectValueFragment = "fragment _ on Institution { id }")
class InstitutionMembersResolver(private val institutions: InstitutionReader) : InstitutionResolvers.Members() {
    override suspend fun resolve(ctx: Context) = institutions.institutions(
        filter = InstitutionFilter(memberOf = ctx.getObjectValue().getIdOrThrow().internalID, periodStart = ctx.arguments.periodStart), limit = listLimit(ctx.arguments.limit),
    ).items.map { ctx.ref(ctx.globalIDFor(Institution.Reflection, it.institution.id)) }
}
