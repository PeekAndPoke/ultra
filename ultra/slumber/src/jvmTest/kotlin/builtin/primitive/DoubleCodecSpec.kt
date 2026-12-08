package io.peekandpoke.ultra.slumber.builtin.primitive

import io.peekandpoke.ultra.common.tuple
import io.peekandpoke.ultra.reflection.TypeRef
import io.peekandpoke.ultra.slumber.builtin.AwakerSpecHelper
import io.peekandpoke.ultra.slumber.builtin.SlumbererSpecHelper

import java.math.BigDecimal
import java.math.BigInteger

class DoubleAwakerSpec : AwakerSpecHelper(
    type = TypeRef.Double, nonNullSamples = awakeNonNull, nullableSamples = awakeNullable
)

class DoubleSlumberSpec : SlumbererSpecHelper(
    type = TypeRef.Double, nonNullSamples = slumberNonNull, nullableSamples = slumberNullable
)

/**
 * Samples that awake losslessly (ULTRA-00340 decision 2). These must be converted correctly to Double and to Double?
 */
private val awakeNonNull = listOf(
    tuple(0, 0.0),
    tuple(0.toByte(), 0.0),
    tuple(0.toShort(), 0.0),
    tuple(0L, 0.0),
    tuple(9007199254740992L, 9.007199254740992E15),
    tuple(0.0, 0.0),
    tuple(0.0f, 0.0),
    tuple(0.1f, 0.1f.toDouble()),
    tuple(Double.MAX_VALUE, Double.MAX_VALUE),
    tuple(Double.MIN_VALUE, Double.MIN_VALUE),
    tuple(BigDecimal("0.1"), 0.1),
    tuple(BigInteger.valueOf(42), 42.0),
    tuple("0", 0.0),
    tuple("0.0", 0.0),
    tuple("-1.5e3", -1500.0),
    tuple(Double.MAX_VALUE.toString(), Double.MAX_VALUE),
    tuple(Double.MIN_VALUE.toString(), Double.MIN_VALUE)
)

/**
 * Samples that are refused. Awaking a Double must throw. Awaking a Double? must give null.
 */
private val awakeNullable = listOf(
    9007199254740993L,
    Long.MAX_VALUE,
    BigDecimal("1e999"),
    BigDecimal("0.10000000000000000001"),
    "NaN",
    "Infinity",
    "-Infinity",
    "1e999",
    "0x1p4",
    "1.5d",
    " 1.5",
    "a1",
    "1a",
    null,
    false,
    true,
    'a',
    "",
    emptyList<Any>(),
    emptyMap<Any, Any>()
)

/**
 * The slumberer does not coerce: only a Double passes, as itself.
 */
private val slumberNonNull = listOf(
    tuple(0.0, 0.0),
    tuple(Double.MAX_VALUE, Double.MAX_VALUE),
    tuple(Double.MIN_VALUE, Double.MIN_VALUE)
)

/**
 * Everything that is not a Double is refused by the slumberer, lossless conversions included.
 */
private val slumberNullable = listOf(
    0,
    0.0f,
    "0",
    null,
    false,
    true,
    'a',
    "",
    emptyList<Any>(),
    emptyMap<Any, Any>()
)
