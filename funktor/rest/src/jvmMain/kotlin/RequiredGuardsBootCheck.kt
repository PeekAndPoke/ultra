package io.peekandpoke.funktor.rest

import kotlin.reflect.KClass
import kotlin.reflect.KType
import kotlin.reflect.full.allSuperclasses
import kotlin.reflect.full.hasAnnotation
import kotlin.reflect.jvm.jvmErasure

/**
 * Boot check for [RequiresRouteGuard] markers (ULTRA-00094 item 6).
 *
 * Refuses the start when a route's params implement a marker that no registered guard lists in
 * [RouteParamsGuard.covers] (exact class: covering a supertype does not count), and when a route's body implements
 * a marker at all: guards see the params only, never the body. For the body, the declared body type or one of its
 * type arguments counts; subtypes and properties are not inspected.
 */
class RequiredGuardsBootCheck(
    private val guards: Lazy<List<RouteParamsGuard>>,
) : RouteBootCheck {

    override fun validate(route: ApiRoute<*>): List<String> = validateAll(listOf(route))

    override fun validateAll(routes: List<ApiRoute<*>>): List<String> {
        val covered = guards.value.flatMap { it.covers }.toSet()

        val uncovered = routes
            .flatMap { route -> markersOf(paramsOf(route)).filter { it !in covered }.map { it to route } }
            .groupBy({ it.first }, { it.second })

        val paramErrors = uncovered.map { (marker, markerRoutes) ->
            val count = if (markerRoutes.size == 1) "1 route" else "${markerRoutes.size} routes"
            val listed = markerRoutes.joinToString {
                "'${it.method.value} ${it.pattern.pattern}' (params '${nameOf(paramsOf(it))}')"
            }
            val which = if (markerRoutes.size == 1) "this route" else "these routes"

            "Marker '${nameOf(marker)}' (@RequiresRouteGuard) is implemented by the params of $count ($listed), but " +
                    "no registered RouteParamsGuard covers it, so $which would go unchecked. Fix: install the module " +
                    "that registers its guard (see the marker's KDoc; for OrgAwareParam: funktorSaas), or declare " +
                    "the marker in your own guard's RouteParamsGuard.covers."
        }

        val bodyErrors = routes.mapNotNull { route ->
            val body = bodyTypeOf(route) ?: return@mapNotNull null
            val markers = body.allClasses().flatMap { markersOf(it) }.distinct().takeIf { it.isNotEmpty() }
                ?: return@mapNotNull null

            "Route '${route.method.value} ${route.pattern.pattern}': body '${body.shortName()}' implements " +
                    "${markers.joinToString { "'${nameOf(it)}'" }} (@RequiresRouteGuard), but markers on a body are " +
                    "never guarded; move it to the params."
        }

        return paramErrors + bodyErrors
    }

    private fun paramsOf(route: ApiRoute<*>): KClass<*> = route.typedRoute.reifiedParamsType.cls

    private fun bodyTypeOf(route: ApiRoute<*>): KType? = when (route) {
        is ApiRoute.WithBody<*, *> -> route.bodyType.type
        is ApiRoute.WithBodyAndParams<*, *, *> -> route.bodyType.type
        is ApiRoute.Plain<*>, is ApiRoute.WithParams<*, *>, is ApiRoute.Sse<*> -> null
    }

    /** The class of this type and of every type argument, recursively (a `List<X>` body carries X). */
    private fun KType.allClasses(): List<KClass<*>> =
        listOf(jvmErasure) + arguments.mapNotNull { it.type }.flatMap { it.allClasses() }

    /** The type with simple class names, e.g. `List<Item>`. */
    private fun KType.shortName(): String {
        val args = arguments.joinToString { it.type?.shortName() ?: "*" }

        return nameOf(jvmErasure) + if (args.isEmpty()) "" else "<$args>"
    }

    /** The [RequiresRouteGuard] markers among [cls] and all its supertypes. */
    private fun markersOf(cls: KClass<*>): List<KClass<*>> =
        (listOf(cls) + cls.allSuperclasses).filter { it.hasAnnotation<RequiresRouteGuard>() }

    private fun nameOf(cls: KClass<*>): String = cls.simpleName ?: cls.java.name
}
