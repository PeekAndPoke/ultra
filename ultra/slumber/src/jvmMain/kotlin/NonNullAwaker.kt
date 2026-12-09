package io.peekandpoke.ultra.slumber

import kotlin.reflect.KType

/**
 * Wraps an [Awaker] to enforce non-null results, throwing [AwakerException] when the inner awaker
 * returns null. Applied by [SlumberModule] to every non-nullable declared type.
 *
 * The exception names the path and, when [type] is given, the expected type: `Cannot read root.a: expected Int,
 * got String`.
 */
// TODO(scan): `open` but with a private `inner` and no subclass anywhere, so the wrapped awaker
//   cannot be recovered - ultra/codegen works around it by asking for the nullable type instead.
open class NonNullAwaker(private val inner: Awaker, private val type: KType? = null) : Awaker {

    override fun awake(data: Any?, context: Awaker.Context): Any {
        return inner.awake(data, context)
            ?: context.reject(input = data, expectedType = type)
    }
}
