package io.peekandpoke.ultra.slumber.builtin.primitive

import io.peekandpoke.ultra.slumber.Awaker
import io.peekandpoke.ultra.slumber.Slumberer

/**
 * Awaker for [Double] values, lossless only: a [Double] or [Float] as itself (a stored NaN or Infinity included);
 * any other [Number] or a plain decimal String only when the result is finite and holds the value exactly.
 * `"NaN"`, `"Infinity"`, `"1e999"`, hex and suffixed text give `null`.
 */
object DoubleAwaker : Awaker {
    override fun awake(data: Any?, context: Awaker.Context): Double? = ExactNumbers.toDouble(data)
}

/** Slumberer for [Double] values: a [Double] as itself, anything else `null` (no coercion). */
object DoubleSlumberer : Slumberer {
    override fun slumber(data: Any?, context: Slumberer.Context): Double? = data as? Double
}
