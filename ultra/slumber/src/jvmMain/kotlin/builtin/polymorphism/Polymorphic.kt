package io.peekandpoke.ultra.slumber.builtin.polymorphism

import io.peekandpoke.ultra.reflection.ReifiedKType
import io.peekandpoke.ultra.slumber.AdditionalSerialName
import io.peekandpoke.ultra.slumber.Codec.Companion.approximatedType
import io.peekandpoke.ultra.slumber.Polymorphic
import io.peekandpoke.ultra.slumber.PolymorphicChildrenToSerializers
import io.peekandpoke.ultra.slumber.builtin.objects.DataClassSlumberer
import io.peekandpoke.ultra.slumber.builtin.objects.slumberFields
import kotlinx.serialization.SerialName
import kotlin.reflect.KClass
import kotlin.reflect.KType
import kotlin.reflect.KTypeParameter
import kotlin.reflect.KTypeProjection
import kotlin.reflect.full.allSuperclasses
import kotlin.reflect.full.allSupertypes
import kotlin.reflect.full.companionObjectInstance
import kotlin.reflect.full.createType
import kotlin.reflect.full.isSubclassOf
import kotlin.reflect.full.primaryConstructor
import kotlin.reflect.full.withNullability
import kotlin.reflect.jvm.jvmName

/**
 * Reflection helpers for the CHILD side of a polymorphic hierarchy: recognition and type identifiers.
 *
 * Mirrored by `ultra/codegen`'s TypeWalker, so any change here changes the generated TypeScript too.
 */
object PolymorphicChildUtil {

    /**
     * Builds the slumberer for a child [type]: a [DataClassSlumberer] plus the discriminator/identifier pair.
     *
     * The discriminator is [PolymorphicParentUtil.resolveDiscriminator] of the child, the function every parent
     * awaker uses, so a child writes the field each of its parents reads. Throws at resolution when the child's
     * parents disagree on the discriminator (ULTRA-00340 decision 13), when a written field carries the
     * discriminator's name (decision 45), or when a polymorphic parent of the child cannot read it back (its
     * [PolymorphicParentUtil.getChildren] does not reach it, e.g. past an abstract class that is not sealed). For an
     * abstract [type] the slumberer only re-dispatches on the runtime class.
     */
    fun createChildSlumberer(type: KType): PolymorphicChildSlumberer {

        val cls = type.classifier as KClass<*>

        if (cls.isAbstract || cls.java.isInterface) {
            return PolymorphicChildSlumberer(cls = cls, discriminator = "", identifier = "", childSlumberer = null)
        }

        val discriminator = PolymorphicParentUtil.resolveDiscriminator(cls)

        val fields = slumberFields(ReifiedKType(type)).map { (prop, _) -> prop.name }

        check(discriminator !in fields) {
            "Polymorphic child ${cls.qualifiedName} has a property '$discriminator', the name of its discriminator: " +
                    "rename the property or choose another discriminator"
        }

        PolymorphicParentUtil.polymorphicParentsOf(cls).forEach { parent ->
            check(cls in PolymorphicParentUtil.getChildren(parent)) {
                "Polymorphic child ${cls.qualifiedName} cannot be read back through its parent " +
                        "${parent.qualifiedName}: it is not among its children. List it in childTypes, or make " +
                        "every class between them sealed"
            }
        }

        return PolymorphicChildSlumberer(
            cls = cls,
            discriminator = discriminator,
            identifier = getIdentifier(cls),
            childSlumberer = DataClassSlumberer(type),
        )
    }

    /**
     * Checks if the given [cls] is a polymorphic child.
     *
     * A class is recognized as a polymorphic child when ANY of these holds:
     * 1. its companion object implements [Polymorphic.Child]
     * 2. any of its supertypes is sealed
     * 3. it carries a [SerialName] annotation
     * 4. one of its supertypes has a companion object implementing [Polymorphic.Parent]
     *
     * By rule 3 a class that carries `@SerialName` only for kotlinx is written with a `_type` field it never reads;
     * kept on purpose (ULTRA-00340 decision 14). ultra/codegen's TypeWalker mirrors the rule.
     */
    fun isPolymorphicChild(cls: KClass<*>): Boolean =
        cls.companionObjectInstance is Polymorphic.Child ||
                cls.allSupertypes.any { (it.classifier as? KClass<*>)?.isSealed ?: false } ||
                cls.annotations.filterIsInstance<SerialName>().isNotEmpty() ||
                PolymorphicParentUtil.getParent(cls) != null

    /**
     * True when [cls] has a polymorphic parent above it (a sealed supertype or a [Polymorphic.Parent] companion), so
     * that a value of it is read through a discriminator.
     */
    internal fun hasPolymorphicParent(cls: KClass<*>): Boolean =
        PolymorphicParentUtil.polymorphicParentsOf(cls).isNotEmpty()

    /**
     * Gets all serial identifiers of the class, each paired with [cls] itself.
     *
     * Combines the results of [getIdentifier] and [getAdditionalIdentifiers]. The FIRST entry is
     * always the primary identifier — the one that gets written when slumbering; the rest are
     * read-only aliases.
     */
    fun getAllIdentifiers(cls: KClass<*>): List<Pair<String, KClass<*>>> {
        return listOf(
            getIdentifier(cls) to cls
        ).plus(
            getAdditionalIdentifiers(cls).map { it to cls }
        )
    }

    /**
     * Get the primary type identifier of a child class — the value written on slumbering.
     *
     * First we try to get the identifier from [Polymorphic.Child.identifier].
     * Then we look for a [SerialName] annotation.
     * Otherwise, we use the qualified name of the class, as kotlinx does (ULTRA-00340 decision 15) — which means
     * renaming or moving the class invalidates already-persisted data unless an [AdditionalSerialName] alias is
     * added. Stored hierarchies should name their children explicitly.
     */
    fun getIdentifier(cls: KClass<*>) = when (val companion = cls.companionObjectInstance) {

        is Polymorphic.Child -> companion.identifier

        else -> {

            val annotation = cls.annotations.filterIsInstance<SerialName>().firstOrNull()

            when {
                annotation != null -> annotation.value
                else -> cls.qualifiedName ?: cls.jvmName
            }
        }
    }

    /**
     * Gets the read-only alias identifiers of a class from its [AdditionalSerialName] annotations.
     *
     * Class-level annotations only; these are accepted on awaking and never written on slumbering,
     * which is what makes them usable for migrating away from obsolete serial names.
     */
    private fun getAdditionalIdentifiers(cls: KClass<*>): List<String> {
        return cls.annotations.filterIsInstance<AdditionalSerialName>()
            .map { it.value }
    }
}

/**
 * Reflection helpers for the PARENT side of a polymorphic hierarchy: discriminator, child set and
 * the awaker/slumberer built from them.
 *
 * Also consumed outside slumber — `ultra/vault`'s `Repository.getAllStoredClasses` and
 * `ultra/codegen`'s TypeWalker both build on [getChildren] / [getDiscriminator].
 *
 * The `create*` and `resolve*` functions validate the hierarchy and throw an [IllegalStateException] naming the
 * classes when it is misconfigured (ULTRA-00340 F4); a failed resolution is not cached.
 */
object PolymorphicParentUtil {

    /** A polymorphic awaker for [cls], its type parameters approximated by their bounds. */
    fun createParentAwaker(cls: KClass<*>): PolymorphicAwaker = createParentAwaker(cls.approximatedType())

    /**
     * Creates a polymorphic awaker for the declared [type].
     *
     * The identifier map is a fixed allow-list derived from [getChildren] of the class of [type] — incoming data
     * selects a class from it and can never name one outside it. Each child is awoken with the type arguments of
     * [type] bound into it (P1A-3). Discriminator and default come from [resolveDiscriminator] and
     * [resolveDefaultType], as on the write side (ULTRA-00154).
     *
     * Throws at resolution for two children sharing an identifier, a child type parameter that [type] cannot bind
     * (decision 10), a child with a field named like the discriminator (decision 45), and the errors of the
     * `resolve*` functions.
     */
    fun createParentAwaker(type: KType): PolymorphicAwaker {

        val cls = type.classifier as KClass<*>

        val discriminator: String = resolveDiscriminator(cls)

        val children = getIdentifiersToChildClasses(cls)

        val bound = children.values.distinct().associateWith { child ->
            resolveDiscriminator(child)

            child.primaryConstructor?.parameters?.forEach { param ->
                check(param.name != discriminator) {
                    "Polymorphic child ${child.qualifiedName} of ${cls.qualifiedName} has a property " +
                            "'$discriminator', the name of its discriminator: rename the property or choose another " +
                            "discriminator"
                }
            }

            bindChildType(type, child)
        }

        return PolymorphicAwaker(
            discriminator = discriminator,
            map = children.mapValues { (_, child) -> bound.getValue(child) },
            default = resolveDefaultType(cls)?.let { bindChildType(type, it) },
            type = type,
        )
    }

    /**
     * Maps every identifier (primary and alias) of every child of [cls] to the class it awakes to.
     *
     * Throws when two children share an identifier, primary or alias (E4): one of them would be unreachable.
     */
    fun getIdentifiersToChildClasses(cls: KClass<*>): Map<String, KClass<*>> {
        val result = LinkedHashMap<String, KClass<*>>()

        getChildren(cls)
            .flatMap { child -> PolymorphicChildUtil.getAllIdentifiers(child) }
            .forEach { (identifier, child) ->
                val other = result.putIfAbsent(identifier, child)

                check(other == null || other == child) {
                    "Polymorphic children ${other?.qualifiedName} and ${child.qualifiedName} of " +
                            "${cls.qualifiedName} share the identifier '$identifier'"
                }
            }

        return result
    }

    /**
     * Creates a polymorphic slumberer for the given [cls].
     *
     * Reached when the DECLARED slumber target is the parent type. It re-dispatches on the runtime class, whose
     * [PolymorphicChildSlumberer] writes the identifier; an instance of [cls] itself is refused (E2).
     */
    fun createParentSlumberer(cls: KClass<*>): PolymorphicParentSlumberer {

        resolveDiscriminator(cls)

        return PolymorphicParentSlumberer(cls)
    }

    /**
     * Checks if the given [cls] is a polymorphic parent.
     *
     * A class is recognized as a polymorphic parent when it either:
     *    1. is a sealed class
     * or 2. has a companion object of type [Polymorphic.Parent]
     */
    fun isPolymorphicParent(cls: KClass<*>): Boolean =
        cls.isSealed || cls.companionObjectInstance is Polymorphic.Parent

    /**
     * Gets the name of the discriminator field.
     *
     * Returns [Polymorphic.Parent.discriminator] from the companion object of [cls] itself — it does
     * NOT walk up the hierarchy. The codecs use [resolveDiscriminator].
     * Falls back to [Polymorphic.defaultDiscriminator].
     */
    fun getDiscriminator(cls: KClass<*>?): String =
        (cls?.companionObjectInstance as? Polymorphic.Parent)?.discriminator
            ?: Polymorphic.defaultDiscriminator

    /**
     * The discriminator [cls] is written and read with: the one of every polymorphic parent at or above [cls].
     *
     * A sealed class without a [Polymorphic.Parent] companion takes the discriminator of the companions above it,
     * else [Polymorphic.defaultDiscriminator]. Throws when two of them differ (ULTRA-00340 decision 13), naming both
     * parents and both field names.
     */
    fun resolveDiscriminator(cls: KClass<*>): String {
        val sources = LinkedHashMap<String, KClass<*>>()

        selfAndSuperclasses(cls).filter { isPolymorphicParent(it) }.forEach { parent ->
            val declared = selfAndSuperclasses(parent).filter { it.companionObjectInstance is Polymorphic.Parent }

            when (declared.isEmpty()) {
                true -> sources.putIfAbsent(Polymorphic.defaultDiscriminator, parent)
                false -> declared.forEach { sources.putIfAbsent(getDiscriminator(it), it) }
            }
        }

        check(sources.size <= 1) {
            "${cls.qualifiedName} has polymorphic parents with different discriminators: " +
                    sources.entries.joinToString(", ") { (field, parent) -> "${parent.qualifiedName} reads '$field'" }
        }

        return sources.keys.firstOrNull() ?: Polymorphic.defaultDiscriminator
    }

    /**
     * Gets the default type declared by the companion object of [cls] itself ([Polymorphic.Parent.defaultType]),
     * or null. The codecs use [resolveDefaultType].
     */
    fun getDefaultType(cls: KClass<*>?): KClass<*>? = when (val companion = cls?.companionObjectInstance) {

        is Polymorphic.Parent -> companion.defaultType

        else -> null
    }

    /**
     * The default type for awaking [cls]: the nearest [Polymorphic.Parent.defaultType] at or above [cls] that is a
     * subclass of [cls], or null.
     *
     * [PolymorphicAwaker] awakes it when the discriminator is missing or holds an unknown identifier; without one
     * both are an `AwakerException`. Every default declared at or above [cls] is checked (decision 45): it must be
     * a concrete proper subclass of the class declaring it, not a polymorphic parent itself, and among its children
     * so that it can be written too.
     */
    fun resolveDefaultType(cls: KClass<*>): KClass<*>? {
        val declaring = selfAndSuperclasses(cls)
            .filter { it.companionObjectInstance is Polymorphic.Parent }
            .sortedByDescending { it.allSuperclasses.size }

        declaring.forEach { parent ->
            val default = getDefaultType(parent) ?: return@forEach

            check(
                // Not polymorphic itself: that also rules out the parent (P3C-5).
                default.isSubclassOf(parent) && !default.isAbstract &&
                        !default.java.isInterface && !isPolymorphicParent(default)
            ) {
                "The defaultType ${default.qualifiedName} of ${parent.qualifiedName} must be a concrete subclass " +
                        "of it that is not a polymorphic parent itself"
            }

            // Read as the default, it must also be writable: the child slumberer asks the same (m4, round 1).
            check(default in getChildren(parent)) {
                "The defaultType ${default.qualifiedName} of ${parent.qualifiedName} is not among its children: " +
                        "list it in childTypes, or make every class between them sealed"
            }
        }

        return declaring.firstNotNullOfOrNull { parent -> getDefaultType(parent)?.takeIf { it.isSubclassOf(cls) } }
    }

    /**
     * Gets all CONCRETE child types of a parent type, transitively, each once.
     *
     * Seeds from [Polymorphic.Parent.childTypes] plus [KClass.sealedSubclasses], then recurses into
     * every seed. Abstract and sealed intermediates are dropped from the result (they can never be a
     * runtime type). An abstract class that is neither sealed nor has `childTypes` hides its subclasses: they
     * cannot be found. Throws when `childTypes` lists [cls] itself or a class that is not a subclass of it (E11).
     */
    fun <T : Any> getChildren(cls: KClass<T>?): List<KClass<out T>> {

        if (cls == null) {
            return emptyList()
        }

        val result = LinkedHashSet<KClass<*>>()

        collectChildren(cls, result, mutableSetOf())

        @Suppress("UNCHECKED_CAST")
        return result.toList() as List<KClass<out T>>
    }

    private fun collectChildren(cls: KClass<*>, result: MutableSet<KClass<*>>, visited: MutableSet<KClass<*>>) {
        if (!visited.add(cls)) return

        val annotated = when (val companion = cls.companionObjectInstance) {
            is Polymorphic.Parent -> companion.childTypes.also { checkSerialNames(cls, it) }
            else -> emptySet()
        }

        annotated.forEach { child ->
            check(child != cls && child.isSubclassOf(cls)) {
                "The childTypes of ${cls.qualifiedName} list ${child.qualifiedName}, which is not a proper " +
                        "subclass of it"
            }
        }

        annotated.plus(cls.sealedSubclasses).forEach { child ->
            collectChildren(child, result, visited)

            if (!child.isAbstract && !child.isSealed && !child.java.isInterface) {
                result.add(child)
            }
        }
    }

    /**
     * When [childTypes] came from `Parent.children { add<X>() }`, every child's kotlinx `serialName` must be
     * Slumber's identifier; otherwise a kotlinx client cannot read what Slumber writes (P6B-8).
     */
    private fun checkSerialNames(parent: KClass<*>, childTypes: Set<KClass<*>>) {
        if (childTypes !is PolymorphicChildrenToSerializers<*>) return

        childTypes.entries.forEach { entry ->
            val identifier = PolymorphicChildUtil.getIdentifier(entry.type)
            val serialName = entry.serializer.descriptor.serialName

            check(identifier == serialName) {
                "Polymorphic child ${entry.type.qualifiedName} of ${parent.qualifiedName}: Slumber writes the " +
                        "identifier '$identifier', its kotlinx serializer reads '$serialName'. " +
                        "Give the child a matching @SerialName."
            }
        }
    }

    /**
     * Gets the nearest declared [Polymorphic.Parent] of the given class, or null.
     *
     * If [cls]'s own companion object implements [Polymorphic.Parent] it is returned as is.
     * Otherwise the first supertype (superclasses AND superinterfaces) whose companion object does
     * is returned. A pure sealed hierarchy without any Parent companion therefore yields null.
     * With several such supertypes the pick is arbitrary; the codecs use [resolveDiscriminator], which refuses
     * parents that disagree.
     */
    fun getParent(cls: KClass<*>): KClass<*>? = when (cls.companionObjectInstance) {

        is Polymorphic.Parent -> cls

        else -> cls.allSuperclasses.firstOrNull { it.companionObjectInstance is Polymorphic.Parent }
    }

    /** The polymorphic parents strictly above [cls]: sealed supertypes and those with a Parent companion. */
    internal fun polymorphicParentsOf(cls: KClass<*>): List<KClass<*>> =
        cls.allSuperclasses.filter { isPolymorphicParent(it) }

    /**
     * The type of [child] as a value of [parentType]: each type parameter of [child] bound to what the parent's
     * arguments say about it, a star where they say nothing more specific.
     *
     * Throws when a type parameter of [child] does not occur in its supertype for the parent's class: no parent
     * type can bind it (ULTRA-00340 decision 10).
     */
    internal fun bindChildType(parentType: KType, child: KClass<*>): KType {
        if (child.typeParameters.isEmpty()) return child.createType()

        val parentCls = parentType.classifier as KClass<*>

        val supertype = child.allSupertypes.firstOrNull { it.classifier == parentCls }

        val occurring = mutableSetOf<KTypeParameter>()
        val bindings = mutableMapOf<KTypeParameter, KTypeProjection>()

        supertype?.arguments?.zip(parentType.arguments)?.forEach { (pattern, actual) ->
            pattern.type?.let { unify(it, actual.type, occurring, bindings) }
        }

        val unbound = child.typeParameters.filter { it !in occurring }

        check(unbound.isEmpty()) {
            "Polymorphic child ${child.qualifiedName} of ${parentCls.qualifiedName}: the type parameter " +
                    "${unbound.joinToString { it.name }} cannot be bound from the parent's type arguments"
        }

        return child.createType(child.typeParameters.map { bindings[it] ?: KTypeProjection.STAR })
    }

    /**
     * Matches [pattern] (written with the child's type parameters) against [actual] (null for a star), recording
     * every parameter met in [occurring] and the first binding found for each in [bindings].
     */
    private fun unify(
        pattern: KType,
        actual: KType?,
        occurring: MutableSet<KTypeParameter>,
        bindings: MutableMap<KTypeParameter, KTypeProjection>,
    ) {
        when (val classifier = pattern.classifier) {
            is KTypeParameter -> {
                occurring.add(classifier)

                if (actual != null && classifier !in bindings) {
                    // A `T?` matched against `X?` binds T to X.
                    val bound = if (pattern.isMarkedNullable) actual.withNullability(false) else actual
                    bindings[classifier] = KTypeProjection.invariant(bound)
                }
            }

            is KClass<*> -> {
                val inner = actual?.takeIf { it.classifier == classifier }?.arguments

                pattern.arguments.forEachIndexed { index, arg ->
                    arg.type?.let { unify(it, inner?.getOrNull(index)?.type, occurring, bindings) }
                }
            }

            else -> Unit
        }
    }

    private fun selfAndSuperclasses(cls: KClass<*>): List<KClass<*>> = listOf(cls).plus(cls.allSuperclasses)
}
