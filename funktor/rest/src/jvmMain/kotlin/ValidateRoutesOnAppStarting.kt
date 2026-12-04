package io.peekandpoke.funktor.rest

import io.ktor.server.application.Application
import io.peekandpoke.funktor.core.lifecycle.AppLifeCycleHooks
import io.peekandpoke.funktor.core.lifecycle.AppLifeCycleHooks.ExecutionOrder
import io.peekandpoke.funktor.core.lifecycle.AppStartFindings

/**
 * Runs every registered [RouteBootCheck] over every route at app-start and reports each failure as an error to
 * [AppStartFindings].
 *
 * A thin runner: each concern (converter compatibility, auth-chain soundness, org-isolation, …)
 * lives in its own injected [RouteBootCheck], so a module contributes a domain check without this
 * class knowing its types.
 */
class ValidateRoutesOnAppStarting(
    private val checks: Lazy<List<RouteBootCheck>>,
    private val features: Lazy<List<ApiFeature>>,
    private val findings: AppStartFindings,
) : AppLifeCycleHooks.OnAppStarting {

    companion object {
        /** The source of the findings. */
        const val SOURCE = "Route validation"
    }

    override val executionOrder: ExecutionOrder = ExecutionOrder.StartChecks

    override suspend fun onAppStarting(application: Application) {
        // The Application is not needed — validation is over the feature route registry.
        validate().forEach { findings.error(SOURCE, it) }
    }

    /**
     * Runs every [RouteBootCheck] over every route and returns their messages, each stating its fix. Public + no
     * [Application] dependency so a module's boot check can be exercised through the real runner in a test.
     */
    fun validate(): List<String> {
        val errors = mutableListOf<String>()

        for (feature in features.value) {
            for (routeGroup in feature.getRouteGroups()) {
                for (route in routeGroup.all) {
                    for (check in checks.value) {
                        errors.addAll(check.validate(route))
                    }
                }
            }
        }

        return errors
    }
}
