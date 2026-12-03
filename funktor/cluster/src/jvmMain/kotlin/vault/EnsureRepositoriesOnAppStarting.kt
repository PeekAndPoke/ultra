package io.peekandpoke.funktor.cluster.vault

import io.ktor.server.application.Application
import io.ktor.server.application.log
import io.peekandpoke.funktor.core.lifecycle.AppLifeCycleHooks
import io.peekandpoke.funktor.core.lifecycle.AppStartException
import io.peekandpoke.ultra.vault.Database
import kotlinx.coroutines.CancellationException

/**
 * Runs [Database.ensureRepositories] at app start, after [ValidateRepositoryHooksOnAppStarting].
 *
 * Every repository is tried; each one that fails (an unreachable database, a collection that cannot be created) is
 * logged as it fails, then the start stops with an [AppStartException]. An index the server refuses is logged inside
 * its repository and does not stop the start (ULTRA-00141, ULTRA-00142).
 */
class EnsureRepositoriesOnAppStarting(
    private val database: Database,
) : AppLifeCycleHooks.OnAppStarting {

    override val executionOrder = AppLifeCycleHooks.ExecutionOrder.ExtremelyEarly

    override suspend fun onAppStarting(application: Application) {
        ensureOrThrow { message, e -> application.log.error(message, e) }
    }

    /** Ensures every repository, reporting each failure to [log] as it happens, then throws an [AppStartException]. */
    suspend fun ensureOrThrow(log: (message: String, error: Throwable) -> Unit) {
        @Suppress("TooGenericExceptionCaught")
        try {
            database.ensureRepositories { repo, e -> log("Repository '${repo.name}' could not be set up", e) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            throw AppStartException("Repositories could not be set up, the app cannot start: ${e.message}", e)
        }
    }
}
