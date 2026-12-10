package io.peekandpoke.funktor.saas.isolation

import io.peekandpoke.funktor.rest.ApiRoute
import io.peekandpoke.funktor.rest.RouteBootCheck
import io.peekandpoke.ultra.slumber.builtin.polymorphism.PolymorphicParentUtil
import io.peekandpoke.ultra.vault.Database
import io.peekandpoke.ultra.vault.Storable
import kotlin.reflect.KClass
import kotlin.reflect.KType
import kotlin.reflect.full.isSubclassOf
import kotlin.reflect.full.primaryConstructor
import kotlin.reflect.jvm.jvmErasure

/**
 * Boot check (a [RouteBootCheck], ULTRA-00386): a request body must not carry an org-owned entity as `Ref`, `Stored`,
 * `New` or `Storable`. Nothing org-checks a body: a `Ref` loads any org's row, a `Stored` or `New` is built from the
 * client's JSON. Bodies carry ids instead, loaded with [ApiMapper.load].
 *
 * Walks the declared body type: its type arguments, the primary-constructor parameters of each class (what the body
 * codec fills), and the children and default types of polymorphic classes. Each class is entered once; classes of
 * `kotlin.*` and `java.*` are not entered, their type arguments are. An entity type X is org-owned by the rule of
 * [OrgIsolationBootCheck]. A failure listing the types refuses the start too (fail closed).
 */
class OrgAwareBodyBootCheck(
    /** Optional: without it the check falls back to the polymorphic hierarchy of the entity type. */
    private val database: Database? = null,
) : RouteBootCheck {

    private val types = OrgOwnedTypes(database)

    override fun validate(route: ApiRoute<*>): List<String> {
        val body = bodyTypeOf(route) ?: return emptyList()
        val at = "Route '${route.method.value} ${route.pattern.pattern}'"
        val name = body.shortName()

        val walk = Walk().apply { type("body", body) }

        return listOfNotNull(
            walk.owned.takeIf { it.isNotEmpty() }?.let { found ->
                "$at: body '$name' carries org-owned (OrgAware) entities (${found.joinToString(", ")}), but an " +
                        "entity in a request body is never org-checked: a Ref loads any org's row, a Stored or New is " +
                        "built from the client's JSON. Fix: carry the id (a String) and load it in the handler with " +
                        "ApiMapper.load(repo, id)."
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

        fun type(path: String, type: KType) {
            val cls = type.classifier as? KClass<*> ?: return

            if (cls.isSubclassOf(Storable::class)) {
                entity(path, type)
                return
            }

            type.arguments.forEach { arg -> arg.type?.let { type("$path[]", it) } }

            klass(path, cls)
        }

        @Suppress("TooGenericExceptionCaught")
        fun klass(path: String, cls: KClass<*>) {
            if (cls.java.isPrimitive || cls.java.isEnum || cls.java.isArray) return
            if (cls.java.name.startsWith("kotlin.") || cls.java.name.startsWith("java.")) return
            if (!seen.add(cls)) return

            cls.primaryConstructor?.parameters?.forEach { param ->
                type(if (path == "body") param.name ?: "?" else "$path.${param.name}", param.type)
            }

            val variants = try {
                polymorphicVariants(cls)
            } catch (e: Throwable) {
                if (e is OutOfMemoryError) throw e

                unknown += "$path: ${types.explain(e, cls)}"
                emptyList()
            }

            variants.forEach { klass("$path(${types.nameOf(it)})", it) }
        }

        @Suppress("TooGenericExceptionCaught")
        private fun entity(path: String, type: KType) {
            val inner = type.arguments.firstOrNull()?.type?.classifier as? KClass<*>

            if (inner == null) {
                unknown += "$path: '${type.shortName()}' names no entity class"
                return
            }

            if (types.isOrgAware(inner)) {
                owned += "$path: ${type.shortName()}"
                return
            }

            try {
                val (source, returned) = types.returnable(inner)

                returned.filter { types.isOrgAware(it) }.distinct()
                    .takeIf { it.isNotEmpty() }
                    ?.let { owned += "$path: ${type.shortName()} ($source ${types.names(it)})" }
            } catch (e: Throwable) {
                if (e is OutOfMemoryError) throw e

                unknown += "$path: ${types.explain(e, inner)}"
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
        else -> null
    }

    /** The type with simple class names, e.g. `List<Ref<Invoice>>`. */
    private fun KType.shortName(): String {
        val args = arguments.joinToString { it.type?.shortName() ?: "*" }

        return types.nameOf(jvmErasure) + if (args.isEmpty()) "" else "<$args>"
    }
}
