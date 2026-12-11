package io.peekandpoke.ultra.slumber

import kotlin.reflect.KClass

/**
 * Namespace for the polymorphism opt-ins: [Parent], [Child] and [TypedChild].
 *
 * Nothing implements `Polymorphic` itself — a type opts in by letting its companion object implement
 * one of the nested interfaces. Sealed hierarchies already work without any opt-in; these interfaces
 * only customise the discriminator field, the type identifiers and the child set.
 */
interface Polymorphic {

    companion object {
        /**
         * Default type discriminator field name
         */
        const val defaultDiscriminator: String = "_type"
    }

    /**
     * Applies custom settings to a polymorphic parent class.
     *
     * To use it, let the companion object of the polymorphic parent implement this interface.
     *
     * ```
     * abstract class MyParent {
     *     companion object : Polymorphic.Parent {
     *         override val discriminator = "_field"
     *         override val childTypes = setOf(MyChild::class)
     *     }
     * }
     * ```
     *
     * An instance of the parent class itself cannot be written: a parent is not one of its own children.
     */
    interface Parent {
        companion object {
            /**
             * Builds a [PolymorphicChildrenToSerializers] for [T] — usable both as [Parent.childTypes]
             * and as a kotlinx-serialization module registration.
             */
            @Suppress("UnusedReceiverParameter")
            inline fun <reified T : Any> Parent.children(
                builder: PolymorphicChildrenToSerializers.Builder<T>.() -> Unit,
            ): PolymorphicChildrenToSerializers<T> {
                return PolymorphicChildrenToSerializers.Builder(T::class).apply(builder).build()
            }
        }

        /**
         * The name of the data field which acts as the discriminator, defaulting to
         * [Polymorphic.defaultDiscriminator].
         *
         * The discriminator is used to tell which child class needs to be de-serialized. Sealed classes below the
         * parent inherit it. A class under two parents that name different discriminators, or a child with a
         * property of this name, is an error when its codec is built.
         */
        val discriminator get(): String = Polymorphic.defaultDiscriminator

        /**
         * The default type for deserialization, or null.
         *
         * When set, an object of this type is created whenever the discriminator field is missing
         * from the data OR holds an identifier that maps to no known child. It must be a concrete subclass of the
         * parent that is not a polymorphic parent itself and is among its children (sealed, or listed in
         * [childTypes]), so that it can be written too; checked when the codec is built. Classes below the parent
         * use it when it is a subclass of theirs.
         */
        val defaultType get(): KClass<*>? = null

        /**
         * Extra child types, for hierarchies that are not (only) sealed.
         *
         * Sealed subclasses are picked up automatically and need not be listed here. Entries are
         * expanded transitively; an entry that is not a proper subclass of the parent, or two children with the
         * same identifier, is an error when the codec is built. Identifiers are taken from the child types
         * themselves. Read when a codec is built; a getter that computes the set should be `by lazy`.
         *
         * @see Child
         */
        val childTypes: Set<KClass<*>>
    }

    /**
     * Applies custom settings to a polymorphic child class.
     *
     * To use it, let the companion object of the polymorphic CHILD implement this interface.
     *
     * ```
     * class MyChild : MyParent() {
     *     companion object : Polymorphic.Child {
     *         override val identifier = "Child"
     *     }
     * }
     * ```
     */
    interface Child {
        /**
         * The identifier is used to decide, which child class is to be de-serialized.
         *
         * It will be written into or read from the [Parent.discriminator] field, and it takes
         * precedence over a `@SerialName` annotation on the same class.
         */
        val identifier: String
    }

    /**
     * Similar to [Child].
     *
     * Carries additional type information about the owning type.
     * This is useful for polymorphic queries where the type and the serialName are needed.
     *
     * ```
     * class MyChild : MyParent() {
     *     companion object : Polymorphic.TypedChild<MyChild> {
     *         override val identifier = "Child"
     *     }
     * }
     * ```
     *
     * This can then be used to query a repo:
     *
     * ```
     * suspend inline fun <reified T : MyParent> MyRepo.findFirst(type: TypedChild<T>): Stored<T>? {
     *     return findFirst {
     *         FOR(repo) { item ->
     *             FILTER(item._type EQ type.identifier)
     *             RETURN(item)
     *         }
     *     }?.castTyped()
     * }
     * ```
     *
     * [T] is a phantom parameter: it carries the owning type for call-site inference and is not used
     * by the serialization machinery.
     */
    interface TypedChild<T> : Child
}
