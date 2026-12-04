package io.peekandpoke.funktor.core.lifecycle

import io.ktor.events.EventDefinition
import io.ktor.events.EventHandler
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationEnvironment
import io.ktor.server.application.ApplicationStarted
import io.ktor.server.application.ApplicationStopPreparing
import io.ktor.server.application.ApplicationStopped
import io.ktor.server.application.ApplicationStopping
import io.ktor.server.application.log
import io.peekandpoke.funktor.core.lifecycle.AppLifeCycleHooks.ExecutionOrder
import io.peekandpoke.ultra.kontainer.Kontainer
import kotlinx.coroutines.runBlocking

class AppLifeCycleBuilder internal constructor(private val app: Application) {

    internal val listeners = mutableListOf<AppLifeCycle.EventAndHandler<out Any?>>()

    /**
     * Registers a generic [handler] for an [event] .
     */
    fun <T : Any> on(event: EventDefinition<T>, handler: EventHandler<T>) {
        listeners.add(
            AppLifeCycle.EventAndHandler(
                event = event,
                handler = handler,
            )
        )
    }

    /**
     * Registers all hooks by getting the [AppLifeCycleHooks] service from the given [kontainer].
     */
    suspend fun register(kontainer: Kontainer) {
        val hooks = kontainer.getOrNull(AppLifeCycleHooks::class) ?: return

        register(hooks, kontainer.getOrNull(AppStartFindings::class) ?: AppStartFindings())
    }

    /**
     * Registers all [hooks] given, gating the start on [findings] (see [AppStartFindings]).
     */
    suspend fun register(hooks: AppLifeCycleHooks, findings: AppStartFindings) {
        // onAppStarting fires inline during lifeCycle(), so suspend hooks run directly. Then the gate, before anything
        // below is subscribed and before the app's module code installs servers or workers.
        runStartingHooks(hooks.onAppStarting, findings)

        // onAppStarted / StopPreparing / Stopping / Stopped fire via Ktor's non-suspend
        // EventHandler. We bridge to suspend via runBlocking rooted in the Application's
        // coroutineContext so we never create a detached scope.
        onAppStarted { application ->
            runBlocking(app.coroutineContext) {
                runHooks(hooks.onAppStarted, "OnAppStarted", { it.executionOrder }) {
                    it.onAppStarted(application)
                }
            }
        }

        onAppStopPreparing { environment ->
            runBlocking(app.coroutineContext) {
                runHooks(hooks.onAppStopPreparing, "OnAppStopPreparing", { it.executionOrder }) {
                    it.onAppStopPreparing(environment)
                }
            }
        }

        onAppStopping { application ->
            runBlocking(app.coroutineContext) {
                runHooks(hooks.onAppStopping, "OnAppStopping", { it.executionOrder }) {
                    it.onAppStopping(application)
                }
            }
        }

        onAppStopped { application ->
            runBlocking(app.coroutineContext) {
                runHooks(hooks.onAppStopped, "OnAppStopped", { it.executionOrder }) {
                    it.onAppStopped(application)
                }
            }
        }
    }

    /**
     * Runs the [hooks], then the gate of [findings].
     *
     * Every hook at [ExecutionOrder.StartChecks] or above runs. Below it, once [findings] holds an error, the remaining
     * hooks are skipped: they may write (repairs, migrations, ensured data), and the start stops anyway. A hook that
     * throws [AppStartException] itself ends the run at once: its message joins the findings reported so far, and the
     * gate throws with it as the cause.
     */
    private suspend fun runStartingHooks(hooks: List<AppLifeCycleHooks.OnAppStarting>, findings: AppStartFindings) {
        try {
            runHooks(
                hooks = hooks,
                phase = "OnAppStarting",
                order = { it.executionOrder },
                rethrow = { it is AppStartException },
                skip = { it.executionOrder < ExecutionOrder.StartChecks && findings.hasErrors() },
            ) { hook ->
                try {
                    hook.onAppStarting(app)
                } catch (e: AppStartException) {
                    findings.error(hook::class.simpleName ?: "OnAppStarting", e.message ?: "AppStartException")
                    throw e
                }
            }
        } catch (e: AppStartException) {
            findings.gate(log = app.log, cause = e)
        }

        findings.gate(log = app.log)
    }

    private suspend fun <T : Any> runHooks(
        hooks: List<T>,
        phase: String,
        order: (T) -> ExecutionOrder,
        rethrow: (Throwable) -> Boolean = { false },
        skip: (T) -> Boolean = { false },
        invoke: suspend (T) -> Unit,
    ) {
        hooks.sortedByDescending(order).forEach { hook ->
            val name = hook::class.qualifiedName

            if (skip(hook)) {
                app.log.warn("Skipping $phase hook $name: the start has errors and stops")
                return@forEach
            }

            app.log.info("Running $phase hook $name with priority ${order(hook).priority}")

            try {
                invoke(hook)
            } catch (e: Throwable) {
                if (rethrow(e)) throw e
                app.log.error("$phase hook $name failed!", e)
            }
        }
    }

    /**
     * Registers a hook that is run immediately, before the app is started.
     *
     * Runs after the gate of [AppStartFindings]; a start check is a kontainer [AppLifeCycleHooks.OnAppStarting] hook
     * at [ExecutionOrder.StartChecks].
     */
    suspend fun onAppStarting(handler: suspend (Application) -> Unit) {
        handler(app)
    }

    /**
     * Registers a hook that is run when the application is started.
     *
     * See [ApplicationStarted]
     */
    fun onAppStarted(handler: EventHandler<Application>) = on(ApplicationStarted, handler)

    /**
     * Registers a hook that is run when application is preparing to stop.
     *
     * See [ApplicationStopPreparing]
     */
    fun onAppStopPreparing(handler: EventHandler<ApplicationEnvironment>) = on(ApplicationStopPreparing, handler)

    /**
     * Registers a hook that is run when the application is stopping.
     *
     * See [ApplicationStopping]
     */
    fun onAppStopping(handler: EventHandler<Application>) = on(ApplicationStopping, handler)

    /**
     * Registers a hook that is run when the application has stopped.
     *
     * See [ApplicationStopped]
     */
    fun onAppStopped(handler: EventHandler<Application>) = on(ApplicationStopped, handler)
}
