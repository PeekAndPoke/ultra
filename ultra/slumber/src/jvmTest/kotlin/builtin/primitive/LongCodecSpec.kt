package io.peekandpoke.ultra.slumber.builtin.primitive

import io.peekandpoke.ultra.common.tuple
import io.peekandpoke.ultra.reflection.TypeRef
import io.peekandpoke.ultra.slumber.builtin.AwakerSpecHelper
import io.peekandpoke.ultra.slumber.builtin.SlumbererSpecHelper
import java.math.BigDecimal
import java.math.BigInteger

class LongAwakerSpec : AwakerSpecHelper(
    type = TypeRef.Long, nonNullSamples = awakeNonNull, nullableSamples = awakeNullable
)

class LongSlumberSpec : SlumbererSpecHelper(
    type = TypeRef.Long, nonNullSamples = slumberNonNull, nullableSamples = slumberNullable
)

/**
 * Samples that awake losslessly (ULTRA-00340 decision 2). These must be converted correctly to Long and to Long?
 */
private val awakeNonNull = listOf(
    tuple(0, 0L),
    tuple(0.toByte(), 0L),
    tuple(0.toShort(), 0L),
    tuple(0.0, 0L),
    tuple(0.0f, 0L),
    tuple(42.0, 42L),
    tuple(-9.223372036854775808E18, Long.MIN_VALUE),
    tuple(BigInteger.valueOf(42), 42L),
    tuple(BigDecimal("42.00"), 42L),
    tuple(Long.MAX_VALUE, Long.MAX_VALUE),
    tuple(Long.MIN_VALUE, Long.MIN_VALUE),
    tuple("0", 0L),
    tuple("9007199254740993", 9007199254740993L),
    tuple(Long.MAX_VALUE.toString(), Long.MAX_VALUE),
    tuple(Long.MIN_VALUE.toString(), Long.MIN_VALUE)
)

/**
 * Samples that are refused. Awaking a Long must throw. Awaking a Long? must throw too; only a null gives null.
 */
private val awakeNullable = listOf(
    Long.MAX_VALUE.toString() + "0",
    "9223372036854775808",
    9.223372036854775808E18,
    BigInteger.TWO.pow(63),
    Long.MIN_VALUE.toString() + "0",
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
 * The slumberer does not coerce: only a Long passes, as itself.
 */
private val slumberNonNull = listOf(
    tuple(0L, 0L),
    tuple(Long.MAX_VALUE, Long.MAX_VALUE),
    tuple(Long.MIN_VALUE, Long.MIN_VALUE)
)

/**
 * Everything that is not a Long is refused by the slumberer, lossless conversions included.
 */
private val slumberNullable = listOf(
    0,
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
