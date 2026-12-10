package io.peekandpoke.funktor.rest

/**
 * Marks a route-params marker interface whose routes are safe only with a [RouteParamsGuard] that lists it in
 * [RouteParamsGuard.covers]; without one, [RequiredGuardsBootCheck] refuses the start. A route body must not implement
 * a marker: guards never see bodies (ULTRA-00094 item 6). For the body, the declared body type or one of its type
 * arguments counts; subtypes and properties are not inspected.
 */
@MustBeDocumented
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
annotation class RequiresRouteGuard
