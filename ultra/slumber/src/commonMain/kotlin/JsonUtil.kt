package io.peekandpoke.ultra.slumber

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Utilities for converting between kotlinx.serialization [JsonElement] trees and plain Kotlin types.
 *
 * Both directions refuse a container enclosed by more than `maxDepth` containers (default [DEFAULT_MAX_DEPTH])
 * instead of overflowing the stack. This is the engine's count (`SlumberConfig.maxDepth`), so whatever the engine
 * writes is rendered (ULTRA-00340 strict gate round 1, MAJOR A).
 */
object JsonUtil {

    /** The default nesting limit: 256 enclosing containers, as `SlumberConfig.maxDepth`. */
    const val DEFAULT_MAX_DEPTH: Int = 256

    /** The longest integer literal read beyond the Long range. */
    private const val MAX_INTEGER_CHARS = 2000

    /**
     * Unwraps a [JsonObject] into a plain [Map]; see [JsonElement.unwrap].
     *
     * @throws SerializationException as [JsonElement.unwrap] does.
     */
    fun JsonObject.unwrap(maxDepth: Int = DEFAULT_MAX_DEPTH): Map<String, Any?> {
        @Suppress("UNCHECKED_CAST")
        return unwrapElement(this, 0, maxDepth) as Map<String, Any?>
    }

    /**
     * Unwraps a [JsonElement] into plain Kotlin: null, Map, List, String, Boolean, Long, Double, or a `BigInteger`
     * for an integer beyond the `Long` range (on the JVM; refused elsewhere). The codec reads it as the nearest double
     * into a `Double`, `Float` or `Number` and refuses it at its path elsewhere (ULTRA-00340 decisions 54, 55).
     *
     * Only JSON is accepted: a literal that is not `true`, `false` or a JSON number (`abc`, `TRUE`, `NaN`, `1d`,
     * `0x1p3`, `007`) is refused, as is a number whose Double is infinite (`1e999`) or zero although its digits are
     * not (`1e-400`). A string literal stays a String. Each literal is read once, without exceptions.
     *
     * @throws SerializationException for such a literal, or for a container enclosed by more than [maxDepth]
     *   containers. The message never quotes the input.
     */
    fun JsonElement.unwrap(maxDepth: Int = DEFAULT_MAX_DEPTH): Any? = unwrapElement(this, 0, maxDepth)

    /**
     * Converts a plain [Map] of string keys to native values into a [JsonObject]; see [toJsonElement].
     *
     * @throws IllegalArgumentException as [toJsonElement] does.
     */
    fun Map<String, Any?>.toJsonObject(maxDepth: Int = DEFAULT_MAX_DEPTH): JsonObject {
        return toElement(this, 0, maxDepth) as JsonObject
    }

    /**
     * Converts plain Kotlin data to its [JsonElement]: null, a [JsonElement] as is, String, Char (as a string),
     * Boolean, Number, a Map with String keys, any Iterable and any array.
     *
     * @throws IllegalArgumentException naming the type for anything else (ULTRA-00340 decision 8) or for a map key
     *   that is not a String, and for a container enclosed by more than [maxDepth] containers. The message never
     *   quotes the value.
     */
    fun Any?.toJsonElement(maxDepth: Int = DEFAULT_MAX_DEPTH): JsonElement = toElement(this, 0, maxDepth)

    /** Unwraps [element], which lies inside [depth] containers. */
    private fun unwrapElement(element: JsonElement, depth: Int, maxDepth: Int): Any? = when (element) {
        is JsonNull -> null

        is JsonPrimitive -> unwrapPrimitive(element)

        is JsonObject -> {
            checkDepth(depth, maxDepth) { SerializationException(it) }
            val result = LinkedHashMap<String, Any?>(element.size)
            element.forEach { (key, value) -> result[key] = unwrapElement(value, depth + 1, maxDepth) }
            result
        }

        is JsonArray -> {
            checkDepth(depth, maxDepth) { SerializationException(it) }
            element.map { unwrapElement(it, depth + 1, maxDepth) }
        }
    }

    /** Reads a primitive once: a string, `true`, `false`, or a number by the JSON grammar. */
    private fun unwrapPrimitive(primitive: JsonPrimitive): Any {
        val content = primitive.content

        if (primitive.isString) return content

        return when (content) {
            "true" -> true
            "false" -> false
            else -> jsonNumber(content)
                ?: throw SerializationException("Not JSON: a literal that is no number, true, false or null")
        }
    }

    /**
     * The value of [text] when it is a JSON number: a Long, else a big integer, else a finite Double that is not
     * an underflow; null when it is not a JSON number. Throws for a number Slumber cannot represent.
     */
    @Suppress("Detekt:ComplexMethod", "Detekt:ReturnCount")
    private fun jsonNumber(text: String): Any? {
        val n = text.length
        var i = 0

        if (i < n && text[i] == '-') i++
        if (i >= n) return null

        when (text[i]) {
            '0' -> i++
            in '1'..'9' -> while (i < n && text[i] in '0'..'9') i++
            else -> return null
        }

        var integral = true

        if (i < n && text[i] == '.') {
            integral = false
            val start = ++i
            while (i < n && text[i] in '0'..'9') i++
            if (i == start) return null
        }

        val mantissaEnd = i

        if (i < n && (text[i] == 'e' || text[i] == 'E')) {
            integral = false
            i++
            if (i < n && (text[i] == '+' || text[i] == '-')) i++
            val start = i
            while (i < n && text[i] in '0'..'9') i++
            if (i == start) return null
        }

        if (i != n) return null

        if (integral) {
            text.toLongOrNull()?.let { return it }

            // Parsing a big integer grows faster than its length: the cap of Slumber's number text applies.
            if (text.length > MAX_INTEGER_CHARS) {
                throw SerializationException("An integer of more than $MAX_INTEGER_CHARS characters")
            }

            return bigIntegerOrNull(text)
                ?: throw SerializationException("An integer beyond the Long range is not supported on this platform")
        }

        val value = text.toDouble()

        return when {
            value.isInfinite() ->
                throw SerializationException("A number beyond the Double range")

            // R3-4, decision 33: a non-zero number that a Double reads as 0 is refused.
            value == 0.0 && (0 until mantissaEnd).any { text[it] in '1'..'9' } ->
                throw SerializationException("A number too small for a Double, which would read as 0")

            else -> value
        }
    }

    /** Converts [value], which lies inside [depth] containers. */
    private fun toElement(value: Any?, depth: Int, maxDepth: Int): JsonElement = when (value) {
        null -> JsonNull
        is JsonElement -> value
        is String -> JsonPrimitive(value)
        is Boolean -> JsonPrimitive(value)
        is Number -> JsonPrimitive(value)
        is Char -> JsonPrimitive(value.toString())

        is Map<*, *> -> {
            checkDepth(depth, maxDepth) { IllegalArgumentException(it) }
            val result = LinkedHashMap<String, JsonElement>(value.size)
            value.forEach { (key, item) ->
                val name = key as? String ?: throw IllegalArgumentException(
                    "Cannot convert a map key of type ${key?.let { it::class.simpleName }} to a JSON object key"
                )
                result[name] = toElement(item, depth + 1, maxDepth)
            }
            JsonObject(result)
        }

        is Iterable<*> -> elements(value.asSequence(), depth, maxDepth)
        is Array<*> -> elements(value.asSequence(), depth, maxDepth)
        is IntArray -> elements(value.asSequence(), depth, maxDepth)
        is LongArray -> elements(value.asSequence(), depth, maxDepth)
        is ShortArray -> elements(value.asSequence(), depth, maxDepth)
        is ByteArray -> elements(value.asSequence(), depth, maxDepth)
        is DoubleArray -> elements(value.asSequence(), depth, maxDepth)
        is FloatArray -> elements(value.asSequence(), depth, maxDepth)
        is BooleanArray -> elements(value.asSequence(), depth, maxDepth)
        is CharArray -> elements(value.asSequence(), depth, maxDepth)

        else -> throw IllegalArgumentException(
            "Cannot convert a ${value::class.simpleName ?: "value of an anonymous class"} to a JsonElement"
        )
    }

    /** A [JsonArray] of [items], which lie inside the array at [depth] + 1. */
    private fun elements(items: Sequence<Any?>, depth: Int, maxDepth: Int): JsonArray {
        checkDepth(depth, maxDepth) { IllegalArgumentException(it) }
        return JsonArray(items.map { toElement(it, depth + 1, maxDepth) }.toList())
    }

    /** Throws the exception of [error] when a container enclosed by [depth] containers lies deeper than [maxDepth]. */
    private inline fun checkDepth(depth: Int, maxDepth: Int, error: (String) -> Throwable) {
        if (depth > maxDepth) throw error("Nested deeper than $maxDepth levels")
    }
}

/** [text], an integer beyond the Long range, as an exact big integer; null where the platform has none. */
internal expect fun bigIntegerOrNull(text: String): Any?
