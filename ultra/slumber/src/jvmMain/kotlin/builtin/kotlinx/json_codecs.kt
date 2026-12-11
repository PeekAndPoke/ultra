package io.peekandpoke.ultra.slumber.builtin.kotlinx

import io.peekandpoke.ultra.slumber.Awaker
import io.peekandpoke.ultra.slumber.JsonUtil.toJsonElement
import io.peekandpoke.ultra.slumber.JsonUtil.unwrap
import io.peekandpoke.ultra.slumber.Slumberer
import io.peekandpoke.ultra.slumber.SlumbererException
import io.peekandpoke.ultra.slumber.defaultReason
import io.peekandpoke.ultra.slumber.depthReason
import io.peekandpoke.ultra.slumber.fitsDepth
import io.peekandpoke.ultra.slumber.noteReason
import io.peekandpoke.ultra.slumber.oneLine
import io.peekandpoke.ultra.slumber.refuseBigIntegers
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlin.reflect.KType

/**
 * [data] as a [JsonElement] within the context's depth budget, or null with a noted reason when it holds something
 * JSON cannot (a map key that is not a String, a type `toJsonElement` refuses). Deeper input is refused for good.
 */
internal fun Awaker.Context.jsonElementOrNull(data: Any): JsonElement? {
    // The containers that may still enclose one in [data]: fitsDepth and JsonUtil count the same way (decision 56).
    val steps = maxDepth - depth

    if (!fitsDepth(data, steps)) {
        reject(input = data, expectedType = null, reason = depthReason(maxDepth), recoverable = false)
    }

    refuseBigIntegers(data)

    return try {
        data.toJsonElement(maxDepth = steps)
    } catch (e: IllegalArgumentException) {
        val reason = oneLine(e.message) ?: "not convertible to JSON"
        log { reason }
        noteReason(reason)
        null
    }
}

/**
 * [data] unwrapped within the context's depth budget, counted as on awake; a literal that is not JSON is a
 * [SlumbererException].
 */
internal fun Slumberer.Context.unwrapOrReject(data: JsonElement): Any? {
    val steps = maxDepth - depth

    // A JsonObject is a Map and a JsonArray a List, so the walk is the one of the awake side.
    if (!fitsDepth(data, steps)) {
        reject(input = data, reason = depthReason(maxDepth))
    }

    return try {
        data.unwrap(maxDepth = steps)
    } catch (e: SerializationException) {
        reject(input = data, reason = oneLine(e.message) ?: "not JSON", cause = e)
    }
}

/**
 * The awaker of a NON-NULL `JsonElement` or `JsonPrimitive`: a null reads as [JsonNull], as in kotlinx
 * (ULTRA-00340 decision 7, P6A-5); a nullable one reads a null as Kotlin null.
 */
internal class NullAsJsonNullAwaker(private val inner: Awaker) : Awaker {
    override fun awake(data: Any?, context: Awaker.Context): Any? = when (data) {
        null -> JsonNull
        else -> inner.awake(data, context)
    }
}

/**
 * The slumberer of a NON-NULL `JsonElement` or `JsonPrimitive`: [JsonNull] is written as null (P6A-6); any other
 * value the inner slumberer cannot write is a [SlumbererException].
 */
internal class JsonNullAllowingSlumberer(private val inner: Slumberer, private val type: KType) : Slumberer {
    override fun slumber(data: Any?, context: Slumberer.Context): Any? = when (data) {
        JsonNull -> null
        else -> inner.slumber(data, context) ?: context.reject(input = data, reason = defaultReason(data, type))
    }
}
