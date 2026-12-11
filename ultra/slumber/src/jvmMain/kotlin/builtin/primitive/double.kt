package io.peekandpoke.ultra.slumber.builtin.primitive

import io.peekandpoke.ultra.slumber.Awaker
import io.peekandpoke.ultra.slumber.Slumberer

/**
 * Awaker for [Double] values: a [Double] or [Float] as itself (a stored NaN or Infinity included); any other [Number]
 * (unknown types through their `toString()`) or plain decimal text as the nearest Double, as kotlinx does
 * (ULTRA-00340 decision 33); exactly `"NaN"`, `"Infinity"` and `"-Infinity"` as the non-finite value, the text
 * ArangoDB's driver stores (decision 59). Refused: other text for them, overflow (`"1e999"`), a non-zero value that
 * would become 0 (`"1e-400"`), hex, suffixed or padded text.
 */
object DoubleAwaker : Awaker {
    // Any? return: a Double input is returned as-is, not unboxed and boxed again.
    override fun awake(data: Any?, context: Awaker.Context): Any? = when (data) {
        is Double -> data
        is String -> ExactNumbers.nonFiniteDoubles[data] ?: ExactNumbers.toDouble(data)
        else -> ExactNumbers.toDouble(data)
    }
}

/** Slumberer for [Double] values: a [Double] as itself, anything else `null` (no coercion). */
object DoubleSlumberer : Slumberer {
    override fun slumber(data: Any?, context: Slumberer.Context): Double? = data as? Double
}
