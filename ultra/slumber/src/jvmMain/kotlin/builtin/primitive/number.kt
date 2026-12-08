package io.peekandpoke.ultra.slumber.builtin.primitive

import io.peekandpoke.ultra.slumber.Awaker
import io.peekandpoke.ultra.slumber.Slumberer

/**
 * Awaker for [Number] values, keeping the exact value: a [Number] as itself (its subtype, `BigInteger` and
 * `BigDecimal` included); a String of digits as a [Long], or a `BigInteger` beyond the Long range; a plain decimal
 * String as a finite [Double] by the rule of [DoubleAwaker]. Anything else, `"NaN"` included, gives `null`.
 */
object NumberAwaker : Awaker {
    override fun awake(data: Any?, context: Awaker.Context): Number? = ExactNumbers.toNumber(data)
}

/** Slumberer for [Number] values: a [Number] as itself, anything else `null` (no coercion). */
object NumberSlumberer : Slumberer {
    override fun slumber(data: Any?, context: Slumberer.Context): Number? = data as? Number
}
