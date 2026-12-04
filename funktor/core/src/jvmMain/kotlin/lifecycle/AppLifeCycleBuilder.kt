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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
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
     * The band, every hook at [ExecutionOrder.StartChecks] or above, always runs to its end: a hook that throws is a
     * finding (an [AppStartException] with its message, anything else as "could not run", logged with its stack), so
     * a check needs no try/catch. Below the band, once [findings] holds an error, the remaining hooks are skipped:
     * they may write (repairs, migrations, ensured data), and the start stops anyway; each skipped hook is logged. There
     * an [AppStartException] is recorded (so the rest is skipped); any other throwable is only logged. The first
     * [AppStartException] thrown is the cause of the gate's, each later one suppressed in it.
     */
    @Suppress("TooGenericExceptionCaught")
    private suspend fun runStartingHooks(hooks: List<AppLifeCycleHooks.OnAppStarting>, findings: AppStartFindings) {
        var cause: AppStartException? = null

        for (hook in hooks.sortedByDescending { it.executionOrder }) {
            val name = hook::class.qualifiedName
            val source = hook::class.simpleName ?: "OnAppStarting"
            val inBand = hook.executionOrder >= ExecutionOrder.StartChecks

            if (!inBand && findings.hasErrors()) {
                app.log.warn("Skipping OnAppStarting hook $name: the start has errors and stops")
                continue
            }

            app.log.info("Running OnAppStarting hook $name with priority ${hook.executionOrder.priority}")

            try {
                hook.onAppStarting(app)
            } catch (e: AppStartException) {
                findings.error(source, e.message ?: "AppStartException")

                when (val first = cause) {
                    null -> cause = e
                    else -> {
                        app.log.error("OnAppStarting hook $name stops the start too", e)
                        first.addSuppressed(e)
                    }
                }
            } catch (e: Throwable) {
                if (!inBand) {
                    app.log.error("OnAppStarting hook $name failed!", e)
                    continue
                }
                // A cancellation of this start is not a finding; a timeout inside the hook is
                if (e is CancellationException && !currentCoroutineContext().isActive) throw e

                app.log.error("OnAppStarting hook $name could not run", e)
                findings.error(source, "The hook could not run (${e::class.simpleName}), see the log")
            }
        }

        findings.gate(log = app.log, cause = cause)
    }

    private suspend fun <T : Any> runHooks(
        hooks: List<T>,
        phase: String,
        order: (T) -> ExecutionOrder,
        invoke: suspend (T) -> Unit,
    ) {
        hooks.sortedByDescending(order).forEach { hook ->
            val name = hook::class.qualifiedName

            app.log.info("Running $phase hook $name with priority ${order(hook).priority}")

            try {
                invoke(hook)
            } catch (e: Throwable) {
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
