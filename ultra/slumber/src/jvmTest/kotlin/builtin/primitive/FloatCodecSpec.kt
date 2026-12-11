package io.peekandpoke.ultra.slumber.builtin.primitive

import io.peekandpoke.ultra.common.tuple
import io.peekandpoke.ultra.reflection.TypeRef
import io.peekandpoke.ultra.slumber.builtin.AwakerSpecHelper
import io.peekandpoke.ultra.slumber.builtin.SlumbererSpecHelper

class FloatAwakerSpec : AwakerSpecHelper(
    type = TypeRef.Float, nonNullSamples = awakeNonNull, nullableSamples = awakeNullable
)

class FloatSlumberSpec : SlumbererSpecHelper(
    type = TypeRef.Float, nonNullSamples = slumberNonNull, nullableSamples = slumberNullable
)

/**
 * Samples that awake to the nearest value (ULTRA-00340 decision 33). These must be converted correctly to Float
 * and to Float?
 */
private val awakeNonNull = listOf(
    // The non-finite texts, exactly (ULTRA-00340 decision 59).
    tuple("Infinity", Float.POSITIVE_INFINITY),
    tuple("-Infinity", Float.NEGATIVE_INFINITY),
    tuple(0, 0f),
    tuple(0.toByte(), 0f),
    tuple(0.toShort(), 0f),
    tuple(0L, 0f),
    tuple(16777216, 16777216f),
    tuple(16777217, 16777216f),
    tuple(0.123456789, 0.12345679f),
    tuple(0.30000000000000004, 0.3f),
    tuple(0.0, 0f),
    tuple(4.2, 4.2f),
    tuple(4.2f.toDouble(), 4.2f),
    tuple(0.0f, 0f),
    tuple(Float.MAX_VALUE, Float.MAX_VALUE),
    tuple(Float.MIN_VALUE, Float.MIN_VALUE),
    tuple("0", 0f),
    tuple("0.0", 0f),
    tuple(Float.MAX_VALUE.toString(), Float.MAX_VALUE),
    tuple(Float.MIN_VALUE.toString(), Float.MIN_VALUE)
)

/**
 * Samples that are refused. Awaking a Float must throw. Awaking a Float? must throw too; only a null gives null.
 */
private val awakeNullable = listOf(
    "nan",
    "+Infinity",
    Double.MAX_VALUE,
    1e39,
    1e-50,
    "1e39",
    "1.5f",
    null,
    false,
    true,
    'a',
    "",
    emptyList<Any>(),
    emptyMap<Any, Any>()
)

/**
 * The slumberer does not coerce: only a Float passes, as itself.
 */
private val slumberNonNull = listOf(
    tuple(0f, 0f),
    tuple(Float.MAX_VALUE, Float.MAX_VALUE),
    tuple(Float.MIN_VALUE, Float.MIN_VALUE)
)

/**
 * Everything that is not a Float is refused by the slumberer, lossless conversions included.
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
