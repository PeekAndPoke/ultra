package io.peekandpoke.funktor.cluster.vault

import io.ktor.server.application.Application
import io.ktor.server.application.log
import io.peekandpoke.funktor.core.lifecycle.AppLifeCycleHooks
import io.peekandpoke.funktor.core.lifecycle.AppStartFindings
import io.peekandpoke.ultra.vault.Database
import org.slf4j.Logger

/**
 * Runs [Database.validateHooks] at app start, before [EnsureRepositoriesOnAppStarting].
 *
 * Reports each error (an entity with a hook marker whose repository does not mount the hook) and each warning to
 * [findings]; skipped repositories are logged at DEBUG. Fails closed: a check that throws is an error too.
 */
class ValidateRepositoryHooksOnAppStarting(
    private val database: Database,
    private val findings: AppStartFindings,
) : AppLifeCycleHooks.OnAppStarting {

    companion object {
        /** The source of the findings. */
        const val SOURCE = "Repository hook check"
    }

    override val executionOrder = AppLifeCycleHooks.ExecutionOrder.StartChecks

    override suspend fun onAppStarting(application: Application) {
        validate(application.log)
    }

    /** Runs the check, reports its errors and warnings to [findings], and logs skipped repositories to [log]. */
    fun validate(log: Logger) {
        @Suppress("TooGenericExceptionCaught")
        val report = try {
            database.validateHooks()
        } catch (e: Throwable) {
            log.error("$SOURCE could not run", e)
            findings.error(SOURCE, "The check could not run (${e::class.simpleName}), see the log")
            return
        }

        report.skipped.forEach { log.debug("$SOURCE skipped: $it") }
        report.warnings.forEach { findings.warning(SOURCE, it) }
        report.errors.forEach { findings.error(SOURCE, it) }
    }
}
