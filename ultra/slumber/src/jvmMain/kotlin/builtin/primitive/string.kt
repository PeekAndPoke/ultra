package io.peekandpoke.ultra.slumber.builtin.primitive

import io.peekandpoke.ultra.slumber.Awaker
import io.peekandpoke.ultra.slumber.Slumberer

/**
 * Awaker for [String] values: a [String] as itself; a [Number], [Char] or [Boolean] as its `toString()`, which
 * keeps the value (Kotlin's formatting, e.g. `"1.0E21"`, not the source text). Anything else gives `null`.
 */
object StringAwaker : Awaker {
    override fun awake(data: Any?, context: Awaker.Context): String? = when (data) {
        is String -> data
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
