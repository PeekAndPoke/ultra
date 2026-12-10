package io.peekandpoke.ultra.slumber.builtin.objects

import io.peekandpoke.ultra.reflection.ReifiedKType
import io.peekandpoke.ultra.slumber.Awaker
import io.peekandpoke.ultra.slumber.callConstructor
import kotlin.reflect.KType
import kotlin.reflect.jvm.isAccessible
import kotlin.reflect.jvm.javaConstructor

/**
 * Deserializes a scalar into a Kotlin `@JvmInline value class`: awakes the raw value to the value
 * class's single underlying type (via the INNER codec), then calls the primary constructor.
 *
 * Matches kotlinx.serialization's default: construct via the ctor with NO transform. Slumber has no
 * "construct via a factory" concept and does not need one — values are stored CANONICAL (normalized at
 * the write boundary, e.g. `Email.of(...)`), so what comes back is always already valid.
 *
 * SECURITY / INVARIANTS: validation or normalization that lives only in a FACTORY (`of(...)`) is
 * BYPASSED here — the ctor is called directly. An `init { require(...) }` block DOES run (it is part of
 * the ctor), and its failure is an `AwakerException` at this path. So put any invariant that must survive
 * deserialization of untrusted input in `init {}`, or normalize/validate at the deserialization boundary — do NOT
 * rely on an `of()` factory alone.
 */
interface ValueClassAwaker : Awaker {

    companion object {
        /** Creates a [ValueClassAwaker] for the given value-class [type]. */
        operator fun invoke(type: KType): ValueClassAwaker = Default(type)
    }

    private class Default(type: KType) : ValueClassAwaker {
        private val reified = ReifiedKType(type)

        /** Always present for a value class: [ReifiedKType.ctorParams2Types] has its single parameter. */
        private val ctor = requireNotNull(reified.ctor) { "${reified.type} has no primary constructor" }

        /** A value class has exactly one ctor parameter: the underlying value. */
        private val param = reified.ctorParams2Types.first().first

        /** The reified type of that parameter, so a generic value class resolves its argument. */
        private val innerType = reified.ctorParams2Types.first().second

        init {
            // Value classes usually have a synthetic/private constructor: make it callable.
            ctor.isAccessible = true
            ctor.javaConstructor?.isAccessible = true
        }

        override fun awake(data: Any?, context: Awaker.Context): Any? {
            // A null is null for a nullable use site (`val x: N?`, D2), and for a non-null underlying, which a
            // value class cannot hold. Only a non-null use site of a nullable underlying constructs `N(null)`,
            // which is how `N(null)` slumbers.
            if (data == null && (reified.type.isMarkedNullable || !innerType.isMarkedNullable)) {
                return null
            }

            // Awake the raw scalar to the underlying type; a present value never comes back null (the engine).
            val inner = context.awake(innerType, data)

            return context.callConstructor(ctor, mapOf(param to inner), data, reified.type)
        }
    }
}
