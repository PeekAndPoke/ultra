package io.peekandpoke.funktor.core.lifecycle

/**
 * Stops the app start.
 *
 * The lifecycle throws one after the [AppLifeCycleHooks.OnAppStarting] hooks, listing every error reported to
 * [AppStartFindings]. A hook that throws one itself stops the start at once; any other throwable of a hook is logged
 * and the start goes on. Checks report to [AppStartFindings] instead of throwing.
 */
class AppStartException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)
