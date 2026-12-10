package io.peekandpoke.ultra.slumber.builtin.kotlinx

import io.peekandpoke.ultra.slumber.Awaker
import io.peekandpoke.ultra.slumber.Slumberer
import kotlinx.serialization.json.JsonNull
import kotlin.reflect.KClass

/** Codec for [JsonNull]. Deserializes only a null to [JsonNull], refusing anything else; serializes to null. */
object KotlinXJsonNullCodec : Awaker, Slumberer {

    /** Returns true if [cls] is [JsonNull]. */
    fun appliesTo(cls: KClass<*>): Boolean {
        return JsonNull::class.java.isAssignableFrom(cls.java)
    }

    override fun awake(data: Any?, context: Awaker.Context): Any? = when (data) {
        null -> JsonNull
        else -> null
    }

    override fun slumber(data: Any?, context: Slumberer.Context): Any? {
        return null
    }
}
