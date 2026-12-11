package io.peekandpoke.ultra.slumber.builtin.primitive

import io.peekandpoke.ultra.common.tuple
import io.peekandpoke.ultra.reflection.TypeRef
import io.peekandpoke.ultra.slumber.builtin.AwakerSpecHelper
import io.peekandpoke.ultra.slumber.builtin.SlumbererSpecHelper
import java.math.BigDecimal
import java.math.BigInteger

class ShortAwakerSpec : AwakerSpecHelper(
    type = TypeRef.Short, nonNullSamples = awakeNonNull, nullableSamples = awakeNullable
)

class ShortSlumberSpec : SlumbererSpecHelper(
    type = TypeRef.Short, nonNullSamples = slumberNonNull, nullableSamples = slumberNullable
)

/**
 * Samples that awake losslessly (ULTRA-00340 decision 2). These must be converted correctly to Short and to Short?
 */
private val awakeNonNull = listOf(
    tuple(0, 0.toShort()),
    tuple(0.toByte(), 0.toShort()),
    tuple(0.toShort(), 0.toShort()),
    tuple(0.toLong(), 0.toShort()),
    tuple(0.0, 0.toShort()),
    tuple(0.0f, 0.toShort()),
    tuple(42.0, 42.toShort()),
    tuple(BigInteger.valueOf(42), 42.toShort()),
    tuple(BigDecimal("42.00"), 42.toShort()),
    tuple(Short.MAX_VALUE, Short.MAX_VALUE),
    tuple(Short.MIN_VALUE, Short.MIN_VALUE),
    tuple("0", 0.toShort()),
    tuple("-42", (-42).toShort()),
    tuple(Short.MAX_VALUE.toString(), Short.MAX_VALUE),
    tuple(Short.MIN_VALUE.toString(), Short.MIN_VALUE)
)

/**
 * Samples that are refused. Awaking a Short must throw. Awaking a Short? must throw too; only a null gives null.
 */
private val awakeNullable = listOf(
    Short.MAX_VALUE + 1L,
    Short.MIN_VALUE - 1L,
    0.5,
    -1.5,
    Double.NaN,
    Float.NaN,
    Double.POSITIVE_INFINITY,
    BigDecimal("42.5"),
    "0.0",
    "1e1",
    " 1",
    "1 ",
    "0x10",
    "NaN",
    "12d",
    null,
    false,
    true,
    'a',
    "",
    emptyList<Any>(),
    emptyMap<Any, Any>()
)

/**
 * The slumberer does not coerce: only a Short passes, as itself.
 */
private val slumberNonNull = listOf(
    tuple(0.toShort(), 0.toShort()),
    tuple(Short.MAX_VALUE, Short.MAX_VALUE),
    tuple(Short.MIN_VALUE, Short.MIN_VALUE)
)

/**
 * Everything that is not a Short is refused by the slumberer, lossless conversions included.
 */
private val slumberNullable = listOf(
    0.toByte(),
    0.0,
    "0",
    null,
    false,
    true,
    'a',
    "",
    emptyList<Any>(),
    emptyMap<Any, Any>()
)
