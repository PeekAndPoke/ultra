package io.peekandpoke.ultra.slumber.builtin.collections

import java.lang.reflect.Array as JavaArray

/**
 * A read-only view of any JVM array, object or primitive, boxing primitives on read; no copy (F9 C13).
 *
 * `is Array<*>` would miss `IntArray` and friends, because `int[]` is not an `Object[]`.
 */
internal fun arrayElements(array: Any): List<Any?> = object : AbstractList<Any?>() {
    override val size: Int = JavaArray.getLength(array)

    override fun get(index: Int): Any? = JavaArray.get(array, index)
}
