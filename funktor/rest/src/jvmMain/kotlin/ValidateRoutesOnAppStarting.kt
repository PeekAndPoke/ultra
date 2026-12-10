package io.peekandpoke.funktor.rest

import io.ktor.server.application.Application
import io.ktor.server.application.log
import io.peekandpoke.funktor.core.lifecycle.AppLifeCycleHooks
import io.peekandpoke.funktor.core.lifecycle.AppLifeCycleHooks.ExecutionOrder
import io.peekandpoke.funktor.core.lifecycle.AppStartFindings
import org.slf4j.Logger
import kotlin.coroutines.cancellation.CancellationException
import kotlin.reflect.full.allSuperclasses
import kotlin.reflect.full.hasAnnotation
import kotlin.reflect.full.isSubclassOf

/**
 * Runs every registered [RouteBootCheck] over every route at app-start and reports each failure as an error to
 * [AppStartFindings].
 *
 * A thin runner: each concern (converter compatibility, auth-chain soundness, org-isolation, …)
 * lives in its own injected [RouteBootCheck], so a module contributes a domain check without this
 * class knowing its types.
 *
 * It also refuses a route whose params implement a [RequiresRouteGuard] marker that none of the registered [guards]
 * covers: the module that enforces the marker is missing, and its routes would go unchecked (ULTRA-00094 item 6).
 */
class ValidateRoutesOnAppStarting(
    private val checks: Lazy<List<RouteBootCheck>>,
    private val features: Lazy<List<ApiFeature>>,
    private val findings: AppStartFindings,
    /** The registered guards; none by default, so a marker needing one fails closed. */
    private val guards: Lazy<List<RouteParamsGuard>> = lazy { emptyList() },
) : AppLifeCycleHooks.OnAppStarting {

    companion object {
        /** The source of the findings. */
        const val SOURCE = "Route validation"
    }

    override val executionOrder: ExecutionOrder = ExecutionOrder.StartChecks

    override suspend fun onAppStarting(application: Application) {
        report(application.log)
    }

    /** Reports each message of [validate] as an error; a validation that throws is logged to [log] and is an error. */
    @Suppress("TooGenericExceptionCaught")
    internal fun report(log: Logger) {
        val errors = try {
            validate()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            log.error("$SOURCE could not run", e)
            findings.error(SOURCE, "$SOURCE could not run (${e::class.simpleName}), see the log")
            return
        }

        errors.forEach { findings.error(SOURCE, it) }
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

                    errors.addAll(unguarded(route))
                }
            }
        }

        return errors
    }

    /** One error naming the [RequiresRouteGuard] markers of [route]'s params that no registered guard covers. */
    private fun unguarded(route: ApiRoute<*>): List<String> {
        val params = route.typedRoute.reifiedParamsType.cls

        val uncovered = (listOf(params) + params.allSuperclasses)
            .filter { it.hasAnnotation<RequiresRouteGuard>() }
            .filter { marker -> guards.value.none { guard -> guard.covers.any { marker.isSubclassOf(it) } } }
            .takeIf { it.isNotEmpty() }
            ?: return emptyList()

        val name = params.simpleName ?: params.java.name
        val markers = uncovered.joinToString { "'${it.simpleName ?: it.java.name}'" }

        return listOf(
            "Route '${route.method.value} ${route.pattern.pattern}': params '$name' implement $markers, which " +
                    "needs a route guard (@RequiresRouteGuard), but no registered RouteParamsGuard covers it, so " +
                    "the route would go unchecked. Fix: install the module that registers its guard."
        )
    }
}
