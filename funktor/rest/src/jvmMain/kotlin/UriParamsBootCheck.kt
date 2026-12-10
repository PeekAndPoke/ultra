package io.peekandpoke.funktor.rest

/**
 * Boot check: every non-optional route parameter must appear in the route's pattern
 * (`TypedRoute.missingUriParams`), ULTRA-00094 item 1. A param outside the pattern travels as a query param, and
 * codegen emits query params as optional, so a required value there is easy to leave out and the call then fails.
 */
class UriParamsBootCheck : RouteBootCheck {
    override fun validate(route: ApiRoute<*>): List<String> {
        val missing = route.typedRoute.missingUriParams().takeIf { it.isNotEmpty() } ?: return emptyList()

        val params = route.typedRoute.reifiedParamsType.cls
        val paramsName = params.simpleName ?: params.java.name

        return listOf(
            "Route '${route.method.value} ${route.pattern.pattern}': params '$paramsName' have " +
                    "${missing.joinToString { "'$it'" }} neither in the pattern nor optional. Fix: " +
                    "${missing.joinToString(", ") { "add {$it} to the pattern or give it a default" }}."
        )
    }
}
