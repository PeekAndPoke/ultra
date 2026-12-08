package io.peekandpoke.ultra.slumber.builtin.primitive

import java.math.BigDecimal
import java.math.BigInteger
import java.math.MathContext
import java.math.RoundingMode

/**
 * Lossless conversions shared by the primitive awakers (ULTRA-00340 decisions 2, 3 and 5).
 *
 * Each function returns the input as the target type only when the value is kept exactly; truncation, rounding,
 * wrap-around, out-of-range values, NaN made from finite input and lenient string grammar give `null`.
 *
 * Into [Double] and [Float] one rule holds for every source type: the input's value must equal the target value
 * exactly, or equal the target's shortest decimal representation (the digits JavaScript and JDK 19+ print). The
 * target's own `toString()` is accepted as well: before JDK 19 it may print more digits than the shortest
 * (2^60 as `1.15292150460684698E18`), and Slumber writes it, e.g. as a `Map<Double, *>` key. A [Double] input stands
 * for its exact value and for its shortest decimal alike.
 */
internal object ExactNumbers {

    /** An optional sign and ASCII digits. */
    private val integerText = Regex("[+-]?[0-9]+")

    /** A plain decimal number of ASCII digits: no whitespace, hex, type suffix, `NaN` or `Infinity`. */
    private val decimalText = Regex("[+-]?([0-9]+(\\.[0-9]*)?|\\.[0-9]+)([eE][+-]?[0-9]+)?")

    /**
     * Longest numeric text parsed through [BigDecimal] or [BigInteger], whose parsing is quadratic in the length.
     * Every finite Double is exact in fewer characters, so a longer text is refused, not slowly parsed.
     */
    private const val MAX_TEXT_LENGTH = 2000

    /** Widest [BigInteger] considered for a Double or Float: anything wider is beyond `Double.MAX_VALUE`. */
    private const val MAX_BITS = 1024

    /** 2^63 as a Double: the first value above the [Long] range. */
    private const val TWO_POW_63 = 9.223372036854775807E18

    /** A finite decimal input: its [text] (for correctly rounded parsing, sign of zero kept) and its exact [value]. */
    private class Decimal(val text: String, val value: BigDecimal)

    /** The input as a [Long], or `null` when it is not an integer within the [Long] range. */
    fun toLong(data: Any?): Long? = when (data) {
        is Long -> data
        is Int -> data.toLong()
        is Short -> data.toLong()
        is Byte -> data.toLong()
        is Double -> longOf(data)
        is Float -> longOf(data.toDouble())
        is BigInteger -> if (data.bitLength() <= 63) data.toLong() else null
        is BigDecimal -> longOf(data)
        // ASCII digits only, parsed directly, never through Double: an integer above 2^53 stays exact.
        is String -> if (isAsciiInteger(data)) data.toLongOrNull() else null
        // Other Number types (AtomicLong, Decimal128, ...) through their decimal text.
        is Number -> decimalOf(data)?.let { longOf(it.value) }
        else -> null
    }

    /** The input as a [Long] within [min] and [max], or `null`. */
    fun toLongIn(data: Any?, min: Long, max: Long): Long? = toLong(data)?.takeIf { it in min..max }

    /**
     * The input as a [Double], or `null`.
     *
     * A [Double] or [Float] passes as itself, non-finite included (stored data). Any other input must give a finite
     * Double that holds it by the rule in the class KDoc.
     */
    fun toDouble(data: Any?): Double? = when (data) {
        is Double -> data
        is Float -> data.toDouble()
        is Int -> data.toDouble()
        is Short -> data.toDouble()
        is Byte -> data.toDouble()
        is Long -> data.toDouble().let { if (it < TWO_POW_63 && it.toLong() == data) it else doubleOf(decimalOf(data)) }
        else -> doubleOf(decimalOf(data))
    }

    /**
     * The input as a [Float], or `null`.
     *
     * A [Float] passes as itself; a non-finite [Double] as the same non-finite Float (stored data). Any other input
     * must give a finite Float that holds it by the rule in the class KDoc (so the Double `4.2` gives `4.2f`).
     */
    fun toFloat(data: Any?): Float? = when (data) {
        is Float -> data
        is Double -> if (data.isFinite()) floatOf(data) else data.toFloat()
        else -> floatOf(decimalOf(data))
    }

    /**
     * The input as a [Number] with its exact value: a [Number] as itself; a String as a [Long], a [BigInteger]
     * beyond the Long range, or a finite [Double] held exactly; text longer than [MAX_TEXT_LENGTH] and anything
     * else `null`.
     */
    fun toNumber(data: Any?): Number? = when (data) {
        is Number -> data
        is String -> when {
            data.length > MAX_TEXT_LENGTH -> null
            integerText.matches(data) -> data.toLongOrNull() ?: data.toBigInteger()
            else -> toDouble(data)
        }

        else -> null
    }

    /** An optional sign followed by at least one ASCII digit; [String.toLongOrNull] alone takes any Unicode digit. */
    private fun isAsciiInteger(text: String): Boolean {
        val start = if (text.startsWith('+') || text.startsWith('-')) 1 else 0
        if (text.length <= start) return false

        for (i in start until text.length) {
            if (text[i] !in '0'..'9') return false
        }

        return true
    }

    /** The decimal form of a non-floating-point input, or `null` for anything that is not a finite decimal. */
    private fun decimalOf(data: Any?): Decimal? = when (data) {
        is Double, is Float -> null
        is Long -> BigDecimal.valueOf(data).let { Decimal(it.toString(), it) }
        is Int -> BigDecimal.valueOf(data.toLong()).let { Decimal(it.toString(), it) }
        is Short -> BigDecimal.valueOf(data.toLong()).let { Decimal(it.toString(), it) }
        is Byte -> BigDecimal.valueOf(data.toLong()).let { Decimal(it.toString(), it) }
        is BigInteger -> if (data.bitLength() > MAX_BITS) null else BigDecimal(data).let { Decimal(it.toString(), it) }
        is BigDecimal -> Decimal(data.toString(), data)
        is String -> decimalOfText(data)
        is Number -> decimalOfText(data.toString())
        else -> null
    }

    private fun decimalOfText(text: String): Decimal? = when {
        text.length > MAX_TEXT_LENGTH || !decimalText.matches(text) -> null
        else -> text.toBigDecimalOrNull()?.let { Decimal(text, it) }
    }

    private fun longOf(value: Double): Long? = when {
        // NaN fails both comparisons.
        value >= -TWO_POW_63 && value < TWO_POW_63 && value % 1.0 == 0.0 -> value.toLong()
        else -> null
    }

    private fun longOf(value: BigDecimal): Long? = try {
        value.longValueExact()
    } catch (_: ArithmeticException) {
        null
    }

    private fun doubleOf(input: Decimal?): Double? {
        if (input == null) return null
        // Double.parseDouble rounds correctly; BigDecimal.doubleValue does not on every JDK.
        val d = input.text.toDouble()

        return when {
            !d.isFinite() -> null
            BigDecimal(d).compareTo(input.value) == 0 -> d
            shortestOf(d).compareTo(input.value) == 0 -> d
            BigDecimal(d.toString()).compareTo(input.value) == 0 -> d
            else -> null
        }
    }

    private fun floatOf(input: Decimal?): Float? {
        if (input == null) return null
        val f = input.text.toFloat()

        return when {
            !f.isFinite() -> null
            BigDecimal(f.toDouble()).compareTo(input.value) == 0 -> f
            shortestOf(f).compareTo(input.value) == 0 -> f
            BigDecimal(f.toString()).compareTo(input.value) == 0 -> f
            else -> null
        }
    }

    /** A finite [Double] into a [Float]: the Double stands for its exact value and for its shortest decimal. */
    private fun floatOf(value: Double): Float? {
        val f = value.toFloat()

        return when {
            !f.isFinite() -> null
            f.toDouble() == value -> f
            f.toString().toDouble() == value -> f
            else -> {
                val shortest = shortestOf(f)
                val held = shortest.compareTo(shortestOf(value)) == 0 || shortest.compareTo(BigDecimal(value)) == 0
                if (held) f else null
            }
        }
    }

    /** The shortest decimal that parses back to [value], independent of the JDK's `Double.toString`. */
    private fun shortestOf(value: Double): BigDecimal {
        if (value == 0.0) return BigDecimal.ZERO
        val exact = BigDecimal(value)

        for (digits in 1..17) {
            val candidate = exact.round(MathContext(digits, RoundingMode.HALF_EVEN))
            if (candidate.toString().toDouble() == value) return candidate
        }

        return exact
    }

    /** The shortest decimal that parses back to [value], independent of the JDK's `Float.toString`. */
    private fun shortestOf(value: Float): BigDecimal {
        if (value == 0.0f) return BigDecimal.ZERO
        val exact = BigDecimal(value.toDouble())

        for (digits in 1..9) {
            val candidate = exact.round(MathContext(digits, RoundingMode.HALF_EVEN))
            if (candidate.toString().toFloat() == value) return candidate
        }

        return exact
    }
}
