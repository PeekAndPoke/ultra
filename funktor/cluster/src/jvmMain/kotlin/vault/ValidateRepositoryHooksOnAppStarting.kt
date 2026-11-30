package io.peekandpoke.funktor.cluster.vault

import io.ktor.server.application.Application
import io.ktor.server.application.log
import io.peekandpoke.funktor.core.lifecycle.AppLifeCycleHooks
import io.peekandpoke.funktor.core.lifecycle.AppStartException
import io.peekandpoke.ultra.vault.Database
import io.peekandpoke.ultra.vault.hooks.HookCheckReport

/**
 * Runs [Database.validateHooks] at app start, before [EnsureRepositoriesOnAppStarting].
 *
 * Logs warnings and skipped repositories, then aborts the start with an [AppStartException] on any error: an entity
 * with a hook marker whose repository does not mount the hook. Only [AppStartException] stops a start; the lifecycle
 * logs and swallows every other throwable.
 */
class ValidateRepositoryHooksOnAppStarting(
    private val database: Database,
) : AppLifeCycleHooks.OnAppStarting {

    override val executionOrder = AppLifeCycleHooks.ExecutionOrder.ExtremelyEarly + 1

    override suspend fun onAppStarting(application: Application) {
        val report = database.validateHooks()

        report.skipped.forEach { application.log.debug("Repository hook check skipped: $it") }
        report.warnings.forEach { application.log.warn("Repository hook check: $it") }

        throwOnErrors(report)
    }

    /** Throws an [AppStartException] listing every error of [report], if there is any. */
    fun throwOnErrors(report: HookCheckReport) {
        if (report.errors.isEmpty()) return

        throw AppStartException(
            "Repository hook check failed, the app cannot start until each item below is fixed:\n" +
                    report.errors.joinToString("\n") { "  - $it" }
        )
    }
}
