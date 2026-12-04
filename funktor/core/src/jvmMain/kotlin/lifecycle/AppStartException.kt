package io.peekandpoke.funktor.core.lifecycle

/**
 * Stops the app start.
 *
 * The lifecycle throws one after the [AppLifeCycleHooks.OnAppStarting] hooks, listing every error reported to
 * [AppStartFindings]. A start check (at [AppLifeCycleHooks.ExecutionOrder.StartChecks]) that throws is a finding, and
 * the other checks still run. Below the checks, a hook that throws one stops the start (no later hook runs); any
 * other throwable of such a hook is logged and the start goes on.
 */
class AppStartException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)
