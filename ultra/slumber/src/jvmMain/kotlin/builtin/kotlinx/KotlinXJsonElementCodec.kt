package io.peekandpoke.ultra.slumber.builtin.kotlinx

import io.peekandpoke.ultra.slumber.Awaker
import io.peekandpoke.ultra.slumber.Slumberer
import kotlinx.serialization.json.JsonElement
import kotlin.reflect.KClass

/**
 * Codec for KotlinX [JsonElement] types. Converts between raw data (Maps/Lists/primitives) and [JsonElement].
 *
 * A null awakes to null; a non-null declared type reads it as `JsonNull` through [NullAsJsonNullAwaker].
 */
object KotlinXJsonElementCodec : Awaker, Slumberer {

    /** Returns true if [cls] is a [JsonElement] subtype. */
    fun appliesTo(cls: KClass<*>): Boolean {
        return JsonElement::class.java.isAssignableFrom(cls.java)
    }

    override fun awake(data: Any?, context: Awaker.Context): Any? {
        return data?.let { context.jsonElementOrNull(it) }
    }

    override fun slumber(data: Any?, context: Slumberer.Context): Any? {
        if (data !is JsonElement) {
            return null
        }

        return context.unwrapOrReject(data)
    }
}
