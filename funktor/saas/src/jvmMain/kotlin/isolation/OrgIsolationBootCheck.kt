package io.peekandpoke.funktor.saas.isolation

import io.peekandpoke.funktor.core.broker.entityRefParams
import io.peekandpoke.funktor.rest.ApiRoute
import io.peekandpoke.funktor.rest.RouteBootCheck
import io.peekandpoke.ultra.slumber.builtin.polymorphism.PolymorphicParentUtil
import kotlin.reflect.KClass

/**
 * Boot check (a [RouteBootCheck]): a route whose params resolve an [OrgAware] entity from the URL
 * MUST declare its addressed org via [OrgAwareParam] — otherwise the framework cannot bind the
 * request to the caller's org and `OrgIsolationGuard` never runs, leaving a cross-org IDOR.
 *
 * Whether an ENTITY is `OrgAware` is the developer's opt-in; this only forces the param side once an
 * org-owned entity is actually resolved by the route.
 *
 * A param `Stored<X>` (or `Storable<X>`) counts as org-owned when X is `OrgAware` or ANY of its
 * polymorphic subtypes is (`PolymorphicParentUtil.getChildren`, transitive): a base-typed param over
 * `OrgAware` rows is forced too (ULTRA-00094, maintainer decision 2026-12-10).
 *
 * `getChildren` has no cycle guard: a `Polymorphic.Parent` whose `childTypes` lead back to itself
 * overflows the stack; reflection on an inaccessible companion throws. Such a param cannot be proven
 * safe, so it refuses the start too, with an error naming the failure (fail closed, explained). Only an
 * `OutOfMemoryError` is rethrown.
 */
class OrgIsolationBootCheck : RouteBootCheck {

    override fun validate(route: ApiRoute<*>): List<String> {
        val paramsType = route.typedRoute.reifiedParamsType
        val name = paramsType.cls.simpleName ?: paramsType.cls.toString()
        val at = "Route '${route.method.value} ${route.pattern.pattern}'"

        if (OrgAwareParam::class.java.isAssignableFrom(paramsType.cls.java)) return emptyList()

        val owned = mutableListOf<String>()
        val unknown = mutableListOf<String>()

        paramsType.entityRefParams().forEach { (param, type) ->
            val inner = type.arguments.firstOrNull()?.type?.classifier as? KClass<*> ?: return@forEach
            val field = param.name ?: "?"

            when {
                isOrgAware(inner) -> owned += field

                else -> try {
                    PolymorphicParentUtil.getChildren(inner).filter { isOrgAware(it) }.distinct()
                        .takeIf { it.isNotEmpty() }
                        ?.let { subs -> owned += "$field (OrgAware subtypes of '${inner.simpleName}': ${names(subs)})" }
                } catch (e: Throwable) {
                    if (e is OutOfMemoryError) throw e

                    unknown += "$field (${e::class.simpleName})"
                }
            }
        }

        return listOfNotNull(
            owned.takeIf { it.isNotEmpty() }?.let { fields ->
                "$at: params '$name' resolve org-owned (OrgAware) entities (${fields.joinToString(", ")}) but " +
                        "'$name' does not implement OrgAwareParam — the framework cannot bind the request to the " +
                        "caller's org, a cross-org IDOR. Fix: add an '{org}' path param and implement " +
                        "OrgAwareParam on '$name' (`override val org: Stored<Organisation>`), so " +
                        "OrgIsolationGuard enforces caller-binding + that every entity belongs to that org."
            },
            unknown.takeIf { it.isNotEmpty() }?.let { fields ->
                "$at: the subtypes of params '$name' (${fields.joinToString(", ")}) cannot be listed, so " +
                        "whether they are org-owned is unknown (a StackOverflowError: a Polymorphic.Parent whose " +
                        "childTypes lead back to itself). Fix that, or implement OrgAwareParam on '$name'."
            },
        )
    }

    private fun isOrgAware(cls: KClass<*>) = OrgAware::class.java.isAssignableFrom(cls.java)

    private fun names(classes: List<KClass<*>>) = classes.joinToString(", ") { it.simpleName ?: it.toString() }
}
