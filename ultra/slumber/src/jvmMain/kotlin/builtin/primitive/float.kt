package io.peekandpoke.ultra.slumber.builtin.primitive

import io.peekandpoke.ultra.slumber.Awaker
import io.peekandpoke.ultra.slumber.Slumberer

/**
 * Awaker for [Float] values: a [Float] as itself, a non-finite [Double] as the same Float (stored data); any other
 * [Number] or plain decimal text as the nearest Float (ULTRA-00340 decision 33); exactly `"NaN"`, `"Infinity"` and
 * `"-Infinity"` as the non-finite value (decision 59). Refused: a finite value beyond the Float range (`1e39`), a
 * non-zero value that would become 0 (`1e-50`), other text for a non-finite value and lenient text.
 */
object FloatAwaker : Awaker {
    // Any? return: a Float input is returned as-is, not unboxed and boxed again.
    override fun awake(data: Any?, context: Awaker.Context): Any? = when (data) {
        is Float -> data
        is String -> ExactNumbers.nonFiniteDoubles[data]?.toFloat() ?: ExactNumbers.toFloat(data)
        else -> ExactNumbers.toFloat(data)
    }
}

/** Slumberer for [Float] values: a [Float] as itself, anything else `null` (no coercion). */
object FloatSlumberer : Slumberer {
    override fun slumber(data: Any?, context: Slumberer.Context): Float? = data as? Float
}
