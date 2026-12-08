package io.peekandpoke.ultra.slumber.adjudication

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.peekandpoke.ultra.slumber.AwakerException
import io.peekandpoke.ultra.slumber.Codec
import io.peekandpoke.ultra.slumber.JsonUtil.toJsonElement
import io.peekandpoke.ultra.slumber.awake
import io.peekandpoke.ultra.slumber.matrix.shouldEqualStrictly
import io.peekandpoke.ultra.slumber.slumber
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import java.math.BigDecimal
import java.math.BigInteger
import java.util.concurrent.atomic.AtomicInteger
import kotlin.reflect.typeOf

// ULTRA-00340 step D, cluster C-10: numbers.

data class C10Price(val price: Double)

data class C10Ratio(val ratio: Float)

data class C10Amount(val amount: Number)

val C10_KEY_RENDERS = AtomicInteger()

/** A map key that counts how often it is rendered as text. */
data class C10Key(val v: Int) {
    override fun toString(): String {
        C10_KEY_RENDERS.incrementAndGet()
        return "C10Key($v)"
    }
}

/**
 * Step D of ULTRA-00340, cluster C-10. Each test states the correct behaviour behind a [knownDefect] marker; a
 * `// Today:` pin after the marker records what happens now. The hash-flooding timing is in `AdjudicationProbeSpec`.
 */
class C10NumbersSpec : StringSpec({

    val codec = Codec.default

    // Non-finite numbers /////////////////////////////////////////////////////////////////////////////////////////

    "P4A-13 P4B-3 P4C-2 P7C-1 G4: Double, Float and Number refuse a non-finite value made from finite input" {
        knownDefect("P4C-2") {
            shouldThrow<AwakerException> { codec.awake(typeOf<C10Price>(), mapOf("price" to "NaN")) }
            shouldThrow<AwakerException> { codec.awake(typeOf<C10Price>(), mapOf("price" to "Infinity")) }
            shouldThrow<AwakerException> { codec.awake(typeOf<C10Price>(), mapOf("price" to "1e999")) }
            shouldThrow<AwakerException> { codec.awake(typeOf<C10Ratio>(), mapOf("ratio" to 1e39)) }
            shouldThrow<AwakerException> { codec.awake(typeOf<C10Ratio>(), mapOf("ratio" to "1e39")) }
            shouldThrow<AwakerException> { codec.awake(typeOf<C10Amount>(), mapOf("amount" to "NaN")) }
        }

        // Today: every one of them awakes.
        codec.awake(typeOf<C10Price>(), mapOf("price" to "NaN")) shouldEqualStrictly C10Price(Double.NaN)
        codec.awake(typeOf<C10Price>(), mapOf("price" to "1e999")) shouldEqualStrictly C10Price(Double.POSITIVE_INFINITY)
        codec.awake(typeOf<C10Ratio>(), mapOf("ratio" to 1e39)) shouldEqualStrictly C10Ratio(Float.POSITIVE_INFINITY)
        codec.awake(typeOf<C10Amount>(), mapOf("amount" to "NaN")) shouldEqualStrictly C10Amount(Double.NaN)
    }

    "P4B-3 P4C-2 P7C-1: a value awoken from a body can be written back as JSON" {
        knownDefect("P4C-2", SerializationException::class) {
            val awoken = try {
                codec.awake(typeOf<C10Price>(), mapOf("price" to "NaN"))
            } catch (_: AwakerException) {
                // refusing the input is a correct outcome
                return@knownDefect
            }

            Json.encodeToString(JsonElement.serializer(), codec.slumber(awoken).toJsonElement())
        }
    }

    // Integers ///////////////////////////////////////////////////////////////////////////////////////////////////

    "P4A-1 P4B-1 P4C-5 G3: Long map keys above 2^53 stay distinct" {
        val input = linkedMapOf("1234567890123456789" to "a", "1234567890123456790" to "b")

        knownDefect("P4A-1") {
            codec.awake(typeOf<Map<Long, String>>(), input) shouldEqualStrictly
                    mapOf(1234567890123456789L to "a", 1234567890123456790L to "b")
        }

        // Today: both keys round through Double to the same Long, the last value wins.
        codec.awake(typeOf<Map<Long, String>>(), input) shouldEqualStrictly mapOf(1234567890123456768L to "b")
    }

    "P4A-1 P4B-1 G3: Long from a String is exact, and refuses a string beyond its range" {
        knownDefect("P4A-1") {
            codec.awake(typeOf<Long>(), "9223372036854775806") shouldEqualStrictly 9223372036854775806L
            shouldThrow<AwakerException> { codec.awake(typeOf<Long>(), "9223372036854775808") }
        }

        // Today: both are Long.MAX_VALUE.
        codec.awake(typeOf<Long>(), "9223372036854775806") shouldEqualStrictly Long.MAX_VALUE
        codec.awake(typeOf<Long>(), "9223372036854775808") shouldEqualStrictly Long.MAX_VALUE
    }

    "P4A-3 P4B-9 P4C-5 G2: Int and Short refuse the string NaN" {
        knownDefect("P4A-3") {
            shouldThrow<AwakerException> { codec.awake(typeOf<Int>(), "NaN") }
            shouldThrow<AwakerException> { codec.awake(typeOf<Short>(), "NaN") }
        }

        // Today: 0, while Long refuses it.
        codec.awake(typeOf<Int>(), "NaN") shouldEqualStrictly 0
        shouldThrow<AwakerException> { codec.awake(typeOf<Long>(), "NaN") }
    }

    "P4A-3 P4A-4 P4B-9 P4C-5: Int and Long refuse a BigInteger or BigDecimal beyond their range" {
        val twoPow64Plus1 = BigInteger.TWO.pow(64) + BigInteger.ONE
        val twoPow63Plus1 = BigInteger.TWO.pow(63) + BigInteger.ONE

        knownDefect("P4A-3/P4A-4") {
            shouldThrow<AwakerException> { codec.awake(typeOf<Int>(), twoPow64Plus1) }
            shouldThrow<AwakerException> { codec.awake(typeOf<Int>(), BigDecimal(twoPow64Plus1)) }
            shouldThrow<AwakerException> { codec.awake(typeOf<Long>(), twoPow63Plus1) }
        }

        // Today: the low 64 bits are kept.
        codec.awake(typeOf<Int>(), twoPow64Plus1) shouldEqualStrictly 1
        codec.awake(typeOf<Int>(), BigDecimal(twoPow64Plus1)) shouldEqualStrictly 1
        codec.awake(typeOf<Long>(), twoPow63Plus1) shouldEqualStrictly -9223372036854775807L
    }

    "P4A-3 P4B-10 P4C-5 G5 pin (decision): an integer is read with the Java floating-point grammar and truncated" {
        codec.awake(typeOf<Int>(), " 7 ") shouldEqualStrictly 7
        codec.awake(typeOf<Int>(), "+5") shouldEqualStrictly 5
        codec.awake(typeOf<Int>(), "1e3") shouldEqualStrictly 1000
        codec.awake(typeOf<Int>(), "12f") shouldEqualStrictly 12
        codec.awake(typeOf<Int>(), "12d") shouldEqualStrictly 12
        codec.awake(typeOf<Int>(), "0x1p4") shouldEqualStrictly 16
        codec.awake(typeOf<Int>(), ".9") shouldEqualStrictly 0
        codec.awake(typeOf<Int>(), 1.9) shouldEqualStrictly 1
        // A String from a Number is Kotlin's formatting, not the source text.
        codec.awake(typeOf<String>(), 1e21) shouldEqualStrictly "1.0E21"
        codec.awake(typeOf<String>(), 1.2345678901234567E19) shouldEqualStrictly "1.2345678901234567E19"
    }

    // Boolean ////////////////////////////////////////////////////////////////////////////////////////////////////

    "P4A-5 P4B-4 P4B-11 P4C-6 G1 pin (decision): a Boolean from a string that is not a boolean is false, never null" {
        codec.awake(typeOf<Boolean>(), "yes") shouldEqualStrictly false
        codec.awake(typeOf<Boolean?>(), "yes") shouldEqualStrictly false
        codec.awake(typeOf<Boolean>(), "2147483648") shouldEqualStrictly false
        // The String and the Number path disagree on the same value.
        codec.awake(typeOf<Boolean>(), "1.0") shouldEqualStrictly false
        codec.awake(typeOf<Boolean>(), 1.0) shouldEqualStrictly true
        codec.awake(typeOf<Boolean>(), 0.5) shouldEqualStrictly false
    }

    // Map keys ///////////////////////////////////////////////////////////////////////////////////////////////////

    "P4C-7 P4B-8 P4A-F5 F3: distinct raw keys that awake to one key are refused" {
        val aliases = linkedMapOf("1" to "a", "1.0" to "b", " 1" to "c", "1e0" to "d")

        knownDefect("P4C-7") {
            shouldThrow<AwakerException> { codec.awake(typeOf<Map<Int, String>>(), aliases) }
        }

        // Today: four entries in, one out; the input order picks the winner.
        codec.awake(typeOf<Map<Int, String>>(), aliases) shouldEqualStrictly mapOf(1 to "d")
        // With a nullable key type every unreadable key collapses onto null.
        codec.awake(typeOf<Map<Int?, String>>(), linkedMapOf("x" to "a", "y" to "b")) shouldEqualStrictly
                mapOf(null to "b")
    }

    // Cost and test defects //////////////////////////////////////////////////////////////////////////////////////

    "P4A-8 P1A-11c: the fast pass does not render map keys as text" {
        val map = (0 until 100).associate { C10Key(it) to it }

        C10_KEY_RENDERS.set(0)
        codec.slumber(typeOf<Map<C10Key, Int>>(), map)
        val renders = C10_KEY_RENDERS.get()

        knownDefect("P4A-8") {
            renders shouldEqualStrictly 0
        }

        // Today: "$k[KEY]" and "$k[VAL]" are built for every entry and thrown away by the fast context.
        renders shouldEqualStrictly 200
    }

    "F6 (ULTRA-00163) P4A cross-part note: the KClass overload awakes an Array<String> as a String array" {
        knownDefect("F6", ClassCastException::class) {
            val array: Array<String>? = codec.awake(Array<String>::class, listOf("a"))
            array!![0] shouldEqualStrictly "a"
        }
    }
})
