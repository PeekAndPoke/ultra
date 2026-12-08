package io.peekandpoke.ultra.slumber.builtin.primitive

import io.peekandpoke.ultra.slumber.Awaker
import io.peekandpoke.ultra.slumber.Slumberer

/**
 * Awaker for [Double] values, lossless only: a [Double] or [Float] as itself (a stored NaN or Infinity included);
 * any other [Number] (unknown types through their `toString()`) or a plain decimal String only when the result is
 * finite and equals the value exactly or as its shortest decimal (`1152921504606847000` gives 2^60). `"NaN"`,
 * `"Infinity"`, `"1e999"`, hex and suffixed text give `null`.
 */
object DoubleAwaker : Awaker {
    // Any? return: a Double input is returned as-is, not unboxed and boxed again.
    override fun awake(data: Any?, context: Awaker.Context): Any? = when (data) {
        is Double -> data
        else -> ExactNumbers.toDouble(data)
    }
}

/** Slumberer for [Double] values: a [Double] as itself, anything else `null` (no coercion). */
object DoubleSlumberer : Slumberer {
    override fun slumber(data: Any?, context: Slumberer.Context): Double? = data as? Double
}
