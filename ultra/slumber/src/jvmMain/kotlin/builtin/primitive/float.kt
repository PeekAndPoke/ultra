package io.peekandpoke.ultra.slumber.builtin.primitive

import io.peekandpoke.ultra.slumber.Awaker
import io.peekandpoke.ultra.slumber.Slumberer

/**
 * Awaker for [Float] values, lossless only: a [Float] as itself, a non-finite [Double] as the same Float (stored
 * data); any other input only when it becomes a finite Float holding it exactly, as binary value or as shortest
 * decimal text. A Double beyond the Float range (`1e39`) or one that would be rounded gives `null`.
 */
object FloatAwaker : Awaker {
    // Any? return: a Float input is returned as-is, not unboxed and boxed again.
    override fun awake(data: Any?, context: Awaker.Context): Any? = when (data) {
        is Float -> data
        else -> ExactNumbers.toFloat(data)
    }
}

/** Slumberer for [Float] values: a [Float] as itself, anything else `null` (no coercion). */
object FloatSlumberer : Slumberer {
    override fun slumber(data: Any?, context: Slumberer.Context): Float? = data as? Float
}
