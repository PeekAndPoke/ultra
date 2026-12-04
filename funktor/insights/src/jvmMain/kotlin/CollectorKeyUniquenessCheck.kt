package io.peekandpoke.funktor.insights

import io.ktor.server.application.Application
import io.ktor.server.application.log
import io.peekandpoke.funktor.core.lifecycle.AppLifeCycleHooks
import io.peekandpoke.funktor.core.lifecycle.AppStartFindings
import io.peekandpoke.ultra.common.Lookup
import org.slf4j.Logger
import kotlin.coroutines.cancellation.CancellationException

/**
 * Reports an error when two collectors declare the same [InsightsCollector.key].
 *
 * The envelope is open by design — an application registers its own collectors and they are
 * indistinguishable from the built-ins. That is also the hazard: two slices claim one key, and the
 * frontend tab registry resolves one of them arbitrarily. Nothing else would report it, and the symptom
 * (one collector's tab intermittently showing another's data) points nowhere near the cause.
 */
class CollectorKeyUniquenessCheck(
    private val collectors: Lookup<InsightsCollector>,
    private val findings: AppStartFindings,
) : AppLifeCycleHooks.OnAppStarting {

    companion object {
        /** The source of the findings. */
        const val SOURCE = "Insights collectors"
    }

    override val executionOrder = AppLifeCycleHooks.ExecutionOrder.StartChecks

    override suspend fun onAppStarting(application: Application) = check(application.log)

    /** Reports duplicate keys; a check that throws is logged to [log] and is an error. */
    @Suppress("TooGenericExceptionCaught")
    internal fun check(log: Logger) {
        val duplicates = try {
            collectors.all()
                .groupBy { it.key }
                .filterValues { it.size > 1 }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            log.error("The collector key check could not run", e)
            findings.error(SOURCE, "The collector key check could not run (${e::class.simpleName}), see the log")
            return
        }

        if (duplicates.isEmpty()) return

        val detail = duplicates.entries.joinToString("; ") { (key, group) ->
            "'$key' declared by ${group.joinToString(", ") { it::class.simpleName ?: "?" }}"
        }

        findings.error(
            SOURCE,
            "Insights collector keys must be unique, but $detail. A duplicate key puts two slices " +
                    "under one key in every record and collides in the frontend tab registry. " +
                    "Rename one of them."
        )
    }
}
