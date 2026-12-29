package observatorio.smoke

import observatorio.smoke.resolverbases.QueryResolvers
import viaduct.api.resolver.Resolver

@Resolver
class PingResolver : QueryResolvers.Ping() {
    override suspend fun resolve(ctx: Context) = "pong"
}
