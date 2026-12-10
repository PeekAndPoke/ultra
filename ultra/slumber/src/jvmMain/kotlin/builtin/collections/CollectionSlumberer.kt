package io.peekandpoke.ultra.slumber.builtin.collections

import io.peekandpoke.ultra.slumber.Slumberer

/** Serializes Iterables and arrays into a list of recursively slumbered elements. */
object CollectionSlumberer : Slumberer {

    /** Anything that is neither an [Iterable] nor an array slumbers to `null`. */
    override fun slumber(data: Any?, context: Slumberer.Context): Any? = when {

        data == null -> null

        // Read once: Codec slumbers a value a single time, so a one-shot Iterable is safe.
        data is Iterable<*> -> map(data, context)

        // Covers Array<T> AND the eight primitive arrays.
        data::class.java.isArray -> map(arrayElements(data), context)

        else -> null
    }

    /** Slumbers every element under its index as the path step. */
    private fun map(data: Iterable<*>, context: Slumberer.Context): List<Any?> {
        val out = ArrayList<Any?>((data as? Collection<*>)?.size ?: 10)

        data.forEachIndexed { idx, it -> out.add(context.stepIntoIndex(idx).slumber(it)) }

        return out
    }
}
