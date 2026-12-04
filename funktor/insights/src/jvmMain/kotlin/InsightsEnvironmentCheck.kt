package io.peekandpoke.funktor.insights

import io.ktor.server.application.Application
import io.peekandpoke.funktor.core.config.AppConfig
import io.peekandpoke.funktor.core.lifecycle.AppLifeCycleHooks
import io.peekandpoke.funktor.core.lifecycle.AppStartFindings

/**
 * Reports an error when the app's one insights switch is on outside a development environment (ULTRA-00225,
 * ULTRA-00301), whether or not any route calls `instrumentWithInsights`.
 */
class InsightsEnvironmentCheck(
    private val appConfig: AppConfig,
    private val findings: AppStartFindings,
) : AppLifeCycleHooks.OnAppStarting {

    companion object {
        /** The source of the findings. */
        const val SOURCE = "Insights"
    }

    override val executionOrder = AppLifeCycleHooks.ExecutionOrder.StartChecks

    override suspend fun onAppStarting(application: Application) = check()

    internal fun check() {
        insightsRefusalOrNull(appConfig.funktor.insights, appConfig.ktor)?.let { findings.error(SOURCE, it) }
    }
}
