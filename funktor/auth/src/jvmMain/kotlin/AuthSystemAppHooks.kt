package io.peekandpoke.funktor.auth

import io.ktor.server.application.Application
import io.ktor.server.application.log
import io.peekandpoke.funktor.core.lifecycle.AppLifeCycleHooks
import io.peekandpoke.funktor.core.lifecycle.AppStartFindings
import org.slf4j.Logger
import kotlin.coroutines.cancellation.CancellationException

/**
 * At start, reports to [AppStartFindings]: no session store chosen ([SessionStore.Unconfigured], in every app with
 * funktor auth), and realm ids used twice ([AuthSystem.findDuplicatedRealmIds]). Both fail closed: a check
 * that throws is an error too.
 *
 * At boot rather than lazily, because two realms sharing an id is not a per-request problem: every
 * lookup silently resolves to whichever one happens to be first, so the wrong realm authenticates and
 * nothing looks broken. Failing the deploy is the only place that is cheap to notice.
 */
class AuthSystemAppHooks(
    authSystem: Lazy<AuthSystem>,
    private val findings: AppStartFindings,
) : AppLifeCycleHooks.OnAppStarting {

    companion object {
        /** The source of the findings. */
        const val SOURCE = "Auth"
    }

    private val authSystem by authSystem

    override val executionOrder = AppLifeCycleHooks.ExecutionOrder.StartChecks

    override suspend fun onAppStarting(application: Application) = check(application.log)

    /** The checks of [onAppStarting]; a check that throws is logged to [log]. */
    @Suppress("TooGenericExceptionCaught")
    internal fun check(log: Logger) {
        try {
            if (authSystem.deps.sessions === SessionStore.Unconfigured) {
                findings.error(SOURCE, SessionStore.Unconfigured.MESSAGE)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            log.error("The session store check could not run", e)
            findings.error(SOURCE, "The session store check could not run (${e::class.simpleName}), see the log")
        }

        try {
            val duplicated = authSystem.findDuplicatedRealmIds()

            if (duplicated.isNotEmpty()) {
                findings.error(SOURCE, authSystem.duplicatedRealmsMessage(duplicated))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            log.error("The realm check could not run", e)
            findings.error(SOURCE, "The realm check could not run (${e::class.simpleName}), see the log")
        }
    }
}
