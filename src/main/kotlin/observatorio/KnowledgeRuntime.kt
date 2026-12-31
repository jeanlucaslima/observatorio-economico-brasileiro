package observatorio

import java.util.concurrent.ConcurrentHashMap
import javax.inject.Provider
import observatorio.knowledge.CatalogReader
import observatorio.knowledge.FreshnessReader
import observatorio.knowledge.InstitutionReader
import observatorio.knowledge.ObservationReader
import viaduct.service.BasicViaductFactory
import viaduct.service.api.ExecutionInput
import viaduct.service.api.Viaduct
import viaduct.service.api.spi.CodeInjector
import viaduct.service.api.spi.SharedTenantModuleInjectorFactory

/** Viaduct wired to a store. Callers run GraphQL in-process and get spec-shaped response maps. */
class KnowledgeRuntime(
    catalog: CatalogReader,
    observations: ObservationReader,
    institutions: InstitutionReader,
    freshness: FreshnessReader = FreshnessReader.UNAVAILABLE,
) {
    private val viaduct: Viaduct = BasicViaductFactory.create(
        tenantModuleInjectorFactory = SharedTenantModuleInjectorFactory(
            ConstructorInjector(
                mapOf(
                    CatalogReader::class.java to catalog,
                    ObservationReader::class.java to observations,
                    InstitutionReader::class.java to institutions,
                    FreshnessReader::class.java to freshness,
                ),
            ),
        ),
    )

    suspend fun execute(query: String, variables: Map<String, Any?> = emptyMap(), operationName: String? = null): Map<String, Any?> {
        val input = ExecutionInput.builder().operationText(query).variables(variables)
        operationName?.let(input::operationName)
        return viaduct.execute(input.build()).toSpecification()
    }
}

/** Creates resolvers by passing [bindings] to their only constructor. Enough until we need a DI framework. */
private class ConstructorInjector(private val bindings: Map<Class<*>, Any>) : CodeInjector {
    private val providers = ConcurrentHashMap<Class<*>, Provider<*>>()

    @Suppress("UNCHECKED_CAST")
    override fun <T> getProvider(clazz: Class<T>): Provider<T> =
        providers.computeIfAbsent(clazz) {
            val constructor = clazz.constructors.single()
            val arguments = constructor.parameterTypes.map {
                requireNotNull(bindings[it]) { "${clazz.name} needs ${it.name}, which is not bound" }
            }.toTypedArray()
            Provider { constructor.newInstance(*arguments) }
        } as Provider<T>
}
