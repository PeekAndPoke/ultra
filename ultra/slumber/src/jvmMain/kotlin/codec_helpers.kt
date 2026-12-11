package io.peekandpoke.ultra.slumber

import io.peekandpoke.ultra.reflection.TypeRef
import io.peekandpoke.ultra.reflection.kType
import io.peekandpoke.ultra.slumber.Codec.Companion.approximatedType
import kotlin.reflect.KClass
import kotlin.reflect.KType

/** Returns the [Awaker] for the type represented by [type]. */
fun <T> Codec.getAwaker(type: TypeRef<T>): Awaker {
    return getAwaker(type.type)
}

/** Returns the [Awaker] for the reified type [T]. */
inline fun <reified T> Codec.getAwaker(): Awaker {
    return getAwaker(kType<T>().type)
}

/**
 * [value] checked against the class of [type]: a value of another class (a module that returned the wrong thing) is a
 * [ClassCastException]. Every typed `awake` overload checks alike (`KClass`, `TypeRef`, reified, and the nested
 * `Awaker.Context.awake(KClass)`); the `KType` overloads return what the awaker made (B11). Type arguments are erased
 * and not checked.
 */
@PublishedApi
internal fun checkedAwoken(type: KType, value: Any?): Any? {
    val cls = type.classifier as? KClass<*> ?: return value

    return cls.javaObjectType.cast(value)
}

/**
 * Deserializes [data] into an instance of [cls].
 *
 * Type arguments are approximated (`Box<T>` is awoken as `Box<Any?>`); prefer the [TypeRef] or reified
 * overload for generic classes. The result is checked against [cls] (see [checkedAwoken]).
 */
fun <T : Any> Codec.awake(cls: KClass<T>, data: Any?): T? {
    val type = cls.approximatedType()

    @Suppress("UNCHECKED_CAST")
    return checkedAwoken(type, awake(type, data)) as T?
}

/** Deserializes [data] into an instance of the type represented by [type], checked as [checkedAwoken] says. */
fun <T> Codec.awake(type: TypeRef<T>, data: Any?): T? {
    @Suppress("UNCHECKED_CAST")
    return checkedAwoken(type.type, awake(type.type, data)) as T?
}

/** Deserializes [data] into an instance of the reified type [T], checked as [checkedAwoken] says. */
inline fun <reified T> Codec.awake(data: Any?): T? {
    val type = kType<T>().type

    return checkedAwoken(type, awake(type, data)) as T?
}

/** Returns the [Slumberer] for the type represented by [type]. */
fun <T> Codec.getSlumberer(type: TypeRef<T>): Slumberer {
    return getSlumberer(type.type)
}

/** Returns the [Slumberer] for the reified type [T]. */
inline fun <reified T> Codec.getSlumberer(): Slumberer {
    return getSlumberer(kType<T>().type)
}

/** Serializes [data], inferring the type from the runtime class (`Nothing` when null). */
fun Codec.slumber(data: Any?): Any? {
    val cls = when {
        data != null -> data::class
        else -> Nothing::class
    }

    return slumber(cls, data)
}

/**
 * Serializes [data] as the given [targetType]; the result is raw data (a Map, a List or a scalar), not a [targetType]
 * (B3).
 */
fun Codec.slumber(targetType: KClass<*>, data: Any?): Any? {
    return slumber(targetType.approximatedType(), data)
}
