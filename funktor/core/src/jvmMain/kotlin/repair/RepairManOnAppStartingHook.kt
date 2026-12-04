package io.peekandpoke.funktor.core.repair

import io.ktor.server.application.Application
import io.peekandpoke.funktor.core.lifecycle.AppLifeCycleHooks

/** Runs the [RepairMan] at start. Log-only on purpose: repairs are best effort, and [RepairMan] logs each failure. */
class RepairManOnAppStartingHook(
    private val repairMan: RepairMan,
) : AppLifeCycleHooks.OnAppStarting {

    override val executionOrder = AppLifeCycleHooks.ExecutionOrder.VeryEarly

    override suspend fun onAppStarting(application: Application) {
        repairMan.run()
    }
}
