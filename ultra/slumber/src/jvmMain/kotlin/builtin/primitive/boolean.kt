package io.peekandpoke.ultra.slumber.builtin.primitive

import io.peekandpoke.ultra.slumber.Awaker
import io.peekandpoke.ultra.slumber.Slumberer

/**
 * Awaker for [Boolean] values, lossless only: a [Boolean] as itself and the exact strings `"true"` and `"false"`.
 * Numbers and any other text give `null`.
 */
object BooleanAwaker : Awaker {
    override fun awake(data: Any?, context: Awaker.Context): Boolean? = when (data) {
        is Boolean -> data
        "true" -> true
        "false" -> false
        else -> null
    }
}

/** Slumberer for [Boolean] values: a [Boolean] as itself, anything else `null` (no coercion). */
object BooleanSlumberer : Slumberer {
    override fun slumber(data: Any?, context: Slumberer.Context): Boolean? = data as? Boolean
}
