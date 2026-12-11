package io.peekandpoke.funktor.saas.isolation

import io.peekandpoke.ultra.slumber.builtin.polymorphism.PolymorphicParentUtil
import io.peekandpoke.ultra.vault.Database
import kotlin.reflect.KClass
import kotlin.reflect.full.allSuperclasses

/**
 * Which classes an entity slot of type X (`Stored<X>`, `Ref<X>`, ...) can hold, for the org-owned checks on params
 * ([OrgIsolationBootCheck]) and bodies ([OrgAwareBodyBootCheck]). See [OrgIsolationBootCheck] for the rule.
 */
internal class OrgOwnedTypes(private val database: Database?) {

    /**
     * What a `Stored<X>` param can be loaded as, with a phrase naming where that comes from: the classes of the
     * repository resolving [x]; else every polymorphic ancestor of [x] with all its children. The vault converter
     * cannot load X without a repository, so that arm is for custom converters. Both are closed over default types.
     */
    fun returnable(x: KClass<*>): Pair<String, List<KClass<*>>> {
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

    /** [x], its polymorphic children and its default types: what the codec can build for an X from JSON. */
    fun ownHierarchy(x: KClass<*>): List<KClass<*>> = withDefaults(listOf(x) + PolymorphicParentUtil.getChildren(x))

    /**
     * The repositories that can return an [OrgAware] row (their stored classes, closed over default types); null
     * without a [Database]. A `Ref` id names its own collection, so any of these can answer a `Ref` of any type.
     */
    fun orgAwareRepositoryNames(): List<String>? = database?.getRepositories()
        ?.filter { repo -> withDefaults(repo.getAllStoredClasses().toList()).any { isOrgAware(it) } }
        ?.map { it.name }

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

    fun explain(e: Throwable, x: KClass<*>): String = when (e) {
        // Slumber refuses a childTypes cycle with an IllegalStateException now (ULTRA-00340); kept as a defence
        // should a cycle it does not see still recurse.
        is StackOverflowError ->
            "StackOverflowError, a Polymorphic.Parent whose childTypes lead back to itself"

        else -> "${e::class.simpleName ?: e::class.java.name}: ${e.message ?: "reflection on '${nameOf(x)}' failed"}"
    }

    fun isOrgAware(cls: KClass<*>) = OrgAware::class.java.isAssignableFrom(cls.java)

    fun nameOf(cls: KClass<*>) = cls.simpleName ?: cls.java.name

    fun names(classes: List<KClass<*>>) = classes.joinToString(", ") { nameOf(it) }
}
