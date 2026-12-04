package io.peekandpoke.funktor.cluster.vault

import io.ktor.server.application.Application
import io.ktor.server.application.log
import io.peekandpoke.funktor.core.lifecycle.AppLifeCycleHooks
import io.peekandpoke.funktor.core.lifecycle.AppStartFindings
import io.peekandpoke.ultra.vault.Database
import kotlinx.coroutines.CancellationException

/**
 * Runs [Database.ensureRepositories] at app start, after the start checks
 * ([AppLifeCycleHooks.ExecutionOrder.StartChecks]).
 *
 * Writes nothing when [findings] already holds an error: the start stops anyway, and a misconfigured app must not
 * create collections or indexes. Otherwise every repository is tried, and each one that fails (an unreachable
 * database, a collection that cannot be created) is an error. An index the server refuses is logged inside its
 * repository and does not stop the start (ULTRA-00141, ULTRA-00142).
 */
class EnsureRepositoriesOnAppStarting(
    private val database: Database,
    private val findings: AppStartFindings,
) : AppLifeCycleHooks.OnAppStarting {

    companion object {
        /** The source of the findings. */
        const val SOURCE = "Repositories"
    }

    /** After every [AppLifeCycleHooks.ExecutionOrder.StartChecks], before the hooks that use the repositories. */
    override val executionOrder = AppLifeCycleHooks.ExecutionOrder.ExtremelyEarly

    override suspend fun onAppStarting(application: Application) {
        ensure { message, e -> application.log.error(message, e) }
    }

    /** Ensures every repository unless errors exist, reporting each failure to [findings] and to [log]. */
    suspend fun ensure(log: (message: String, error: Throwable) -> Unit) {
        if (findings.hasErrors()) {
            findings.warning(SOURCE, "Not ensured, as the start has errors: no collection or index was written")
            return
        }

        var reported = false

        @Suppress("TooGenericExceptionCaught")
        try {
            database.ensureRepositories { repo, e ->
                val message = "Repository '${repo.name}' could not be set up (${e::class.simpleName})"
                reported = true
                log(message, e)
                findings.error(SOURCE, message)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // Each failing repository is reported above; only a failure outside them is reported here
            if (!reported) {
                log("Repositories could not be set up", e)
                findings.error(SOURCE, "Repositories could not be set up (${e::class.simpleName}), see the log")
            }
        }
    }
}
