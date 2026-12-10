package io.peekandpoke.ultra.slumber.builtin.primitive

import java.math.BigDecimal
import java.math.BigInteger

/**
 * Number conversions shared by the primitive awakers (ULTRA-00340 decisions 2, 3, 5 and 33).
 *
 * Integer targets are lossless: truncation, wrap-around, out-of-range values, NaN and lenient text give `null`.
 * Floating-point targets take the nearest value; only NaN or Infinity made from finite input, overflow, a non-zero
 * value that would become 0 (underflow) and lenient text give `null`.
 */
internal object ExactNumbers {

    /** An optional sign and ASCII digits. */
    private val integerText = Regex("[+-]?[0-9]+")

    /** A plain decimal number of ASCII digits: no whitespace, hex, type suffix, `NaN` or `Infinity`. */
    private val decimalText = Regex("[+-]?([0-9]+(\\.[0-9]*)?|\\.[0-9]+)([eE][+-]?[0-9]+)?")

    /**
     * Longest text read into a Double, Float or Number: parsing [BigDecimal] and [BigInteger] text is quadratic in
     * its length, so a longer one is refused, not slowly parsed. Integer text for Byte/Short/Int/Long is linear.
     */
    private const val MAX_TEXT_LENGTH = 2000

    /** Widest [BigDecimal] unscaled value read (about [MAX_TEXT_LENGTH] digits): converting a wider one is slow. */
    private const val MAX_UNSCALED_BITS = 6640

    /** Widest [BigInteger] read into a Double or Float: anything wider is beyond `Double.MAX_VALUE`. */
    private const val MAX_BITS = 1024

    /** The texts a non-finite Double is read from, as master read and a JSON driver writes them (decision 59). */
    val nonFiniteDoubles: Map<String, Double> = mapOf(
        "NaN" to Double.NaN,
        "Infinity" to Double.POSITIVE_INFINITY,
        "-Infinity" to Double.NEGATIVE_INFINITY,
    )

    /** The texts a non-finite Float is read from (decision 59). */
    val nonFiniteFloats: Map<String, Float> = mapOf(
        "NaN" to Float.NaN,
        "Infinity" to Float.POSITIVE_INFINITY,
        "-Infinity" to Float.NEGATIVE_INFINITY,
    )

    /** 2^63 as a Double: the first value above the [Long] range. */
    private const val TWO_POW_63 = 9.223372036854775808E18

    /** The input as a [Long], or `null` when it is not an integer within the [Long] range. */
    fun toLong(data: Any?): Long? = when (data) {
        is Long -> data
        is Int -> data.toLong()
        is Short -> data.toLong()
        is Byte -> data.toLong()
        is Double -> longOf(data)
        is Float -> longOf(data.toDouble())
        is BigInteger -> if (data.bitLength() <= 63) data.toLong() else null
        is BigDecimal -> if (data.unscaledValue().bitLength() > MAX_UNSCALED_BITS) null else longOf(data)
        // ASCII digits only, parsed directly, never through Double: an integer above 2^53 stays exact.
        is String -> if (isAsciiInteger(data)) data.toLongOrNull() else null
        // Other Number types (AtomicLong, Decimal128, ...) through their decimal text.
        is Number -> textOf(data.toString())?.toBigDecimalOrNull()?.let { longOf(it) }
        else -> null
    }

    /** The input as a [Long] within [min] and [max], or `null`. */
    fun toLongIn(data: Any?, min: Long, max: Long): Long? = toLong(data)?.takeIf { it in min..max }

    /**
     * The input as the nearest [Double], or `null`.
     *
     * A [Double] or [Float] passes as itself, non-finite included (stored data). Other input is refused when it is
     * not a number or plain decimal text, or when the nearest Double is infinite or a zero made from a non-zero value.
     */
    fun toDouble(data: Any?): Double? = when (data) {
        is Double -> data
        is Float -> data.toDouble()
        is Long -> data.toDouble()
        is Int -> data.toDouble()
        is Short -> data.toDouble()
        is Byte -> data.toDouble()
        // Double.parseDouble rounds correctly; BigDecimal.doubleValue does not on every JDK.
        else -> floatingTextOf(data)?.let { text ->
            text.toDouble().takeIf { it.isFinite() && (it != 0.0 || !hasNonZeroDigit(text)) }
        }
    }

    /**
     * The input as the nearest [Float], or `null`.
     *
     * A [Float] passes as itself; a non-finite [Double] as the same non-finite Float (stored data). Other input is
     * refused as in [toDouble], with the Float range.
     */
    fun toFloat(data: Any?): Float? = when (data) {
        is Float -> data
        is Double -> when {
            !data.isFinite() -> data.toFloat()
            else -> data.toFloat().takeIf { it.isFinite() && (it != 0.0f || data == 0.0) }
        }

        is Long -> data.toFloat()
        is Int -> data.toFloat()
        is Short -> data.toFloat()
        is Byte -> data.toFloat()
        else -> floatingTextOf(data)?.let { text ->
            text.toFloat().takeIf { it.isFinite() && (it != 0.0f || !hasNonZeroDigit(text)) }
        }
    }

    /**
     * The input as a [Number]: a [Number] as itself, an integer beyond the Long range as the nearest [Double] (decision
     * 55); a String of digits as a [Long], beyond the Long range as the nearest Double; plain decimal text as the
     * nearest [Double] by [toDouble]; anything else `null`.
     */
    fun toNumber(data: Any?): Number? = when (data) {
        // Beyond the Long range: the nearest Double (decision 55).
        is BigInteger -> if (data.bitLength() > 63) toDouble(data) else data
        is Number -> data
        is String -> when {
            data.length > MAX_TEXT_LENGTH -> null
            integerText.matches(data) -> data.toLongOrNull() ?: toDouble(data)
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

    /** [text] when it is plain decimal text within [MAX_TEXT_LENGTH], else `null`. */
    private fun textOf(text: String): String? =
        text.takeIf { it.length <= MAX_TEXT_LENGTH && decimalText.matches(it) }

    /** Plain decimal text for a String, [BigInteger], [BigDecimal] or other [Number] input, or `null`. */
    private fun floatingTextOf(data: Any?): String? = when (data) {
        is String -> textOf(data)
        is BigInteger -> if (data.bitLength() > MAX_BITS) null else data.toString()
        is BigDecimal -> if (data.unscaledValue().bitLength() > MAX_UNSCALED_BITS) null else data.toString()
        is Number -> textOf(data.toString())
        else -> null
    }

    /** Whether the mantissa of decimal [text] has a non-zero digit, i.e. the value is not zero. */
    private fun hasNonZeroDigit(text: String): Boolean {
        for (c in text) {
            if (c == 'e' || c == 'E') return false
            if (c in '1'..'9') return true
        }

        return false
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
}
