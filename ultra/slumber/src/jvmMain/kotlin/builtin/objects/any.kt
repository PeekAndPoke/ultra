package io.peekandpoke.ultra.slumber.builtin.objects

import io.peekandpoke.ultra.slumber.Awaker
import io.peekandpoke.ultra.slumber.Slumberer
import kotlin.reflect.KClass
import kotlin.reflect.KType

/**
 * Awaker for [Any] types. Returns the raw data as-is, with no copy — an awoken `Any` field aliases
 * the input document, so mutating one mutates the other.
 */
object AnyAwaker : Awaker {
    override fun awake(data: Any?, context: Awaker.Context) = data
}

/**
 * Fallback awaker for an interface or an abstract non-sealed class (not a collection or map) that no
 * module handles, e.g. the bound `Comparable<*>` of a star-projected `T : Comparable<T>`. Reads the raw
 * data as [AnyAwaker] does and accepts it only when it is an instance of [cls]; otherwise `null`, which
 * a non-null type turns into an `AwakerException`.
 *
 * ULTRA-00383 R1-1, a coordinator decision to be confirmed by the maintainer.
 */
class InstanceOfAwaker(private val cls: KClass<*>) : Awaker {

    companion object {
        /** An [InstanceOfAwaker] for [type] when its classifier is an interface or abstract non-sealed class. */
        fun forType(type: KType): InstanceOfAwaker? {
            val cls = type.classifier as? KClass<*> ?: return null
            // Collections and maps are left out: their elements need awaking, a raw pass-through would
            // hand back unconverted elements.
            val container = Iterable::class.java.isAssignableFrom(cls.java) ||
                    Map::class.java.isAssignableFrom(cls.java)
            val applies = !container && (cls.java.isInterface || (cls.isAbstract && !cls.isSealed))

            return if (applies) InstanceOfAwaker(cls) else null
        }
    }

    override fun awake(data: Any?, context: Awaker.Context): Any? = data?.takeIf { cls.isInstance(it) }
}

/** Slumberer for [Any] types. Re-dispatches through the codec on the value's runtime class. */
object AnySlumberer : Slumberer {
    // TODO(scan): a bare `Any()` value has `Any::class` as its runtime class, which resolves straight
    //   back to this slumberer — infinite recursion, i.e. a StackOverflowError.
    override fun slumber(data: Any?, context: Slumberer.Context) = context.slumber(data)
}
