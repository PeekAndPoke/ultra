package io.peekandpoke.ultra.slumber.builtin.primitive

import io.peekandpoke.ultra.common.tuple
import io.peekandpoke.ultra.reflection.TypeRef
import io.peekandpoke.ultra.slumber.builtin.AwakerSpecHelper
import io.peekandpoke.ultra.slumber.builtin.SlumbererSpecHelper
import java.math.BigDecimal
import java.math.BigInteger

class IntAwakerSpec : AwakerSpecHelper(
    type = TypeRef.Int, nonNullSamples = awakeNonNull, nullableSamples = awakeNullable
)

class IntSlumberSpec : SlumbererSpecHelper(
    type = TypeRef.Int, nonNullSamples = slumberNonNull, nullableSamples = slumberNullable
)

/**
 * Samples that awake losslessly (ULTRA-00340 decision 2). These must be converted correctly to Int and to Int?
 */
private val awakeNonNull = listOf(
    tuple(0, 0),
    tuple(0.toByte(), 0),
    tuple(0.toShort(), 0),
    tuple(0.toLong(), 0),
    tuple(0.0, 0),
    tuple(0.0f, 0),
    tuple(42.0, 42),
    tuple(BigInteger.valueOf(42), 42),
    tuple(BigDecimal("42.00"), 42),
    tuple(Int.MAX_VALUE, Int.MAX_VALUE),
    tuple(Int.MIN_VALUE, Int.MIN_VALUE),
    tuple("0", 0),
    tuple("-42", -42),
    tuple(Int.MAX_VALUE.toString(), Int.MAX_VALUE),
    tuple(Int.MIN_VALUE.toString(), Int.MIN_VALUE)
)

/**
 * Samples that are refused. Awaking an Int must throw. Awaking an Int? must throw too; only a null gives null.
 */
private val awakeNullable = listOf(
    Int.MAX_VALUE + 1L,
    Int.MIN_VALUE - 1L,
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
 * The slumberer does not coerce: only an Int passes, as itself.
 */
private val slumberNonNull = listOf(
    tuple(0, 0),
    tuple(Int.MAX_VALUE, Int.MAX_VALUE),
    tuple(Int.MIN_VALUE, Int.MIN_VALUE)
)

/**
 * Everything that is not an Int is refused by the slumberer, lossless conversions included.
 */
private val slumberNullable = listOf(
    0L,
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
