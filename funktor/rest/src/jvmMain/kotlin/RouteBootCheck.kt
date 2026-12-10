package io.peekandpoke.funktor.rest

/**
 * A pluggable route validation run at app-start. [ValidateRoutesOnAppStarting] injects every
 * registered check, runs each over all routes, and reports each message as a start-up error.
 *
 * Each check owns a single concern (converter compatibility, auth-chain soundness, org-isolation, …)
 * and its own actionable messages, so the REST core stays a thin runner and a module (e.g. saas)
 * contributes a domain check — with its OWN concrete types — without the core hard-coding them.
 */
interface RouteBootCheck {
    /** Returns actionable error messages for [route], or an empty list when the route is fine. */
    fun validate(route: ApiRoute<*>): List<String>

    /** Returns the messages for all [routes]; override to report one error over several routes. */
    fun validateAll(routes: List<ApiRoute<*>>): List<String> = routes.flatMap { validate(it) }
}
