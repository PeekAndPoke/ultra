package io.peekandpoke.funktor.rest

/**
 * Marks a route-params marker interface whose routes are safe only with a [RouteParamsGuard] that covers it
 * ([RouteParamsGuard.covers]); without one, [ValidateRoutesOnAppStarting] refuses the start (ULTRA-00094 item 6).
 */
@MustBeDocumented
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
annotation class RequiresRouteGuard
