package io.peekandpoke.ultra.slumber.builtin.primitive

import java.math.BigDecimal
import java.math.BigInteger

/**
 * Lossless conversions shared by the primitive awakers (ULTRA-00340 decisions 2, 3 and 5).
 *
 * Each function returns the input as the target type only when the value is kept exactly; truncation, rounding,
 * wrap-around, out-of-range values, NaN made from finite input and lenient string grammar give `null`.
 */
internal object ExactNumbers {

    /** An optional sign and decimal digits: what [String.toLongOrNull] accepts. */
    private val integerText = Regex("[+-]?[0-9]+")

    /** A plain decimal number: no whitespace, hex, type suffix, `NaN` or `Infinity`. */
    private val decimalText = Regex("[+-]?([0-9]+(\\.[0-9]*)?|\\.[0-9]+)([eE][+-]?[0-9]+)?")

    /**
     * Longest numeric text parsed through [BigDecimal] or [BigInteger], whose parsing is quadratic in the length.
     * Every finite Double is exact in fewer characters, so a longer text is refused, not slowly parsed.
     */
    private const val MAX_TEXT_LENGTH = 2000

    /** 2^63 as a Double: the first value above the [Long] range. */
    private const val TWO_POW_63 = 9.223372036854775807E18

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
        // Never through Double: an integer above 2^53 stays exact.
        is String -> data.toLongOrNull()
        else -> null
    }

    /** The input as a [Long] within [min] and [max], or `null`. */
    fun toLongIn(data: Any?, min: Long, max: Long): Long? = toLong(data)?.takeIf { it in min..max }

    /**
     * The input as a [Double], or `null`.
     *
     * A [Double] or [Float] passes as itself, non-finite included (stored data). Any other input must be finite and
     * held exactly, as the binary value or as the Double's shortest decimal text.
     */
    fun toDouble(data: Any?): Double? = when (data) {
        is Double -> data
        is Float -> data.toDouble()
        is Int -> data.toDouble()
        is Short -> data.toDouble()
        is Byte -> data.toDouble()
        is Long -> data.toDouble().takeIf { it < TWO_POW_63 && it.toLong() == data }
        is BigInteger -> doubleOf(BigDecimal(data))
        is BigDecimal -> doubleOf(data)
        is String -> when {
            data.length > MAX_TEXT_LENGTH || !decimalText.matches(data) -> null
            else -> data.toBigDecimalOrNull()?.let { doubleOf(it) }
        }
        else -> null
    }

    /**
     * The input as a [Float], or `null`.
     *
     * A [Float] passes as itself; a non-finite [Double] as the same non-finite Float (stored data). Any other input
     * must be finite and become a finite Float that holds it exactly, as the binary value or as the Float's shortest
     * decimal text (so the Double `4.2` read from JSON gives `4.2f`).
     */
    fun toFloat(data: Any?): Float? = when (data) {
        is Float -> data
        is Double -> if (data.isFinite()) floatOf(data) else data.toFloat()
        else -> toDouble(data)?.let { floatOf(it) }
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

    private fun doubleOf(value: BigDecimal): Double? {
        val d = value.toDouble()

        return when {
            !d.isFinite() -> null
            BigDecimal(d).compareTo(value) == 0 -> d
            BigDecimal(d.toString()).compareTo(value) == 0 -> d
            else -> null
        }
    }

    private fun floatOf(value: Double): Float? {
        val f = value.toFloat()

        return when {
            !f.isFinite() -> null
            f.toDouble() == value -> f
            f.toString().toDouble() == value -> f
            else -> null
        }
    }
}
