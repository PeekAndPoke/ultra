package io.peekandpoke.funktor.auth

import io.ktor.server.application.Application
import io.peekandpoke.funktor.core.lifecycle.AppLifeCycleHooks
import io.peekandpoke.funktor.core.lifecycle.AppStartException
import kotlin.coroutines.cancellation.CancellationException

/**
 * At start: [AuthSystem.requireSessionsConfigured] (a session store was chosen, in every app with funktor auth) stops
 * the start with an [AppStartException]; then [AuthSystem.validateRealms] (duplicate realm ids), which today is only
 * logged by the lifecycle like any failing hook. ULTRA-00379 (start-findings collector) makes it stop the start too.
 *
 * At boot rather than lazily, because two realms sharing an id is not a per-request problem: every
 * lookup silently resolves to whichever one happens to be first, so the wrong realm authenticates and
 * nothing looks broken. Failing the deploy is the only place that is cheap to notice.
 */
class AuthSystemAppHooks(
    authSystem: Lazy<AuthSystem>,
) : AppLifeCycleHooks.OnAppStarting {

    private val authSystem by authSystem

    override suspend fun onAppStarting(application: Application) = check()

    /** The checks of [onAppStarting]. */
    internal fun check() {
        // First, so the duplicate-realm check cannot hide its message. An AppStartException, as the lifecycle only logs
        // any other failure and lets the app start
        try {
            authSystem.requireSessionsConfigured()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            throw AppStartException(e.message ?: SessionStore.Unconfigured.MESSAGE, e)
        }

        authSystem.validateRealms()
    }
}
