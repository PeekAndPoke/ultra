package io.peekandpoke.ultra.slumber.builtin.collections

import io.peekandpoke.ultra.slumber.Slumberer
import java.lang.reflect.Array as JavaArray

/** Serializes Iterables and arrays into a list of recursively slumbered elements. */
object CollectionSlumberer : Slumberer {

    /** Anything that is neither an [Iterable] nor an array slumbers to `null`. */
    override fun slumber(data: Any?, context: Slumberer.Context): Any? = when {

        data == null -> null

        // Read once: Codec slumbers a value a single time, so a one-shot Iterable is safe.
        data is Iterable<*> -> map(data, context)

        // Covers Array<T> AND the eight primitive arrays. A plain `data is Array<*>` check would miss
        // IntArray and friends, because `int[]` is not an `Object[]`.
        data::class.java.isArray -> map(data.readArrayElements(), context)

        else -> null
    }

    /** Slumbers every element under its index as the path step. */
    private fun map(data: Iterable<*>, context: Slumberer.Context) = data.mapIndexed { idx, it ->
        context.stepIntoIndex(idx).slumber(it)
    }

    /** Reads any array — object or primitive — element by element, boxing primitives on the way out. */
    private fun Any.readArrayElements(): List<Any?> {
        val size = JavaArray.getLength(this)

        return (0 until size).map { JavaArray.get(this, it) }
    }
}
