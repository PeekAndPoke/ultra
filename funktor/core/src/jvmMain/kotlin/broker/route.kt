package io.peekandpoke.funktor.core.broker

import io.ktor.http.HttpMethod
import io.ktor.server.application.ApplicationCall
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingCall
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.RoutingHandler
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.method
import io.ktor.server.routing.options
import io.ktor.server.routing.patch
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route

/** Converts the incoming request parameters to the typed route parameters object. */
suspend fun <PARAMS> ApplicationCall.convertIncomingParameters(route: TypedRoute<PARAMS>): PARAMS {
    @Suppress("UNCHECKED_CAST")
    return incomingConverter.convert(
        parameters,
        request.queryParameters,
        route.reifiedParamsType,
        csrfPathToken(route),
    ) as PARAMS
}

/**
 * The `{csrf}` path value of [route], or null when its pattern has no `{csrf}`. A `csrf` query parameter is never
 * taken for it. A `{csrf}` pattern without a path value gives "", which no token matches: the check fails closed.
 */
private fun ApplicationCall.csrfPathToken(route: TypedRoute<*>): String? {
    if (!route.parsedUriParams.contains("csrf")) return null

    if (this is RoutingCall) return pathParameters["csrf"] ?: ""

    // The merged parameters hold the query's values and the path's: take the query's out
    val remaining = parameters.getAll("csrf").orEmpty().toMutableList()
    request.queryParameters.getAll("csrf").orEmpty().forEach { remaining.remove(it) }

    return remaining.firstOrNull() ?: ""
}

/**
 * Handles a [TypedRoute]
 */
fun <T> Route.handle(route: TypedRoute<T>, body: suspend RoutingContext.(T) -> Unit) {
    handle {
        @Suppress("UNCHECKED_CAST")
        body(
            call.convertIncomingParameters(route)
        )
    }
}

/**
 * Registers a [TypedRoute] with [HttpMethod.Get]
 */
fun <T : Any> Route.get(route: TypedRoute<T>, body: suspend RoutingContext.(T) -> Unit): Route {
    return route(route.pattern.pattern, HttpMethod.Get) { handle(route, body) }
}

/**
 * Registers a [TypedRoute] with [HttpMethod.Get]
 */
fun <T : Any> Route.post(route: TypedRoute<T>, body: suspend RoutingContext.(T) -> Unit): Route {
    return route(route.pattern.pattern, HttpMethod.Post) { handle(route, body) }
}

/**
 * Registers a [TypedRoute] with [HttpMethod.Get] and [HttpMethod.Post]
 */
fun <T : Any> Route.getOrPost(route: TypedRoute<T>, body: suspend RoutingContext.(T) -> Unit): Route {
    return route(route.pattern.pattern) {
        method(HttpMethod.Get) { handle(route, body) }
        method(HttpMethod.Post) { handle(route, body) }
    }
}

/**
 * Registers a fallback route for mostly all http methods
 *
 * Methods that will NOT be registered:
 * - [HttpMethod.Head]
 *
 * Methods that will be registered:
 * - [HttpMethod.Get]
 * - [HttpMethod.Post]
 * - [HttpMethod.Put]
 * - [HttpMethod.Patch]
 * - [HttpMethod.Delete]
 * - [HttpMethod.Options]
 */
fun Route.fallback(body: RoutingHandler) {

    val uri = "/{...}"

    get(uri, body)
    post(uri, body)
    put(uri, body)
    patch(uri, body)
    delete(uri, body)
    options(uri, body)
}
