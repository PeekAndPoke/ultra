package io.peekandpoke.ultra.slumber.builtin.primitive

import io.peekandpoke.ultra.slumber.Awaker
import io.peekandpoke.ultra.slumber.Slumberer
import io.peekandpoke.ultra.slumber.refuseBigIntegers
import java.math.BigInteger

/**
 * Awaker for [String] values: a [String] as itself; a [Number], [Char] or [Boolean] as its `toString()`, which
 * keeps the value (Kotlin's formatting, e.g. `"1.0E21"`, not the source text); an integer beyond the Long range is
 * refused (decision 54). Anything else gives `null`.
 */
object StringAwaker : Awaker {
    override fun awake(data: Any?, context: Awaker.Context): String? = when (data) {
        is String -> data
        // An integer beyond the Long range is not read (decision 54).
        is BigInteger -> data.also { context.refuseBigIntegers(it) }.toString()
        is Number -> data.toString()
        is Char -> data.toString()
        is Boolean -> data.toString()
        else -> null
    }
}

/** Slumberer for [String] values: a [String] as itself, anything else `null` (no coercion). */
object StringSlumberer : Slumberer {
    override fun slumber(data: Any?, context: Slumberer.Context): String? = data as? String
}
