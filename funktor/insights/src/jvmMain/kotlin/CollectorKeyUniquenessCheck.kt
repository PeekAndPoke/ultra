package io.peekandpoke.funktor.insights

import io.ktor.server.application.Application
import io.peekandpoke.funktor.core.lifecycle.AppLifeCycleHooks
import io.peekandpoke.funktor.core.lifecycle.AppStartFindings
import io.peekandpoke.ultra.common.Lookup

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

    override suspend fun onAppStarting(application: Application) = check()

    internal fun check() {
        val duplicates = collectors.all()
            .groupBy { it.key }
            .filterValues { it.size > 1 }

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
