package io.peekandpoke.ultra.slumber

import kotlin.reflect.KType

/**
 * Wraps an [Awaker] to enforce non-null results, throwing [AwakerException] when the inner awaker
 * returns null. Applied by [SlumberModule] to every non-nullable declared type.
 *
 * [inner] is the wrapped awaker, [type] the declared type (D14).
 *
 * The exception names the path and, when [type] is given, the expected type: `Cannot read root.a: expected Int,
 * got String`.
 */
class NonNullAwaker(val inner: Awaker, val type: KType? = null) : Awaker {

    override fun awake(data: Any?, context: Awaker.Context): Any {
        return inner.awake(data, context)
            ?: context.reject(input = data, expectedType = type)
    }
}
