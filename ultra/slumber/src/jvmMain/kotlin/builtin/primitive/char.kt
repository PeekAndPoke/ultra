package io.peekandpoke.ultra.slumber.builtin.primitive

import io.peekandpoke.ultra.slumber.Awaker
import io.peekandpoke.ultra.slumber.Slumberer

/**
 * Awaker for [Char] values, lossless only: a [Char] as itself and a String of exactly one character. A longer or
 * empty String and anything else give `null`.
 */
object CharAwaker : Awaker {
    override fun awake(data: Any?, context: Awaker.Context): Char? = when {
        data is Char -> data
        data is String && data.length == 1 -> data[0]
        else -> null
    }
}

/** Slumberer for [Char] values: a [Char] as itself, anything else `null` (no coercion). */
object CharSlumberer : Slumberer {
    override fun slumber(data: Any?, context: Slumberer.Context): Char? = data as? Char
}
