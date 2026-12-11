package io.peekandpoke.ultra.slumber.builtin.primitive

import io.peekandpoke.ultra.slumber.Awaker
import io.peekandpoke.ultra.slumber.Slumberer

/**
 * Awaker for [Int] values, lossless only: an integer within the [Int] range from a [Number] that holds it exactly
 * (`2.0` gives `2`) or from a String of ASCII digits with an optional sign (`"42"`). Fractions, out-of-range
 * values, NaN and any other text (`" 7 "`, `"1e3"`) give `null`.
 */
object IntAwaker : Awaker {
    // Any? return: an Int input is returned as-is, not unboxed and boxed again.
    override fun awake(data: Any?, context: Awaker.Context): Any? = when (data) {
        is Int -> data
        else -> ExactNumbers.toLongIn(data, Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong())?.toInt()
    }
}

/** Slumberer for [Int] values: an [Int] as itself, anything else `null` (no coercion). */
object IntSlumberer : Slumberer {
    override fun slumber(data: Any?, context: Slumberer.Context): Int? = data as? Int
}
