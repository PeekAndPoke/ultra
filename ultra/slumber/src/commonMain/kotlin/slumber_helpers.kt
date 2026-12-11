package io.peekandpoke.ultra.slumber

import kotlinx.serialization.KSerializer
import kotlinx.serialization.modules.PolymorphicModuleBuilder
import kotlinx.serialization.modules.SerializersModuleBuilder
import kotlinx.serialization.modules.polymorphic
import kotlinx.serialization.serializer
import kotlin.reflect.KClass

/**
 * Registers all polymorphic subclasses defined in [c2s] with this [SerializersModuleBuilder].
 *
 * Slumber and kotlinx must agree on the wire: Slumber refuses, when it builds the parent's codec, a child whose
 * serializer's `serialName` differs from Slumber's identifier, and the `Json` that reads Slumber's output needs
 * `classDiscriminator` set to the parent's `Polymorphic.Parent.discriminator` (`_type` by default).
 */
// TODO: Test me
fun <T : Any> SerializersModuleBuilder.polymorphic(c2s: PolymorphicChildrenToSerializers<T>) {
    polymorphic(baseClass = c2s.base) {
        addChildren(c2s)
    }
}

/**
 * Adds all child subclasses from [items] to this [PolymorphicModuleBuilder].
 */
// TODO: Test me
fun <T : Any> PolymorphicModuleBuilder<T>.addChildren(items: PolymorphicChildrenToSerializers<T>) {
    items.entries.forEach {
        @Suppress("UNCHECKED_CAST")
        subclass(it.type as KClass<T>, it.serializer as KSerializer<T>)
    }
}

/**
 * Maps a polymorphic [base] class to its child types and their serializers.
 *
 * Implements [Set] over the child [KClass] types for easy membership checks. Equality and hash code are the [Set]'s,
 * so it equals any Set of the same types, both ways (P6A-9).
 */
data class PolymorphicChildrenToSerializers<T : Any>(
    val base: KClass<T>,
    val entries: List<TypeAndSerializer<T>>,
) : Set<KClass<out T>> {

    /** Builder for constructing a [PolymorphicChildrenToSerializers] instance. */
    class Builder<T : Any>(
        val base: KClass<T>,
    ) {
        @PublishedApi
        internal val entries = mutableListOf<TypeAndSerializer<T>>()

        @PublishedApi
        internal fun build() = PolymorphicChildrenToSerializers(base, entries.toList())

        /** Adds child type [X], resolving its [KSerializer] via reified lookup. */
        inline fun <reified X : T> add() {
            entries.add(X::class with serializer())
        }

        /** Merges the entries of [nested] into this builder. */
        fun addAll(nested: PolymorphicChildrenToSerializers<out T>) {
            entries.addAll(nested.entries)
        }

        @PublishedApi
        internal infix fun <X : Any> KClass<X>.with(serializer: KSerializer<X>) =
            TypeAndSerializer(this, serializer)
    }

    /** Pairs a child [type] with its [serializer]. */
    data class TypeAndSerializer<out T : Any>(
        val type: KClass<out T>,
        val serializer: KSerializer<out T>,
    )

    /** Lookup set derived from [entries], backing this class's [Set] implementation. */
    val typeSet: Set<KClass<out T>> = entries.map { it.type }.toSet()

    override val size: Int = typeSet.size

    override fun contains(element: KClass<out T>): Boolean {
        return typeSet.contains(element)
    }

    override fun containsAll(elements: Collection<KClass<out T>>): Boolean {
        return typeSet.containsAll(elements)
    }

    override fun isEmpty(): Boolean {
        return typeSet.isEmpty()
    }

    override fun iterator(): Iterator<KClass<out T>> {
        return typeSet.iterator()
    }

    override fun equals(other: Any?): Boolean = other is Set<*> && typeSet == other

    override fun hashCode(): Int = typeSet.hashCode()
}
