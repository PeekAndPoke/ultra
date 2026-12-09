package io.peekandpoke.funktor

import io.peekandpoke.funktor.rest.ApiFeature
import io.peekandpoke.funktor.rest.ApiRoutes
import io.peekandpoke.ultra.remote.ApiAccessLevel
import io.peekandpoke.ultra.remote.ApiResponse
import io.peekandpoke.ultra.remote.TypedApiEndpoint
import io.peekandpoke.ultra.remote.api
import kotlinx.serialization.builtins.serializer

/** ULTRA-00229: routes whose only purpose is to show up in the access matrix served by `getMyApiAccess`. */
class AccessMatrixProbeApi : ApiRoutes("access-matrix-probe", authFloor = { authenticated() }) {

    companion object {
        val OwnedThing = TypedApiEndpoint.Get(
            uri = "/_/e2e/access-matrix/owned-thing",
            response = Unit.serializer().api(),
        )

        val AdminThing = TypedApiEndpoint.Get(
            uri = "/_/e2e/access-matrix/admin-thing",
            response = Unit.serializer().api(),
        )
    }

    /** An ownership check: `forCall` with its default estimate. */
    val ownedThing = OwnedThing.mount {
        authorize { forCall("owns the thing") { !user.isAnonymous() } }
            .handle { ApiResponse.ok(Unit) }
    }

    /** A caller-only `forCall` that says so with its `estimateFn`. */
    val adminThing = AdminThing.mount {
        authorize {
            forCall(
                description = "is a super user",
                estimateFn = { if (permissions.isSuperUser) ApiAccessLevel.Granted else ApiAccessLevel.Denied },
            ) { permissions.isSuperUser }
        }.handle { ApiResponse.ok(Unit) }
    }
}

class AccessMatrixProbeFeature : ApiFeature {
    val probe = AccessMatrixProbeApi()
    override val name = "access-matrix-probe"
    override val description = "ULTRA-00229: forCall routes as the access matrix reports them"
    override fun getRouteGroups() = listOf(probe)
}
