package io.peekandpoke.ultra.slumber.builtin.objects

import io.peekandpoke.ultra.slumber.Awaker
import io.peekandpoke.ultra.slumber.Slumberer
import kotlin.reflect.KClass
import kotlin.reflect.KType

/**
 * Codec for enum types. Serializes to the enum constant's [name][Enum.name] and deserializes by an
 * exact, case-sensitive name lookup.
 *
 * Neither `SerialName` nor `AdditionalSerialName` is honoured here — those only drive polymorphic
 * type discrimination. An unknown name, or any non-`String` input, awakes to `null`, which the engine turns
 * into an `AwakerException`, also for a nullable declared type (ULTRA-00340 decision 1).
 *
 * Constructing one for a type that is not an enum class is an [IllegalArgumentException] (D13).
 */
// TODO(scan): BuiltInModule selects this via `cls.java.isEnum`, which is false for the anonymous
//   subclass of an enum constant that has a class body — so slumbering such a constant by its runtime
//   class finds no slumberer at all.
class EnumCodec(type: KType) : Awaker, Slumberer {

    private val cls: KClass<*> = requireNotNull(type.classifier as? KClass<*>) { "$type is not a class" }

    /** Lookup for enum values by string */
    private val lookUp: Map<String, Enum<*>> = requireNotNull(cls.java.enumConstants) { "$type is not an enum" }
        .associate { (it as Enum<*>).let { e -> e.name to e } }

    override fun awake(data: Any?, context: Awaker.Context): Any? {

        if (data !is String) {
            return null
        }

        return lookUp[data]
    }

    override fun slumber(data: Any?, context: Slumberer.Context): Any? {
        return when (data) {
            is Enum<*> -> data.name
            else -> null
        }
    }
}
