package io.peekandpoke.ultra.slumber.builtin.objects

import io.peekandpoke.ultra.slumber.Awaker
import io.peekandpoke.ultra.slumber.AwakerException
import io.peekandpoke.ultra.slumber.Slumberer
import io.peekandpoke.ultra.slumber.SlumbererException
import io.peekandpoke.ultra.slumber.depthReason
import io.peekandpoke.ultra.slumber.fitsDepth
import io.peekandpoke.ultra.slumber.kindOf
import io.peekandpoke.ultra.slumber.refuseBigInteger
import io.peekandpoke.ultra.slumber.refuseBigIntegers
import java.math.BigDecimal
import java.math.BigInteger
import kotlin.reflect.KClass
import kotlin.reflect.KType

/**
 * Awaker for [Any] types. Returns the raw data as-is, with no copy — an awoken `Any` field aliases
 * the input document, so mutating one mutates the other.
 *
 * The raw data is walked once for its nesting: maps, collections and arrays deeper than the context's depth
 * budget are refused with a non-recoverable [AwakerException], as everywhere else (ULTRA-00340 decision 4), and so
 * is an integer beyond the Long range, at its own path (decision 54).
 */
object AnyAwaker : Awaker {
    override fun awake(data: Any?, context: Awaker.Context): Any? {
        if (!fitsDepth(data, context.maxDepth - context.depth)) {
            context.reject(
                input = data,
                expectedType = null,
                reason = depthReason(context.maxDepth),
                recoverable = false,
            )
        }

        context.refuseBigIntegers(data)

        return data
    }
}

/**
 * Fallback awaker for an interface or abstract class that a raw scalar class (String, Boolean, the boxed
 * numbers, BigInteger, BigDecimal) implements and that no module handles: in practice `Comparable`,
 * `CharSequence` and `Constable` (`ConstantDesc` is sealed, the polymorphic branch takes it), e.g. the
 * bound `Comparable<*>` of a star-projected `T : Comparable<T>`. Any other type without a codec gets a
 * [NoCodecAwaker].
 *
 * Reads the raw data as [AnyAwaker] does, so a stored scalar comes back as is. A present value that is
 * not an instance of [cls] is refused with a non-recoverable [AwakerException], so neither a nullable
 * slot nor a default swallows it. Type arguments are not checked.
 *
 * ULTRA-00340 decision 49, narrowed after ULTRA-00383 round 2.
 */
internal class InstanceOfAwaker(private val cls: KClass<*>) : Awaker {

    companion object {
        /** The raw scalar classes a stored document can hold. */
        private val rawScalars: List<Class<*>> = listOf(
            String::class.javaObjectType,
            Boolean::class.javaObjectType,
            Int::class.javaObjectType,
            Long::class.javaObjectType,
            Double::class.javaObjectType,
            Float::class.javaObjectType,
            Short::class.javaObjectType,
            Byte::class.javaObjectType,
            BigInteger::class.java,
            BigDecimal::class.java,
        )

        /** An [InstanceOfAwaker] for [type] when its classifier is an abstract supertype of a raw scalar. */
        fun forType(type: KType): InstanceOfAwaker? {
            val cls = type.classifier as? KClass<*> ?: return null
            val abstract = cls.java.isInterface || cls.isAbstract
            val ofScalar = rawScalars.any { cls.java.isAssignableFrom(it) }

            return if (abstract && ofScalar) InstanceOfAwaker(cls) else null
        }
    }

    override fun awake(data: Any?, context: Awaker.Context): Any? {
        // A free-form scalar target: an integer beyond the Long range is not read (decision 54).
        context.refuseBigInteger(data)

        if (data == null || cls.isInstance(data)) return data

        context.reject(
            input = data,
            expectedType = null,
            reason = "expected a ${cls.simpleName}, got ${kindOf(data)}",
            recoverable = false,
        )
    }
}

/**
 * Fallback awaker for a type that no module handles and [InstanceOfAwaker] does not cover: a null reads
 * as null, a present value throws "no known way to awake" (ULTRA-00340 decision 49, "Null reads, present
 * loud").
 *
 * The throw is an [IllegalStateException], the error resolution raised before: the default of an
 * optional parameter does not catch it, so a present value is never swallowed.
 */
internal class NoCodecAwaker(private val type: KType) : Awaker {
    override fun awake(data: Any?, context: Awaker.Context): Any? {
        if (data == null) return null

        error("There is no known way to awake the type '$type'")
    }
}

/**
 * Slumberer for [Any] types. Re-dispatches through the codec on the value's runtime class; a bare `Any()` has no
 * written form and is a [SlumbererException] (C7; was an endless re-dispatch).
 */
object AnySlumberer : Slumberer {
    override fun slumber(data: Any?, context: Slumberer.Context): Any? = when {
        data != null && data::class == Any::class ->
            context.reject(input = data, reason = "a bare Any has no written form")
        else -> context.slumber(data)
    }
}
