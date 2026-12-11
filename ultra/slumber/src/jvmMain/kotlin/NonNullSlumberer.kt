package io.peekandpoke.ultra.slumber

import kotlin.reflect.KType

/**
 * Wraps a [Slumberer] to enforce non-null results, throwing [SlumbererException] when the inner
 * slumberer returns null. Applied by [SlumberModule] to every non-nullable declared type.
 *
 * [inner] is the wrapped slumberer, [type] the declared type (D14).
 */
class NonNullSlumberer(val inner: Slumberer, val type: KType? = null) : Slumberer {

    override fun slumber(data: Any?, context: Slumberer.Context): Any {
        return inner.slumber(data, context)
            ?: context.reject(input = data, reason = defaultReason(data, type))
    }
}
