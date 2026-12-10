package io.peekandpoke.funktor.saas.isolation

import io.peekandpoke.funktor.core.broker.entityRefParams
import io.peekandpoke.funktor.rest.ApiRoute
import io.peekandpoke.funktor.rest.RouteBootCheck
import io.peekandpoke.ultra.slumber.builtin.polymorphism.PolymorphicParentUtil
import io.peekandpoke.ultra.vault.Database
import kotlin.reflect.KClass
import kotlin.reflect.full.allSuperclasses
import kotlin.reflect.full.isSubclassOf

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
 * refused. Without a `Database` (or a repository for X) the check takes the root of X's polymorphic
 * ancestors (sealed, or with a `Polymorphic.Parent` companion) and all its children. A parent's
 * `defaultType` counts too. (ULTRA-00094, maintainer decisions 2026-12-10.)
 *
 * A failure listing those types (a `StackOverflowError` from a `childTypes` cycle: `getChildren` has
 * no cycle guard; reflection failing on an inaccessible companion) refuses the start too, with an
 * error naming the failure (fail closed, explained). Only an `OutOfMemoryError` is rethrown.
 */
class OrgIsolationBootCheck(
    /** Optional: without it the check falls back to the polymorphic hierarchy of the param's type. */
    private val database: Database? = null,
) : RouteBootCheck {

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
                        ?.let { owned += "$field ($source also returns OrgAware ${names(it)})" }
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

    /**
     * What a `Stored<X>` param can be loaded as, and where that comes from: the classes of the repository
     * resolving [x], else the hierarchy of [x]'s polymorphic root; each with the default types of its parents.
     */
    private fun returnable(x: KClass<*>): Pair<String, List<KClass<*>>> {
        val repository = database?.getRepositoryStoringOrNull(x)

        val (source, classes) = when (repository) {
            null -> {
                val roots = rootsOf(x)
                val hierarchy = roots.flatMap { listOf(it) + PolymorphicParentUtil.getChildren(it) }

                "the hierarchy of '${names(roots)}'" to hierarchy
            }

            else -> "repository '${repository.name}'" to repository.getAllStoredClasses().toList()
        }

        val defaults = classes.mapNotNull { PolymorphicParentUtil.getDefaultType(it) }

        return source to (classes + defaults)
    }

    /** The topmost polymorphic parents among [x] and its supertypes; [x] itself when it has none. */
    private fun rootsOf(x: KClass<*>): List<KClass<*>> {
        val parents = (listOf(x) + x.allSuperclasses).filter { PolymorphicParentUtil.isPolymorphicParent(it) }

        return parents.filter { p -> parents.none { it != p && p.isSubclassOf(it) } }.ifEmpty { listOf(x) }
    }

    private fun explain(e: Throwable, x: KClass<*>): String = when (e) {
        is StackOverflowError ->
            "StackOverflowError, a Polymorphic.Parent whose childTypes lead back to itself"

        else -> "${e::class.simpleName ?: e::class.java.name}: ${e.message ?: "reflection on '${nameOf(x)}' failed"}"
    }

    private fun isOrgAware(cls: KClass<*>) = OrgAware::class.java.isAssignableFrom(cls.java)

    private fun nameOf(cls: KClass<*>) = cls.simpleName ?: cls.java.name

    private fun names(classes: List<KClass<*>>) = classes.joinToString(", ") { nameOf(it) }
}
