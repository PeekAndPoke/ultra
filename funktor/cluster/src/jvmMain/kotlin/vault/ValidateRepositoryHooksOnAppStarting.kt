package io.peekandpoke.funktor.cluster.vault

import io.ktor.server.application.Application
import io.ktor.server.application.log
import io.peekandpoke.funktor.core.lifecycle.AppLifeCycleHooks
import io.peekandpoke.funktor.core.lifecycle.AppStartException
import io.peekandpoke.ultra.vault.Database
import org.slf4j.Logger

/**
 * Runs [Database.validateHooks] at app start, before [EnsureRepositoriesOnAppStarting].
 *
 * Logs skipped repositories at DEBUG and warnings at WARN, then aborts the start with an [AppStartException] on any
 * error (an entity with a hook marker whose repository does not mount the hook) or when the check itself throws. Only
 * [AppStartException] stops a start; the lifecycle logs and swallows every other throwable.
 */
class ValidateRepositoryHooksOnAppStarting(
    private val database: Database,
) : AppLifeCycleHooks.OnAppStarting {

    override val executionOrder = AppLifeCycleHooks.ExecutionOrder.ExtremelyEarly + 1

    override suspend fun onAppStarting(application: Application) {
        validateOrThrow(application.log)
    }

    /**
     * Runs the check, logs skipped repositories and warnings to [log], and throws an [AppStartException] on errors.
     *
     * Fails closed: a check that throws stops the start too, since the lifecycle would swallow any other throwable.
     */
    fun validateOrThrow(log: Logger) {
        @Suppress("TooGenericExceptionCaught")
        val report = try {
            database.validateHooks()
        } catch (e: Throwable) {
            throw AppStartException("Repository hook check could not run", e)
        }

        report.skipped.forEach { log.debug("Repository hook check skipped: $it") }
        report.warnings.forEach { log.warn("Repository hook check: $it") }

        if (report.errors.isEmpty()) return

        throw AppStartException(
            "Repository hook check failed, the app cannot start until each item below is fixed:\n" +
                    report.errors.joinToString("\n") { "  - $it" }
        )
    }
}
