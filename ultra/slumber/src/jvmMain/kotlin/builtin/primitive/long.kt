package io.peekandpoke.ultra.slumber.builtin.primitive

import io.peekandpoke.ultra.slumber.Awaker
import io.peekandpoke.ultra.slumber.Slumberer

/**
 * Awaker for [Long] values, lossless only: an integer within the [Long] range from a [Number] that holds it exactly
 * (`2.0` gives `2`) or from a String of ASCII digits with an optional sign, parsed directly, never through
 * [Double]. Fractions, out-of-range values (2^63 included), NaN and any other text (`" 7 "`, `"1e3"`) give `null`.
 */
object LongAwaker : Awaker {
    // Any? return: a Long input is returned as-is, not unboxed and boxed again.
    override fun awake(data: Any?, context: Awaker.Context): Any? = when (data) {
        is Long -> data
        else -> ExactNumbers.toLong(data)
    }
}

/** Slumberer for [Long] values: a [Long] as itself, anything else `null` (no coercion). */
object LongSlumberer : Slumberer {
    override fun slumber(data: Any?, context: Slumberer.Context): Long? = data as? Long
}
