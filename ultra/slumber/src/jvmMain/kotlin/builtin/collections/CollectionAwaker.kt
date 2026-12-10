package io.peekandpoke.ultra.slumber.builtin.collections

import io.peekandpoke.ultra.slumber.Awaker
import io.peekandpoke.ultra.slumber.kindOf
import java.util.TreeSet
import kotlin.reflect.KClass
import kotlin.reflect.KType
import kotlin.reflect.full.starProjectedType
import kotlin.reflect.full.withNullability
import kotlin.reflect.typeOf
import java.lang.reflect.Array as JavaArray

/**
 * Deserializes arrays and iterables into typed List, Set or array values.
 *
 * Each element is awoken with the collection's element type; a star projection reads as `Any?` (F1). An element
 * that the target cannot hold (a null in a primitive array, a non-Comparable in a sorted set) is an
 * `AwakerException` at its index.
 */
class CollectionAwaker private constructor(
    private val innerType: KType,
    private val target: String,
    private val create: (size: Int) -> Sink,
) : Awaker {

    /** Receives the awoken elements of one awake call, in order. */
    internal interface Sink {
        /** Stores [value] at [idx]. */
        fun put(idx: Int, value: Any?)

        /** The finished value. */
        fun result(): Any
    }

    private class CollectionSink(private val out: MutableCollection<Any?>) : Sink {
        override fun put(idx: Int, value: Any?) {
            out.add(value)
        }

        override fun result(): Any = out
    }

    private class ArraySink(private val out: Any) : Sink {
        override fun put(idx: Int, value: Any?) = JavaArray.set(out, idx, value)

        override fun result(): Any = out
    }

    companion object {

        private val anyNullable = typeOf<Any?>()

        /**
         * Element types of Kotlin's primitive array classes.
         *
         * These carry NO type argument (`IntArray` is not `Array<Int>`), so the element type cannot be
         * read off the [KType] and has to be looked up.
         */
        private val primitiveArrayElements: Map<KClass<*>, KType> = mapOf(
            BooleanArray::class to typeOf<Boolean>(),
            ByteArray::class to typeOf<Byte>(),
            CharArray::class to typeOf<Char>(),
            DoubleArray::class to typeOf<Double>(),
            FloatArray::class to typeOf<Float>(),
            IntArray::class to typeOf<Int>(),
            LongArray::class to typeOf<Long>(),
            ShortArray::class to typeOf<Short>(),
        )

        /** The first type argument; a star projection is `Any?`. */
        private fun elementType(type: KType): KType = type.arguments.getOrNull(0)?.type ?: anyNullable

        /** True for a declared type an [ArrayList] satisfies: `Iterable`, `Collection`, `List`, `ArrayList` (C3). */
        fun appliesToList(cls: KClass<*>): Boolean =
            Iterable::class.java.isAssignableFrom(cls.java) && cls.java.isAssignableFrom(ArrayList::class.java)

        /** True for a declared set type that a [LinkedHashSet] or a [TreeSet] satisfies (C3). */
        fun appliesToSet(cls: KClass<*>): Boolean = Set::class.java.isAssignableFrom(cls.java) &&
                (cls.java.isAssignableFrom(LinkedHashSet::class.java) || cls.java.isAssignableFrom(TreeSet::class.java))

        /** Creates a [CollectionAwaker] that produces an [ArrayList]. */
        fun forList(type: KType) = CollectionAwaker(elementType(type), "list") { size ->
            CollectionSink(ArrayList(size))
        }

        /** Creates a [CollectionAwaker] that produces a [LinkedHashSet], or a [TreeSet] for a sorted set type. */
        fun forSet(type: KType): CollectionAwaker {
            val cls = (type.classifier as? KClass<*>)?.java
            val sorted = cls != null && !cls.isAssignableFrom(LinkedHashSet::class.java) &&
                    cls.isAssignableFrom(TreeSet::class.java)

            return when (sorted) {
                true -> CollectionAwaker(elementType(type), "sorted set") { CollectionSink(TreeSet()) }
                false -> CollectionAwaker(elementType(type), "set") { size -> CollectionSink(LinkedHashSet(size * 2)) }
            }
        }

        /**
         * Creates a [CollectionAwaker] that produces a correctly typed array.
         *
         * A primitive array (`IntArray`) has the PRIMITIVE component type. `Array<T>` is boxed (`Array<Int>` is
         * `Integer[]`); when the type argument is less specific than the array class (the `KClass` overload gives
         * `Array<String>` as `Array<Any?>`), the array class's component type wins (F6).
         */
        fun forArray(type: KType): CollectionAwaker {
            val cls = type.classifier as KClass<*>
            val component: Class<*> = cls.java.componentType

            primitiveArrayElements[cls]?.let { element ->
                return array(element, component)
            }

            val arg = type.arguments.getOrNull(0)?.type
            val argClass = (arg?.classifier as? KClass<*>)?.javaObjectType

            return when {
                arg != null && argClass != null && component.isAssignableFrom(argClass) -> array(arg, argClass)
                else -> array(component.kotlin.starProjectedType.withNullability(true), component)
            }
        }

        private fun array(element: KType, component: Class<*>) =
            CollectionAwaker(element, "${component.simpleName} array") { size ->
                ArraySink(JavaArray.newInstance(component, size))
            }

        /** True when [cls] is any array class, primitive or object. */
        fun isArrayClass(cls: KClass<*>): Boolean = cls.java.isArray
    }

    /**
     * Accepts an [Iterable] or any array shape as input; anything else awakes to `null`, which the engine turns
     * into an error.
     */
    override fun awake(data: Any?, context: Awaker.Context): Any? {
        val items: Collection<*> = when {
            data == null -> return null
            data is Collection<*> -> data
            // Read once: Codec awakes the input a single time, so a one-shot Iterable is safe (P1C-6).
            data is Iterable<*> -> data.toList()
            data::class.java.isArray -> arrayElements(data)
            else -> return null
        }

        // Resolved once per call, not per element (P4A-9).
        val awaker = context.codec.getAwaker(innerType)
        val sink = create(items.size)

        items.forEachIndexed { idx, item ->
            val at = context.stepIntoIndex(idx)
            val value = context.codec.awake(awaker, innerType, item, at)

            try {
                sink.put(idx, value)
            } catch (e: ClassCastException) {
                at.reject(input = item, expectedType = innerType, reason = unstorable(value), cause = e)
            } catch (e: IllegalArgumentException) {
                at.reject(input = item, expectedType = innerType, reason = unstorable(value), cause = e)
            } catch (e: NullPointerException) {
                at.reject(input = item, expectedType = innerType, reason = unstorable(value), cause = e)
            }
        }

        return sink.result()
    }

    private fun unstorable(value: Any?) = "${kindOf(value)} cannot be stored in a $target"
}
