package io.peekandpoke.ultra.slumber.builtin.primitive

import io.peekandpoke.ultra.slumber.Awaker
import io.peekandpoke.ultra.slumber.Slumberer

/**
 * Awaker for [Byte] values, lossless only: an integer within the [Byte] range from a [Number] that holds it exactly
 * (`2.0` gives `2`) or from a String of ASCII digits with an optional sign (`"42"`). Fractions, out-of-range
 * values, NaN and any other text (`" 7 "`, `"1e3"`) give `null`.
 */
object ByteAwaker : Awaker {
    // Any? return: a Byte input is returned as-is, not unboxed and boxed again.
    override fun awake(data: Any?, context: Awaker.Context): Any? = when (data) {
        is Byte -> data
        else -> ExactNumbers.toLongIn(data, Byte.MIN_VALUE.toLong(), Byte.MAX_VALUE.toLong())?.toByte()
    }
}

/** Slumberer for [Byte] values: a [Byte] as itself, anything else `null` (no coercion). */
object ByteSlumberer : Slumberer {
    override fun slumber(data: Any?, context: Slumberer.Context): Byte? = data as? Byte
}
