package io.peekandpoke.ultra.slumber.builtin.primitive

import io.peekandpoke.ultra.slumber.Awaker
import io.peekandpoke.ultra.slumber.Slumberer

/**
 * Awaker for [Short] values, lossless only: an integer within the [Short] range from a [Number] that holds it exactly
 * (`2.0` gives `2`) or from a String of decimal digits with an optional sign (`"42"`). Fractions, out-of-range
 * values, NaN and any other text (`" 7 "`, `"1e3"`) give `null`.
 */
object ShortAwaker : Awaker {
    override fun awake(data: Any?, context: Awaker.Context): Short? =
        ExactNumbers.toLongIn(data, Short.MIN_VALUE.toLong(), Short.MAX_VALUE.toLong())?.toShort()
}

/** Slumberer for [Short] values: a [Short] as itself, anything else `null` (no coercion). */
object ShortSlumberer : Slumberer {
    override fun slumber(data: Any?, context: Slumberer.Context): Short? = data as? Short
}
