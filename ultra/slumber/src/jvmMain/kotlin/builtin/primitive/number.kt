package io.peekandpoke.ultra.slumber.builtin.primitive

import io.peekandpoke.ultra.slumber.Awaker
import io.peekandpoke.ultra.slumber.Slumberer

/**
 * Awaker for [Number] values: a [Number] as itself (its subtype, `BigDecimal` included), an integer beyond the Long
 * range as the nearest Double (decision 55); a String of ASCII digits as a [Long], beyond the Long range as the
 * nearest Double; plain decimal text as the nearest [Double] by the rule of [DoubleAwaker]. Anything else, `"NaN"`
 * included, gives `null`.
 */
object NumberAwaker : Awaker {
    override fun awake(data: Any?, context: Awaker.Context): Number? = ExactNumbers.toNumber(data)
}

/** Slumberer for [Number] values: a [Number] as itself, anything else `null` (no coercion). */
object NumberSlumberer : Slumberer {
    override fun slumber(data: Any?, context: Slumberer.Context): Number? = data as? Number
}
