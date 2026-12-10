package io.peekandpoke.funktor.saas.isolation

import io.peekandpoke.funktor.core.broker.entityRefParams
import io.peekandpoke.funktor.rest.ApiRoute
import io.peekandpoke.funktor.rest.RouteBootCheck
import io.peekandpoke.ultra.slumber.builtin.polymorphism.PolymorphicParentUtil
import io.peekandpoke.ultra.vault.Database
import kotlin.reflect.KClass
import kotlin.reflect.full.allSuperclasses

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

    /**
     * What a `Stored<X>` param can be loaded as, with a phrase naming where that comes from: the classes of the
     * repository resolving [x]; else every polymorphic ancestor of [x] with all its children. The vault converter
     * cannot load X without a repository, so that arm is for custom converters. Both are closed over default types.
     */
    private fun returnable(x: KClass<*>): Pair<String, List<KClass<*>>> {
        val repository = database?.getRepositoryStoringOrNull(x)

        val (source, classes) = when (repository) {
            null -> {
                val parents = (listOf(x) + x.allSuperclasses).filter { PolymorphicParentUtil.isPolymorphicParent(it) }
                    .ifEmpty { listOf(x) }
                val hierarchy = parents.flatMap { listOf(it) + PolymorphicParentUtil.getChildren(it) }
                val where = "the hierarchy of '${names(parents)}'"

                when (database) {
                    null -> "$where also returns OrgAware"
                    else -> "no repository stores '${nameOf(x)}'; $where holds OrgAware"
                } to hierarchy
            }

            else -> "repository '${repository.name}' also returns OrgAware" to repository.getAllStoredClasses().toList()
        }

        return source to withDefaults(classes)
    }

    /**
     * [classes] plus each default type, its children and their default types, to a fixpoint: a default is
     * awoken as any row's type. Each class once, so a cycle of defaults ends.
     */
    private fun withDefaults(classes: List<KClass<*>>): List<KClass<*>> {
        val seen = LinkedHashSet(classes)
        val queue = ArrayDeque(classes)

        while (queue.isNotEmpty()) {
            val default = PolymorphicParentUtil.getDefaultType(queue.removeFirst()) ?: continue

            (listOf(default) + PolymorphicParentUtil.getChildren(default)).forEach {
                if (seen.add(it)) queue.add(it)
            }
        }

        return seen.toList()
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
