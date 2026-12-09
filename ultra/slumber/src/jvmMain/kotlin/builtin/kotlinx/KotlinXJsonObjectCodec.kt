package io.peekandpoke.ultra.slumber.builtin.kotlinx

import io.peekandpoke.ultra.slumber.Awaker
import io.peekandpoke.ultra.slumber.Slumberer
import kotlinx.serialization.json.JsonObject
import kotlin.reflect.KClass

/** Codec for KotlinX [JsonObject]. Awakes a [Map] into a [JsonObject]; slumbers back to a [Map]. */
object KotlinXJsonObjectCodec : Awaker, Slumberer {

    /** Returns true if [cls] is [JsonObject]. */
    fun appliesTo(cls: KClass<*>): Boolean {
        return JsonObject::class.java.isAssignableFrom(cls.java)
    }

    override fun awake(data: Any?, context: Awaker.Context): Any? {
        return when (data) {
            is JsonObject -> data
            // A key that is not a String reads as null with a noted reason, no raw ClassCastException.
            is Map<*, *> -> context.jsonElementOrNull(data)
            else -> null
        }
    }

    override fun slumber(data: Any?, context: Slumberer.Context): Any? {
        if (data !is JsonObject) {
            return null
        }

        return context.unwrapOrReject(data)
    }
}
