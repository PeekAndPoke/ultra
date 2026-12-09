package io.peekandpoke.funktor

import io.peekandpoke.funktor.rest.ApiFeature
import io.peekandpoke.funktor.rest.ApiRoute
import io.peekandpoke.funktor.rest.ApiRoutes
import io.peekandpoke.ultra.model.EmptyObject
import io.peekandpoke.ultra.remote.ApiResponse
import io.peekandpoke.ultra.remote.TypedApiEndpoint
import io.peekandpoke.ultra.remote.api
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.serializer

/** Path params of [ContentTypeProbeApi.DeleteThing]. */
data class ContentTypeProbeId(val id: String)

/** Body of [ContentTypeProbeApi.PutThing]. */
@Serializable
data class ContentTypeProbeThing(val name: String)

/** ULTRA-00299: one route per kind, for the Content-Type gate e2e in BodyContentTypeSpec. Public on purpose. */
class ContentTypeProbeApi : ApiRoutes("content-type-probe", authFloor = { public() }) {

    companion object {
        const val PLAIN_URI = "/_/e2e/content-type/plain"

        const val AUTHED_URI = "/_/e2e/content-type/authed"

        const val INLINE_URI = "/_/e2e/content-type/inline"

        val PlainGet = TypedApiEndpoint.Get(uri = PLAIN_URI, response = String.serializer().api())

        val DeleteThing = TypedApiEndpoint.Delete(
            uri = "/_/e2e/content-type/things/{id}",
            response = String.serializer().api(),
        )

        val PutThing = TypedApiEndpoint.Put(
            uri = "/_/e2e/content-type/things",
            body = ContentTypeProbeThing.serializer(),
            response = String.serializer().api(),
        )

        val PostEmpty = TypedApiEndpoint.Post(
            uri = "/_/e2e/content-type/empty",
            body = EmptyObject.serializer(),
            response = String.serializer().api(),
        )
    }

    /** A plain POST: no params, no body. The route kind the old body-only gate missed. */
    @Suppress("UNCHECKED_CAST")
    val plainPost = route {
        post<ApiResponse<String>>(PLAIN_URI).handle { ApiResponse.ok("posted") }
    } as ApiRoute.Plain<ApiResponse<String>>

    val plainGet = PlainGet.mount { handle { ApiResponse.ok("got") } }

    val deleteThing = DeleteThing.mount(ContentTypeProbeId::class) {
        handle { params -> ApiResponse.ok("deleted ${params.id}") }
    }

    val putThing = PutThing.mount { handle { body -> ApiResponse.ok("put ${body.name}") } }

    val postEmpty = PostEmpty.mount { handle { ApiResponse.ok("posted empty") } }
}

/** A plain POST behind an `authenticated()` floor: the 401 comes before the 415. */
class ContentTypeAuthedProbeApi : ApiRoutes("content-type-authed-probe", authFloor = { authenticated() }) {
    @Suppress("UNCHECKED_CAST")
    val authedPost = route {
        post<ApiResponse<String>>(ContentTypeProbeApi.AUTHED_URI).handle { ApiResponse.ok("authed") }
    } as ApiRoute.Plain<ApiResponse<String>>
}

/**
 * A plain POST that `server.kt` mounts through the inline `handle(route) { }` overload, not through a feature: so it is
 * in no feature's route groups (it would be mounted twice).
 */
object ContentTypeInlineProbe : ApiRoutes("content-type-inline-probe", authFloor = { public() }) {
    @Suppress("UNCHECKED_CAST")
    val inlinePost = route {
        post<String>(ContentTypeProbeApi.INLINE_URI).handle { "unused: the inline overload brings its own body" }
    } as ApiRoute.Plain<String>
}

class ContentTypeProbeFeature : ApiFeature {
    val probe = ContentTypeProbeApi()
    val authed = ContentTypeAuthedProbeApi()
    override val name = "content-type-probe"
    override val description = "ULTRA-00299: every unsafe method needs Content-Type application/json"
    override fun getRouteGroups() = listOf(probe, authed)
}
