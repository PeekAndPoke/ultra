package io.peekandpoke.ultra.slumber.builtin.kotlinx

import io.peekandpoke.ultra.slumber.Awaker
import io.peekandpoke.ultra.slumber.Slumberer
import kotlinx.serialization.json.JsonArray
import kotlin.reflect.KClass

/** Codec for KotlinX [JsonArray]. Awakes a [List] into a [JsonArray]; slumbers back to a [List]. */
object KotlinXJsonArrayCodec : Awaker, Slumberer {

    /** Returns true if [cls] is [JsonArray]. */
    fun appliesTo(cls: KClass<*>): Boolean {
        return JsonArray::class.java.isAssignableFrom(cls.java)
    }

    override fun awake(data: Any?, context: Awaker.Context): Any? {
        return when (data) {
            is JsonArray -> data
            is List<*> -> context.jsonElementOrNull(data)
            else -> null
        }
    }

    override fun slumber(data: Any?, context: Slumberer.Context): Any? {
        if (data !is JsonArray) {
            return null
        }

        return context.unwrapOrReject(data)
    }
}
