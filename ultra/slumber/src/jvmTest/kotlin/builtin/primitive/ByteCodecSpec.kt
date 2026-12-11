package io.peekandpoke.ultra.slumber.builtin.primitive

import io.peekandpoke.ultra.common.tuple
import io.peekandpoke.ultra.reflection.TypeRef
import io.peekandpoke.ultra.slumber.builtin.AwakerSpecHelper
import io.peekandpoke.ultra.slumber.builtin.SlumbererSpecHelper
import java.math.BigDecimal
import java.math.BigInteger

class ByteAwakerSpec : AwakerSpecHelper(
    type = TypeRef.Byte, nonNullSamples = awakeNonNull, nullableSamples = awakeNullable
)

class ByteSlumberSpec : SlumbererSpecHelper(
    type = TypeRef.Byte, nonNullSamples = slumberNonNull, nullableSamples = slumberNullable
)

/**
 * Samples that awake losslessly (ULTRA-00340 decision 2). These must be converted correctly to Byte and to Byte?
 */
private val awakeNonNull = listOf(
    tuple(0, 0.toByte()),
    tuple(0.toByte(), 0.toByte()),
    tuple(0.toShort(), 0.toByte()),
    tuple(0.toLong(), 0.toByte()),
    tuple(0.0, 0.toByte()),
    tuple(0.0f, 0.toByte()),
    tuple(42.0, 42.toByte()),
    tuple(BigInteger.valueOf(42), 42.toByte()),
    tuple(BigDecimal("42.00"), 42.toByte()),
    tuple(Byte.MAX_VALUE, Byte.MAX_VALUE),
    tuple(Byte.MIN_VALUE, Byte.MIN_VALUE),
    tuple("0", 0.toByte()),
    tuple("-42", (-42).toByte()),
    tuple(Byte.MAX_VALUE.toString(), Byte.MAX_VALUE),
    tuple(Byte.MIN_VALUE.toString(), Byte.MIN_VALUE)
)

/**
 * Samples that are refused. Awaking a Byte must throw. Awaking a Byte? must throw too; only a null gives null.
 */
private val awakeNullable = listOf(
    (Byte.MAX_VALUE + 1),
    (Byte.MIN_VALUE - 1),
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
 * The slumberer does not coerce: only a Byte passes, as itself.
 */
private val slumberNonNull = listOf(
    tuple(0.toByte(), 0.toByte()),
    tuple(Byte.MAX_VALUE, Byte.MAX_VALUE),
    tuple(Byte.MIN_VALUE, Byte.MIN_VALUE)
)

/**
 * Everything that is not a Byte is refused by the slumberer, lossless conversions included.
 */
private val slumberNullable = listOf(
    0.toShort(),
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
