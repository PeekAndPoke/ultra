package io.peekandpoke.ultra.slumber.builtin.collections

import io.peekandpoke.ultra.slumber.Awaker
import java.util.TreeMap
import kotlin.reflect.KClass
import kotlin.reflect.KType
import kotlin.reflect.typeOf

/**
 * Deserializes raw Maps into typed Kotlin Maps.
 *
 * Keys and values are awoken with the map's type arguments; a star projection reads as `Any?` (F2, P4A-7). Two
 * raw keys that read as the same key are an `AwakerException` (P4C-7). A `Double` or `Float` key also reads the
 * texts `"NaN"`, `"Infinity"` and `"-Infinity"`, the form such a key is written in (decision 40 (a)).
 */
class MapAwaker private constructor(
    private val keyType: KType,
    private val valueType: KType,
    private val sorted: Boolean,
) : Awaker {

    companion object {

        private val anyNullable = typeOf<Any?>()

        private val nonFinite: Map<KClass<*>, Map<String, Any>> = mapOf(
            Double::class to mapOf(
                "NaN" to Double.NaN,
                "Infinity" to Double.POSITIVE_INFINITY,
                "-Infinity" to Double.NEGATIVE_INFINITY,
            ),
            Float::class to mapOf(
                "NaN" to Float.NaN,
                "Infinity" to Float.POSITIVE_INFINITY,
                "-Infinity" to Float.NEGATIVE_INFINITY,
            ),
        )

        /** True for a declared map type that a [LinkedHashMap] or a [TreeMap] satisfies (C3). */
        fun appliesTo(cls: KClass<*>): Boolean = Map::class.java.isAssignableFrom(cls.java) &&
                (cls.java.isAssignableFrom(LinkedHashMap::class.java) || cls.java.isAssignableFrom(TreeMap::class.java))

        /** Creates a [MapAwaker] for the given map [type]: a [LinkedHashMap], or a [TreeMap] for a sorted map type. */
        fun forMap(type: KType): MapAwaker {
            val cls = (type.classifier as? KClass<*>)?.java

            return MapAwaker(
                keyType = type.arguments.getOrNull(0)?.type ?: anyNullable,
                valueType = type.arguments.getOrNull(1)?.type ?: anyNullable,
                sorted = cls != null && !cls.isAssignableFrom(LinkedHashMap::class.java) &&
                        cls.isAssignableFrom(TreeMap::class.java),
            )
        }
    }

    private val keyTexts: Map<String, Any>? = nonFinite[keyType.classifier]

    /** Awakes keys and values through their own types. Input that is not a `Map` awakes to `null`. */
    override fun awake(data: Any?, context: Awaker.Context): Any? {

        if (data !is Map<*, *>) {
            return null
        }

        // Resolved once per call, not per entry (P4A-10).
        val keyAwaker = context.codec.getAwaker(keyType)
        val valueAwaker = context.codec.getAwaker(valueType)
        val out: MutableMap<Any?, Any?> = if (sorted) TreeMap() else LinkedHashMap(data.size * 2)

        data.forEach { (k, v) ->
            // The key reaches a path only quoted, escaped and cut (P1C-2, P1C-5).
            val at = context.stepIntoMapKey(k)
            val key = keyTexts?.get(k) ?: context.codec.awake(keyAwaker, keyType, k, at)

            val taken = try {
                // put, not only containsKey: a TreeMap checks the first key's ordering only on put
                out.containsKey(key).also { out[key] = null }
            } catch (e: ClassCastException) {
                at.reject(input = k, expectedType = keyType, reason = "not a comparable key", cause = e)
            } catch (e: NullPointerException) {
                at.reject(input = k, expectedType = keyType, reason = "a sorted map has no null key", cause = e)
            }

            if (taken) {
                at.reject(input = k, expectedType = keyType, reason = "another key reads as the same key")
            }

            out[key] = context.codec.awake(valueAwaker, valueType, v, context.stepIntoMapValue(k))
        }

        return out
    }
}
