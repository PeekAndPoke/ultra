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
import java.util.concurrent.atomic.AtomicLong
import kotlin.reflect.typeOf
import kotlin.time.Duration.Companion.seconds

// ULTRA-00340 step D, cluster C-10: numbers.

data class C10Price(val price: Double)

data class C10Ratio(val ratio: Float)

data class C10Amount(val amount: Number)

/** A String of the given character codes. */
private fun text(vararg codes: Int): String = codes.joinToString("") { Char(it).toString() }

/** A Number type unknown to Slumber, read through its decimal text. */
class C10CustomNumber(private val text: String) : Number() {
    override fun toString(): String = text
    override fun toByte(): Byte = text.toDouble().toInt().toByte()
    override fun toDouble(): Double = text.toDouble()
    override fun toFloat(): Float = text.toFloat()
    override fun toInt(): Int = text.toDouble().toInt()
    override fun toLong(): Long = text.toDouble().toLong()
    override fun toShort(): Short = text.toDouble().toInt().toShort()
}

val C10_KEY_RENDERS = AtomicInteger()

/** A map key that counts how often it is rendered as text; a value class, as a data-class key is refused (decision 20). */
@JvmInline
value class C10Key(val v: Int) {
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
        shouldThrow<AwakerException> { codec.awake(typeOf<C10Price>(), mapOf("price" to "1e999")) }
        shouldThrow<AwakerException> { codec.awake(typeOf<C10Ratio>(), mapOf("ratio" to 1e39)) }
        shouldThrow<AwakerException> { codec.awake(typeOf<C10Ratio>(), mapOf("ratio" to "1e39")) }
        // A BigDecimal beyond Double (decision 3).
        shouldThrow<AwakerException> { codec.awake(typeOf<Double>(), BigDecimal("1e999")) }
    }

    "decision 3: a genuine non-finite Double or Float reads as itself (stored data)" {
        codec.awake(typeOf<C10Price>(), mapOf("price" to Double.NaN)) shouldEqualStrictly C10Price(Double.NaN)
        codec.awake(typeOf<C10Price>(), mapOf("price" to Double.NEGATIVE_INFINITY)) shouldEqualStrictly
                C10Price(Double.NEGATIVE_INFINITY)
        codec.awake(typeOf<C10Price>(), mapOf("price" to Float.POSITIVE_INFINITY)) shouldEqualStrictly
                C10Price(Double.POSITIVE_INFINITY)
        codec.awake(typeOf<C10Ratio>(), mapOf("ratio" to Double.NaN)) shouldEqualStrictly C10Ratio(Float.NaN)
        codec.awake(typeOf<C10Ratio>(), mapOf("ratio" to Float.NEGATIVE_INFINITY)) shouldEqualStrictly
                C10Ratio(Float.NEGATIVE_INFINITY)
        codec.awake(typeOf<C10Amount>(), mapOf("amount" to Double.NaN)) shouldEqualStrictly C10Amount(Double.NaN)
    }

    "decision 59: Double and Float read exactly the texts NaN, Infinity and -Infinity, as master did" {
        codec.awake(typeOf<C10Price>(), mapOf("price" to "NaN")) shouldEqualStrictly C10Price(Double.NaN)
        codec.awake(typeOf<C10Price>(), mapOf("price" to "Infinity")) shouldEqualStrictly
                C10Price(Double.POSITIVE_INFINITY)
        codec.awake(typeOf<C10Price>(), mapOf("price" to "-Infinity")) shouldEqualStrictly
                C10Price(Double.NEGATIVE_INFINITY)
        codec.awake(typeOf<C10Ratio>(), mapOf("ratio" to "NaN")) shouldEqualStrictly C10Ratio(Float.NaN)
        codec.awake(typeOf<C10Ratio>(), mapOf("ratio" to "-Infinity")) shouldEqualStrictly
                C10Ratio(Float.NEGATIVE_INFINITY)

        // Number reads them too, as master did (round 4, S4-1).
        codec.awake(typeOf<C10Amount>(), mapOf("amount" to "NaN")) shouldEqualStrictly C10Amount(Double.NaN)
        codec.awake(typeOf<C10Amount>(), mapOf("amount" to "-Infinity")) shouldEqualStrictly
                C10Amount(Double.NEGATIVE_INFINITY)

        // Other text stays refused; Any keeps the String.
        listOf("nan", "NAN", " NaN", "+Infinity", "Inf", "-NaN", "infinity").forEach { text ->
            shouldThrow<AwakerException> { codec.awake(typeOf<Double>(), text) }
            shouldThrow<AwakerException> { codec.awake(typeOf<Float>(), text) }
            shouldThrow<AwakerException> { codec.awake(typeOf<Number>(), text) }
        }
        codec.awake(typeOf<Any>(), "NaN") shouldEqualStrictly "NaN"
    }

    "P4B-3 P4C-2 P7C-1: a value awoken from a body can be written back as JSON" {
        // The non-finite texts read since decision 59; plain JSON has no such number, so encoding refuses them.
        listOf("NaN", "Infinity", "-Infinity").forEach { text ->
            val awoken = codec.awake(typeOf<C10Price>(), mapOf("price" to text))!!
            shouldThrow<SerializationException> {
                Json.encodeToString(JsonElement.serializer(), codec.slumber(awoken).toJsonElement())
            }
        }

        listOf("1e999").forEach { text ->
            val awoken = try {
                codec.awake(typeOf<C10Price>(), mapOf("price" to text))
            } catch (_: AwakerException) {
                // refusing the input is a correct outcome
                null
            }

            if (awoken != null) {
                Json.encodeToString(JsonElement.serializer(), codec.slumber(awoken).toJsonElement())
            }
        }
    }

    // Integers ///////////////////////////////////////////////////////////////////////////////////////////////////

    "P4A-1 P4B-1 P4C-5 G3: Long map keys above 2^53 stay distinct" {
        val input = linkedMapOf("1234567890123456789" to "a", "1234567890123456790" to "b")

        codec.awake(typeOf<Map<Long, String>>(), input) shouldEqualStrictly
                mapOf(1234567890123456789L to "a", 1234567890123456790L to "b")
    }

    "P4A-1 P4B-1 G3: Long from a String is exact, and refuses a string beyond its range" {
        codec.awake(typeOf<Long>(), "9223372036854775806") shouldEqualStrictly 9223372036854775806L
        codec.awake(typeOf<Long>(), "-9223372036854775808") shouldEqualStrictly Long.MIN_VALUE
        shouldThrow<AwakerException> { codec.awake(typeOf<Long>(), "9223372036854775808") }
        shouldThrow<AwakerException> { codec.awake(typeOf<Long>(), "-9223372036854775809") }
    }

    "P4A-3 P4B-9 P4C-5 G2: Int and Short refuse the string NaN" {
        shouldThrow<AwakerException> { codec.awake(typeOf<Int>(), "NaN") }
        shouldThrow<AwakerException> { codec.awake(typeOf<Short>(), "NaN") }
        shouldThrow<AwakerException> { codec.awake(typeOf<Long>(), "NaN") }
        // A NaN number as well (G2).
        shouldThrow<AwakerException> { codec.awake(typeOf<Byte>(), Double.NaN) }
        shouldThrow<AwakerException> { codec.awake(typeOf<Short>(), Double.NaN) }
        shouldThrow<AwakerException> { codec.awake(typeOf<Int>(), Float.NaN) }
        shouldThrow<AwakerException> { codec.awake(typeOf<Long>(), Double.NaN) }
    }

    "P4A-3 P4A-4 P4B-9 P4C-5: Int and Long refuse a BigInteger or BigDecimal beyond their range" {
        val twoPow64Plus1 = BigInteger.TWO.pow(64) + BigInteger.ONE
        val twoPow63Plus1 = BigInteger.TWO.pow(63) + BigInteger.ONE

        shouldThrow<AwakerException> { codec.awake(typeOf<Int>(), twoPow64Plus1) }
        shouldThrow<AwakerException> { codec.awake(typeOf<Int>(), BigDecimal(twoPow64Plus1)) }
        shouldThrow<AwakerException> { codec.awake(typeOf<Long>(), twoPow63Plus1) }
        shouldThrow<AwakerException> { codec.awake(typeOf<Long>(), BigInteger.TWO.pow(63)) }
        shouldThrow<AwakerException> { codec.awake(typeOf<Long>(), BigDecimal(twoPow63Plus1)) }
        // In range and without a fraction they are exact (decision 2).
        codec.awake(typeOf<Long>(), BigInteger.TWO.pow(63) - BigInteger.ONE) shouldEqualStrictly Long.MAX_VALUE
        codec.awake(typeOf<Long>(), BigInteger.TWO.pow(63).negate()) shouldEqualStrictly Long.MIN_VALUE
        codec.awake(typeOf<Int>(), BigDecimal("42.000")) shouldEqualStrictly 42
        shouldThrow<AwakerException> { codec.awake(typeOf<Int>(), BigDecimal("42.5")) }
    }

    "P4A-4 G3: Long refuses 2^63 as a Double, and Long.MIN_VALUE as a Double is exact" {
        shouldThrow<AwakerException> { codec.awake(typeOf<Long>(), 9.223372036854775808E18) }
        shouldThrow<AwakerException> { codec.awake(typeOf<Long>(), 9.223372036854775808E18.toFloat()) }
        codec.awake(typeOf<Long>(), -9.223372036854775808E18) shouldEqualStrictly Long.MIN_VALUE
        codec.awake(typeOf<Long>(), 2.0) shouldEqualStrictly 2L
    }

    "P4A-3 P4B-10 P4C-5 G5, decision 2: an integer is read exactly, never truncated or with a lenient grammar" {
        codec.awake(typeOf<Int>(), "42") shouldEqualStrictly 42
        codec.awake(typeOf<Int>(), "-42") shouldEqualStrictly -42
        codec.awake(typeOf<Int>(), 2.0) shouldEqualStrictly 2
        codec.awake(typeOf<Int>(), 2.0f) shouldEqualStrictly 2
        codec.awake(typeOf<Short>(), 7L) shouldEqualStrictly 7.toShort()

        listOf(" 7 ", "1e3", "12f", "12d", "0x1p4", ".9", "0.0", "", "4 2").forEach { text ->
            shouldThrow<AwakerException> { codec.awake(typeOf<Int>(), text) }
        }
        shouldThrow<AwakerException> { codec.awake(typeOf<Int>(), 1.9) }
        shouldThrow<AwakerException> { codec.awake(typeOf<Int>(), -0.5f) }
        shouldThrow<AwakerException> { codec.awake(typeOf<Byte>(), 128) }
        shouldThrow<AwakerException> { codec.awake(typeOf<Short>(), 32768) }
        shouldThrow<AwakerException> { codec.awake(typeOf<Int>(), 2147483648L) }
        // A Double or Float takes the nearest value (decision 33); lenient text stays refused.
        codec.awake(typeOf<Double>(), "0.1") shouldEqualStrictly 0.1
        codec.awake(typeOf<Double>(), "1.0E21") shouldEqualStrictly 1e21
        codec.awake(typeOf<Double>(), 9007199254740993L) shouldEqualStrictly 9.007199254740992E15
        codec.awake(typeOf<Double>(), Long.MAX_VALUE) shouldEqualStrictly 9.223372036854775808E18
        shouldThrow<AwakerException> { codec.awake(typeOf<Double>(), "0x1p4") }
        shouldThrow<AwakerException> { codec.awake(typeOf<Double>(), " 1.5") }
        shouldThrow<AwakerException> { codec.awake(typeOf<Double>(), "1.5d") }
        codec.awake(typeOf<Float>(), 4.2) shouldEqualStrictly 4.2f
        codec.awake(typeOf<Float>(), 16777217) shouldEqualStrictly 16777216f
        codec.awake(typeOf<Float>(), 0.123456789) shouldEqualStrictly 0.12345679f
        shouldThrow<AwakerException> { codec.awake(typeOf<Float>(), 1e-50) }
        // A Number keeps the exact value: digits are a Long, never a Double (decision 5). Beyond the Long range they
        // are the nearest Double (decision 55; were a BigInteger, then refused by decision 54).
        codec.awake(typeOf<Number>(), "42") shouldEqualStrictly 42L
        codec.awake(typeOf<Number>(), "9007199254740993") shouldEqualStrictly 9007199254740993L
        codec.awake(typeOf<Number>(), "18446744073709551617") shouldEqualStrictly 1.8446744073709552E19
        codec.awake(typeOf<Number>(), "4.5") shouldEqualStrictly 4.5
        codec.awake(typeOf<Number>(), BigInteger.TWO.pow(64)) shouldEqualStrictly 1.8446744073709552E19
        // A String from a Number is Kotlin's formatting of the value, not the source text: lossless, kept.
        codec.awake(typeOf<String>(), 1e21) shouldEqualStrictly "1.0E21"
        codec.awake(typeOf<String>(), 1.2345678901234567E19) shouldEqualStrictly "1.2345678901234567E19"
    }

    "F6: numeric text beyond the 2,000-character cap (decision 36) is refused" {
        // Exact values, so only the length cap refuses them (a 1,000,000-digit BigDecimal parse takes seconds).
        val longHalf = "0.5" + "0".repeat(1_000_000)
        val longInteger = "1" + "0".repeat(1_000_000)

        shouldThrow<AwakerException> { codec.awake(typeOf<Double>(), longHalf) }
        shouldThrow<AwakerException> { codec.awake(typeOf<Float>(), longHalf) }
        shouldThrow<AwakerException> { codec.awake(typeOf<Number>(), longHalf) }
        shouldThrow<AwakerException> { codec.awake(typeOf<Number>(), longInteger) }
        // Within the cap the same shapes are exact.
        codec.awake(typeOf<Double>(), "0.5" + "0".repeat(1_000)) shouldEqualStrictly 0.5
        // Integer text beyond the Long range is the nearest Double (decision 55): 10^1000 overflows it, refused.
        shouldThrow<AwakerException> { codec.awake(typeOf<Number>(), "1" + "0".repeat(1_000)) }
        codec.awake(typeOf<Number>(), "1" + "0".repeat(300)) shouldEqualStrictly 1.0E300
    }

    "F6 R1-1: integer text is ASCII digits only, never other Unicode digits" {
        listOf(
            text(0x664, 0x662), // Arabic-Indic 42
            text(0xFF14, 0xFF12), // fullwidth 42
            text(0x96A, 0x968), // Devanagari 42
            text(0x34, 0x662), // mixed
            text(0x2D, 0x664), // minus, Arabic-Indic 4
        ).forEach { text ->
            shouldThrow<AwakerException> { codec.awake(typeOf<Int>(), text) }
            shouldThrow<AwakerException> { codec.awake(typeOf<Long>(), text) }
            shouldThrow<AwakerException> { codec.awake(typeOf<Number>(), text) }
            shouldThrow<AwakerException> { codec.awake(typeOf<Double>(), text) }
        }
        shouldThrow<AwakerException> { codec.awake(typeOf<Map<Long, String>>(), mapOf(text(0x664, 0x662) to "a")) }
        shouldThrow<AwakerException> { codec.awake(typeOf<Int>(), "+") }
        shouldThrow<AwakerException> { codec.awake(typeOf<Int>(), "-") }
        codec.awake(typeOf<Map<Long, String>>(), mapOf("42" to "a")) shouldEqualStrictly mapOf(42L to "a")
    }

    "F6 decision 33: Double takes the nearest value of any number or plain decimal text" {
        val twoPow60 = 1152921504606846976.0
        // Literal strings, as JavaScript and JDK 17 print them.
        codec.awake(typeOf<Double>(), "1152921504606847000") shouldEqualStrictly twoPow60
        codec.awake(typeOf<Double>(), "1.15292150460684698E18") shouldEqualStrictly twoPow60
        codec.awake(typeOf<Double>(), "5.684341886080802E-14") shouldEqualStrictly 5.6843418860808015E-14
        codec.awake(typeOf<Double>(), "2.2250738585072014E-308") shouldEqualStrictly 2.2250738585072014E-308
        codec.awake(typeOf<Double>(), "5e-324") shouldEqualStrictly 4.9E-324
        codec.awake(typeOf<Double>(), "1e23") shouldEqualStrictly 1.0E23
        codec.awake(typeOf<Double>(), "0.30000000000000001") shouldEqualStrictly 0.3
        codec.awake(typeOf<Double>(), "1234567890123456790") shouldEqualStrictly 1.2345678901234568E18
        codec.awake(typeOf<Double>(), 1152921504606847000L) shouldEqualStrictly twoPow60
        // An integer beyond the Long range: the nearest Double (decision 55).
        codec.awake(typeOf<Double>(), BigInteger.TEN.pow(23)) shouldEqualStrictly 1.0E23
        codec.awake(typeOf<Double>(), BigDecimal("0.10000000000000000001")) shouldEqualStrictly 0.1
        codec.awake(typeOf<Double>(), "1e-320") shouldEqualStrictly 1.0E-320
        // Refused: overflow, underflow of a non-zero value to 0, and non-finite text.
        shouldThrow<AwakerException> { codec.awake(typeOf<Double>(), "1e999") }
        shouldThrow<AwakerException> { codec.awake(typeOf<Double>(), "1e-400") }
        shouldThrow<AwakerException> { codec.awake(typeOf<Double>(), "-1e-400") }
        shouldThrow<AwakerException> { codec.awake(typeOf<Double>(), BigDecimal("1e-400")) }
        codec.awake(typeOf<Double>(), "NaN") shouldEqualStrictly Double.NaN
        // A zero written as text is a zero, not an underflow.
        codec.awake(typeOf<Double>(), "0e-400") shouldEqualStrictly 0.0
        codec.awake(typeOf<Double>(), "0.000") shouldEqualStrictly 0.0
    }

    "F6 decision 33: Float takes the nearest value" {
        codec.awake(typeOf<Float>(), "4.2") shouldEqualStrictly 4.2f
        codec.awake(typeOf<Float>(), 4.199999809265137) shouldEqualStrictly 4.2f
        codec.awake(typeOf<Float>(), 0.30000000000000004) shouldEqualStrictly 0.3f
        codec.awake(typeOf<Float>(), "0.30000000000000004") shouldEqualStrictly 0.3f
        codec.awake(typeOf<Float>(), 16777217L) shouldEqualStrictly 16777216f
        codec.awake(typeOf<Float>(), "16777217") shouldEqualStrictly 16777216f
        codec.awake(typeOf<Float>(), "1e-45") shouldEqualStrictly 1.4E-45f
        codec.awake(typeOf<Float>(), "3.4028235e38") shouldEqualStrictly 3.4028235E38f
        // Refused: overflow, underflow of a non-zero value to 0.
        shouldThrow<AwakerException> { codec.awake(typeOf<Float>(), "1e-50") }
        shouldThrow<AwakerException> { codec.awake(typeOf<Float>(), 1e-50) }
        shouldThrow<AwakerException> { codec.awake(typeOf<Float>(), "1e39") }
        shouldThrow<AwakerException> { codec.awake(typeOf<Float>(), "2.2250738585072014E-308") }
        codec.awake(typeOf<Float>(), 0.0) shouldEqualStrictly 0.0f
        (1.0f / (codec.awake(typeOf<Float>(), -0.0) as Float)) shouldEqualStrictly Float.NEGATIVE_INFINITY
    }

    "F6 round 2 P1: 400,000 hard-to-round strings into a List<Double> stay cheap" {
        val input = List(400_000) { "2.2250738585072014E-308" }
        codec.awake(typeOf<List<Double>>(), input) // warm-up
        val started = System.nanoTime()
        codec.awake(typeOf<List<Double>>(), input)
        val millis = (System.nanoTime() - started) / 1_000_000
        // Measured 0.2 to 0.7 us per element for plain text; the replaced rule took 22 us (9 s here). Generous bound.
        (millis < 4_000) shouldEqualStrictly true
    }

    "F6 R1-4: Number types unknown to the helper are read through their decimal text" {
        codec.awake(typeOf<Long>(), AtomicLong(5)) shouldEqualStrictly 5L
        codec.awake(typeOf<Int>(), AtomicInteger(7)) shouldEqualStrictly 7
        codec.awake(typeOf<Double>(), C10CustomNumber("2.5")) shouldEqualStrictly 2.5
        codec.awake(typeOf<Int>(), C10CustomNumber("2.0")) shouldEqualStrictly 2
        shouldThrow<AwakerException> { codec.awake(typeOf<Int>(), C10CustomNumber("2.5")) }
        shouldThrow<AwakerException> { codec.awake(typeOf<Double>(), C10CustomNumber("NaN")) }
        shouldThrow<AwakerException> { codec.awake(typeOf<Long>(), C10CustomNumber("9223372036854775808")) }
    }

    "F6 R1-5: an input of the target type is returned as the same instance" {
        val bigInt = Int.MAX_VALUE
        val boxedInt: Any = bigInt
        val boxedLong: Any = Long.MAX_VALUE
        val boxedDouble: Any = 1234.5
        val boxedFloat: Any = 1234.5f

        (codec.awake(typeOf<Int>(), boxedInt) === boxedInt) shouldEqualStrictly true
        (codec.awake(typeOf<Long>(), boxedLong) === boxedLong) shouldEqualStrictly true
        (codec.awake(typeOf<Double>(), boxedDouble) === boxedDouble) shouldEqualStrictly true
        (codec.awake(typeOf<Float>(), boxedFloat) === boxedFloat) shouldEqualStrictly true
    }

    "F6 R1-6: negative zero text keeps its sign" {
        (1.0 / (codec.awake(typeOf<Double>(), "-0.0") as Double)) shouldEqualStrictly Double.NEGATIVE_INFINITY
        (1.0f / (codec.awake(typeOf<Float>(), "-0.0") as Float)) shouldEqualStrictly Float.NEGATIVE_INFINITY
        (1.0 / (codec.awake(typeOf<Number>(), "-0.0") as Double)) shouldEqualStrictly Double.NEGATIVE_INFINITY
        (1.0 / (codec.awake(typeOf<Double>(), "0.0") as Double)) shouldEqualStrictly Double.POSITIVE_INFINITY
    }

    "F6 R1-7: a BigInteger beyond the Double range is refused before the BigDecimal conversion"
        .config(timeout = 3.seconds) {
            shouldThrow<AwakerException> { codec.awake(typeOf<Double>(), BigInteger.TWO.pow(1024)) }
            // Its decimal text alone takes far longer than the timeout to build.
            shouldThrow<AwakerException> { codec.awake(typeOf<Double>(), BigInteger.TWO.pow(20_000_000)) }
            shouldThrow<AwakerException> { codec.awake(typeOf<Float>(), BigInteger.TWO.pow(20_000_000)) }
            // A BigDecimal of millions of digits, finite in value: refused before its decimal text is built.
            shouldThrow<AwakerException> {
                codec.awake(typeOf<Double>(), BigDecimal(BigInteger.TWO.pow(20_000_000), 6_020_600))
            }
            codec.awake(typeOf<Double>(), BigInteger.TWO.pow(1023)) shouldEqualStrictly Math.pow(2.0, 1023.0)
        }

    "F6 R3-1: a BigDecimal of millions of digits into an integer target is refused before longValueExact"
        .config(timeout = 1.seconds) {
            // Each longValueExact on this value took 1 to 2 s on JDK 17; the guard answers in microseconds.
            val huge = BigDecimal(BigInteger.TWO.pow(20_000_000), 6_020_599)

            shouldThrow<AwakerException> { codec.awake(typeOf<Long>(), huge) }
            shouldThrow<AwakerException> { codec.awake(typeOf<Int>(), huge) }
            shouldThrow<AwakerException> { codec.awake(typeOf<Short>(), huge) }
        }

    // Boolean ////////////////////////////////////////////////////////////////////////////////////////////////////

    "P4A-5 P4B-4 P4B-11 P4C-6 G1, decision 2: a Boolean only from true, false and the strings \"true\", \"false\"" {
        codec.awake(typeOf<Boolean>(), true) shouldEqualStrictly true
        codec.awake(typeOf<Boolean>(), "true") shouldEqualStrictly true
        codec.awake(typeOf<Boolean>(), "false") shouldEqualStrictly false
        // Strict (decision 1, F3): refused as nullable too (was null).
        shouldThrow<AwakerException> { codec.awake(typeOf<Boolean?>(), "yes") }

        listOf<Any>("yes", "", "TRUE", "1", "0", "2147483648", "1.0", 1, 0, 1.0, 0.5, 4294967296L, Double.NaN).forEach {
            shouldThrow<AwakerException> { codec.awake(typeOf<Boolean>(), it) }
        }
    }

    // Map keys ///////////////////////////////////////////////////////////////////////////////////////////////////

    "P4C-7 P4B-8 P4A-F5 F3: distinct raw keys that awake to one key are refused" {
        // Aliases that still read as 1 after batch F6 (decision 2 refuses "1.0", " 1" and "1e0").
        val aliases = linkedMapOf("1" to "a", "+1" to "b", "01" to "c", "001" to "d")

        // Fixed in F5 (was four entries in, one out, the input order picking the winner).
        shouldThrow<AwakerException> { codec.awake(typeOf<Map<Int, String>>(), aliases) }.message shouldEqualStrictly
                "Cannot read root[key \"+1\"]: another key reads as the same key"
        // With a nullable key type an unreadable key is refused (decision 1, F3; collapsed onto null before).
        shouldThrow<AwakerException> {
            codec.awake(typeOf<Map<Int?, String>>(), linkedMapOf("x" to "a", "y" to "b"))
        }
    }

    // Cost and test defects //////////////////////////////////////////////////////////////////////////////////////

    "P4A-8 P1A-11c: the fast pass does not render map keys as text" {
        val map = (0 until 100).associate { C10Key(it) to it }

        C10_KEY_RENDERS.set(0)
        codec.slumber(typeOf<Map<C10Key, Int>>(), map)
        val renders = C10_KEY_RENDERS.get()

        // Fixed in F2: a path step keeps the key and renders it only for an error.
        renders shouldEqualStrictly 0
    }

    "F6 (ULTRA-00163) P4A cross-part note: the KClass overload awakes an Array<String> as a String array" {
        // Fixed in F5 (was a raw ClassCastException at the call site).
        val array: Array<String>? = codec.awake(Array<String>::class, listOf("a"))
        array!![0] shouldEqualStrictly "a"
        shouldThrow<AwakerException> { codec.awake(Array<String>::class, listOf(mapOf("x" to 1))) }
    }
})
