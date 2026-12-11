package io.peekandpoke.ultra.slumber.builtin.collections

import io.peekandpoke.ultra.datetime.MpLocalTime
import io.peekandpoke.ultra.reflection.ReifiedKType
import io.peekandpoke.ultra.slumber.Awaker
import io.peekandpoke.ultra.slumber.AwakerException
import java.time.LocalTime
import java.util.TreeMap
import kotlin.reflect.KClass
import kotlin.reflect.KType
import kotlin.reflect.typeOf

/**
 * Deserializes raw Maps into typed Kotlin Maps.
 *
 * Keys and values are awoken with the map's type arguments; a star projection reads as `Any?` (F2, P4A-7). Two
 * raw keys that read as the same key are an `AwakerException` (P4C-7). A `Double` or `Float` key reads the texts
 * `"NaN"`, `"Infinity"` and `"-Infinity"` as any value does (decisions 40 (a), 59). A `MpLocalTime` or
 * `java.time.LocalTime` key, or a value class over one, reads the integer text it is written as, `0` or digits
 * without a leading zero (decision 58), and the text itself when its awaker refuses the number; only as a key.
 */
class MapAwaker private constructor(
    private val keyType: KType,
    private val valueType: KType,
    private val sorted: Boolean,
) : Awaker {

    companion object {

        private val anyNullable = typeOf<Any?>()

        /** Key types written as their number's text, which their awakers read only as a number (decision 58). */
        private val integerTextKeys: Set<KClass<*>> = setOf(MpLocalTime::class, LocalTime::class)

        /** True when [type] writes as a time key: one of [integerTextKeys], or a value class over one, at any depth. */
        private fun writesIntegerText(type: KType): Boolean {
            val cls = type.classifier as? KClass<*> ?: return false
            if (cls in integerTextKeys) return true
            if (!cls.isValue) return false

            val inner = ReifiedKType(type).ctorParams2Types.firstOrNull()?.second ?: return false

            return writesIntegerText(inner)
        }

        /** The integer text a time key is written as. */
        private val writtenIntegerText = Regex("0|[1-9][0-9]{0,18}")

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

    private val integerTextKey: Boolean = writesIntegerText(keyType)

    /**
     * Awakes the raw key [k]. A time key's integer text is offered as its number first; when the awaker refuses that
     * (an app codec that reads the text, say), the text itself (decision 58, strict round 5). A constructor's failure
     * is not retried: it keeps [AwakerException.constructorFailure].
     */
    private fun awakeKey(keyAwaker: Awaker, k: Any?, at: Awaker.Context, context: Awaker.Context): Any? {
        val number = if (integerTextKey && k is String && writtenIntegerText.matches(k)) k.toLongOrNull() else null

        if (number != null) {
            try {
                return context.codec.awake(keyAwaker, keyType, number, at)
            } catch (e: AwakerException) {
                if (e.constructorFailure) throw e

                // Read the text as written, in a fresh context: the failed attempt may have left a note on [at].
                return context.codec.awake(keyAwaker, keyType, k, context.stepIntoMapKey(k))
            }
        }

        return context.codec.awake(keyAwaker, keyType, k, at)
    }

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
            val key = awakeKey(keyAwaker, k, at, context)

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
