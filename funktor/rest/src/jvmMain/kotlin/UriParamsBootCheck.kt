package io.peekandpoke.funktor.rest

/**
 * Boot check: every non-optional route parameter must appear in the route's pattern
 * (`TypedRoute.missingUriParams`), or the route could never be rendered nor matched (ULTRA-00094 item 1).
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
