package io.peekandpoke.funktor.saas.isolation

import io.peekandpoke.funktor.rest.ApiRoute
import io.peekandpoke.funktor.rest.RouteBootCheck
import io.peekandpoke.ultra.slumber.builtin.polymorphism.PolymorphicParentUtil
import io.peekandpoke.ultra.vault.Database
import io.peekandpoke.ultra.vault.New
import io.peekandpoke.ultra.vault.Ref
import io.peekandpoke.ultra.vault.Storable
import kotlin.reflect.KClass
import kotlin.reflect.KType
import kotlin.reflect.KTypeParameter
import kotlin.reflect.full.isSubclassOf
import kotlin.reflect.full.primaryConstructor

/**
 * Boot check (a [RouteBootCheck], ULTRA-00386): a request body must not carry an org-owned entity as `Ref`, `Stored`,
 * `New` or `Storable`. Nothing org-checks a body: a `Ref` loads the row its id names, a `Stored` or `New` is built
 * from the client's JSON. Bodies carry ids instead, loaded with [ApiMapper.load].
 *
 * Walks the declared body type: its type arguments, the upper bounds of type parameters, the primary-constructor
 * parameters of each class (what the body codec fills), the value type of a `Stored`, `New` or `Storable` that is
 * not refused itself (built from the client's JSON too), and the children and default types of polymorphic classes.
 * Each class is entered once; classes of `kotlin.*` and `java.*` are not entered, their type arguments are.
 *
 * Org-owned: a `Stored<X>` or `New<X>` when X is by the rule of [OrgIsolationBootCheck], or when X's own hierarchy
 * (X, its children, its default types) holds an [OrgAware] class; a `Ref<X>` when X is, or when any repository of the
 * [Database] can return an [OrgAware] row: a `Ref` id names its own collection, whatever X says. A `Storable<X>` is
 * treated like a `Ref` (fail closed). Without a [Database] every `Ref` counts (fail closed). What cannot be listed (a
 * star projection, a failing hierarchy) refuses the start too.
 */
class OrgAwareBodyBootCheck(
    /** Optional: without it every `Ref` in a body counts as org-owned. */
    private val database: Database? = null,
) : RouteBootCheck {

    private val types = OrgOwnedTypes(database)

    override fun validate(route: ApiRoute<*>): List<String> {
        val body = bodyTypeOf(route) ?: return emptyList()
        val at = "Route '${route.method.value} ${route.pattern.pattern}'"
        val name = body.shortName()

        val walk = Walk().apply { walk("body", body) }

        return listOfNotNull(
            walk.owned.takeIf { it.isNotEmpty() }?.let { found ->
                "$at: body '$name' carries org-owned (OrgAware) entities (${found.joinToString(", ")}), but an " +
                        "entity in a request body is never org-checked: a Ref loads the row its id names, in any " +
                        "collection and any org; a Stored or New is built from the client's JSON. Fix: carry the id " +
                        "(a String) and load it in the handler with ApiMapper.load(repo, id)" +
                        if (walk.hasNew) {
                            "; for a New, carry the fields and build the entity in the handler, with the org from " +
                                    "apiMapper.org."
                        } else {
                            "."
                        }
            },
            walk.unknown.takeIf { it.isNotEmpty() }?.let { found ->
                "$at: what body '$name' can carry cannot be listed (${found.joinToString("; ")}), so whether it " +
                        "holds org-owned entities is unknown. Fix that, or carry ids instead of entities."
            },
        )
    }

    private inner class Walk {
        val owned = mutableListOf<String>()
        val unknown = mutableListOf<String>()
        private val seen = HashSet<KClass<*>>()
        private val seenParams = HashSet<KTypeParameter>()

        /** True when a refused entity is a `New`. */
        var hasNew = false
            private set

        /** Why any `Ref` counts as org-owned, or null when no repository returns an OrgAware row. */
        private val refReason: String? by lazy {
            when (val names = types.orgAwareRepositoryNames()) {
                null -> "a Ref id names its own collection, and without a Database every collection counts"
                else -> names.takeIf { it.isNotEmpty() }?.let {
                    "a Ref id names its own collection, and repositories ${it.joinToString(", ") { n -> "'$n'" }} " +
                            "return OrgAware"
                }
            }
        }

        fun walk(path: String, type: KType) {
            when (val classifier = type.classifier) {
                is KTypeParameter -> {
                    if (seenParams.add(classifier)) classifier.upperBounds.forEach { walk(path, it) }
                }

                is KClass<*> -> klassType(path, type, classifier)

                else -> unknown += "$path: '$type' has no class"
            }
        }

        private fun klassType(path: String, type: KType, cls: KClass<*>) {
            if (cls.isSubclassOf(Storable::class)) {
                entity(path, type, cls)
                return
            }

            type.arguments.forEach { arg ->
                when (val argType = arg.type) {
                    null -> unknown += "$path: '${type.shortName()}' has a star projection"
                    else -> walk("$path[]", argType)
                }
            }

            klass(path, cls)
        }

        @Suppress("TooGenericExceptionCaught")
        fun klass(path: String, cls: KClass<*>) {
            if (cls.java.isPrimitive || cls.java.isEnum || cls.java.isArray) return
            if (cls.java.name.startsWith("kotlin.") || cls.java.name.startsWith("java.")) return
            if (!seen.add(cls)) return

            val (params, variants) = try {
                cls.primaryConstructor?.parameters.orEmpty() to polymorphicVariants(cls)
            } catch (e: Throwable) {
                if (e is OutOfMemoryError) throw e

                unknown += "$path: ${types.explain(e, cls)}"
                return
            }

            params.forEach { param ->
                val label = param.name ?: "?"

                walk(if (path == "body") label else "$path.$label", param.type)
            }

            variants.forEach { klass("$path(${types.nameOf(it)})", it) }
        }

        @Suppress("TooGenericExceptionCaught")
        private fun entity(path: String, type: KType, cls: KClass<*>) {
            val innerType = type.arguments.firstOrNull()?.type
            val inner = innerType?.classifier as? KClass<*>

            if (innerType == null || inner == null) {
                unknown += "$path: '${type.shortName()}' names no entity class"
                return
            }

            // A Ref loads whatever row its id names; a Storable is treated like a Ref (fail closed)
            val refLike = cls == Ref::class || cls == Storable::class
            val ownedBefore = owned.size

            try {
                when {
                    types.isOrgAware(inner) -> owned += "$path: ${type.shortName()}"

                    refLike && refReason != null -> owned += "$path: ${type.shortName()} ($refReason)"

                    else -> ownedByType(path, type, inner)
                }
            } catch (e: Throwable) {
                if (e is OutOfMemoryError) throw e

                unknown += "$path: ${types.explain(e, inner)}"
                return
            }

            if (owned.size > ownedBefore && cls == New::class) hasNew = true

            // The value of a Stored, New or Storable is built from the client's JSON: its own refs are client-chosen.
            // Not walked when the entity itself is refused already: it has to go anyway.
            if (cls != Ref::class && owned.size == ownedBefore) walk(path, innerType)
        }

        /** Refuses [type] when [inner] can be loaded as, or built as, an OrgAware class. */
        private fun ownedByType(path: String, type: KType, inner: KClass<*>) {
            val (source, returned) = types.returnable(inner)
            val fromSource = returned.filter { types.isOrgAware(it) }.distinct()
            val fromOwn = types.ownHierarchy(inner).filter { types.isOrgAware(it) }.distinct()

            when {
                fromSource.isNotEmpty() -> owned += "$path: ${type.shortName()} ($source ${types.names(fromSource)})"

                fromOwn.isNotEmpty() ->
                    owned += "$path: ${type.shortName()} (the hierarchy of '${types.nameOf(inner)}' holds OrgAware " +
                            "${types.names(fromOwn)})"
            }
        }
    }

    /** The children and default types of a polymorphic [cls]; empty for any other class. */
    private fun polymorphicVariants(cls: KClass<*>): List<KClass<*>> {
        if (!PolymorphicParentUtil.isPolymorphicParent(cls)) return emptyList()

        return PolymorphicParentUtil.getChildren(cls) + listOfNotNull(PolymorphicParentUtil.getDefaultType(cls))
    }

    private fun bodyTypeOf(route: ApiRoute<*>): KType? = when (route) {
        is ApiRoute.WithBody<*, *> -> route.bodyType.type
        is ApiRoute.WithBodyAndParams<*, *, *> -> route.bodyType.type
        is ApiRoute.Plain<*>, is ApiRoute.WithParams<*, *>, is ApiRoute.Sse<*> -> null
    }

    /** The type with simple class names, e.g. `List<Ref<Invoice>>`. */
    private fun KType.shortName(): String {
        val args = arguments.joinToString { it.type?.shortName() ?: "*" }
        val name = (classifier as? KClass<*>)?.let { types.nameOf(it) } ?: classifier.toString()

        return name + if (args.isEmpty()) "" else "<$args>"
    }
}
