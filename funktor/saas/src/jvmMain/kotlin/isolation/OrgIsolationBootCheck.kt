package io.peekandpoke.funktor.saas.isolation

import io.peekandpoke.funktor.core.broker.entityRefParams
import io.peekandpoke.funktor.rest.ApiRoute
import io.peekandpoke.funktor.rest.RouteBootCheck
import io.peekandpoke.ultra.vault.Database
import kotlin.reflect.KClass

/**
 * Boot check (a [RouteBootCheck]): a route whose params resolve an [OrgAware] entity from the URL
 * MUST declare its addressed org via [OrgAwareParam] — otherwise the framework cannot bind the
 * request to the caller's org and `OrgIsolationGuard` never runs, leaving a cross-org IDOR.
 *
 * Whether an ENTITY is `OrgAware` is the developer's opt-in; this only forces the param side once an
 * org-owned entity is actually resolved by the route.
 *
 * A param `Stored<X>` (or `Storable<X>`) counts as org-owned when X is `OrgAware` or when the
 * repository that resolves it can return an `OrgAware` row: the converter loads ANY row of the
 * repository storing X (`Database.getRepositoryStoringOrNull(X)`, whose `stores` accepts subtypes)
 * and nothing checks the row is an X. So all of that repository's `getAllStoredClasses()` count, not
 * only X's subtypes: an open intermediate type, or a sibling of an `OrgAware` type, is forced too. The
 * `OrgAwareParam` guard then checks the RUNTIME value, so a foreign `OrgAware` row in such a slot is
 * refused. Without a `Database` (or a repository for X) the check takes every polymorphic ancestor of
 * X (sealed, or with a `Polymorphic.Parent` companion) with all its children: the vault converter
 * cannot load X without a repository, so that arm is for custom converters. Default types count,
 * closed over their own children and defaults. (ULTRA-00094, maintainer decisions 2026-12-10.)
 *
 * A failure listing those types (a `StackOverflowError` from a `childTypes` cycle: `getChildren` has
 * no cycle guard; reflection failing on an inaccessible companion) refuses the start too, with an
 * error naming the failure (fail closed, explained). Only an `OutOfMemoryError` is rethrown; the
 * route-check runner (`ValidateRoutesOnAppStarting`) reports that as a start error too.
 */
class OrgIsolationBootCheck(
    /** Optional: without it the check falls back to the polymorphic hierarchy of the param's type. */
    private val database: Database? = null,
) : RouteBootCheck {

    private val types = OrgOwnedTypes(database)

    @Suppress("TooGenericExceptionCaught")
    override fun validate(route: ApiRoute<*>): List<String> {
        val paramsType = route.typedRoute.reifiedParamsType
        val name = nameOf(paramsType.cls)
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
                    val (source, returned) = returnable(inner)

                    returned.filter { isOrgAware(it) }.distinct()
                        .takeIf { it.isNotEmpty() }
                        ?.let { owned += "$field ($source ${names(it)})" }
                } catch (e: Throwable) {
                    if (e is OutOfMemoryError) throw e

                    unknown += "$field: ${explain(e, inner)}"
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
                "$at: what params '$name' can resolve cannot be listed (${fields.joinToString("; ")}), so " +
                        "whether it is org-owned is unknown. Fix that, or implement OrgAwareParam on '$name'."
            },
        )
    }

    private fun returnable(x: KClass<*>) = types.returnable(x)

    private fun explain(e: Throwable, x: KClass<*>) = types.explain(e, x)

    private fun isOrgAware(cls: KClass<*>) = types.isOrgAware(cls)

    private fun nameOf(cls: KClass<*>) = types.nameOf(cls)

    private fun names(classes: List<KClass<*>>) = types.names(classes)
}
