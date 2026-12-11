package io.peekandpoke.ultra.slumber.builtin.primitive

import io.peekandpoke.ultra.common.tuple
import io.peekandpoke.ultra.reflection.TypeRef
import io.peekandpoke.ultra.slumber.builtin.AwakerSpecHelper
import io.peekandpoke.ultra.slumber.builtin.SlumbererSpecHelper

class StringAwakerSpec : AwakerSpecHelper(
    type = TypeRef.String, nonNullSamples = awakeNonNull, nullableSamples = awakeNullable
)

class StringSlumberSpec : SlumbererSpecHelper(
    type = TypeRef.String, nonNullSamples = slumberNonNull, nullableSamples = slumberNullable
)

/**
 * Samples that awake losslessly (ULTRA-00340 decision 2). These must be converted correctly to String and to String?
 */
private val awakeNonNull = listOf(
    tuple(0, "0"),
    tuple(0.toByte(), "0"),
    tuple(0.toShort(), "0"),
    tuple(0L, "0"),
    tuple(0.0, "0.0"),
    tuple(0.1, "0.1"),
    tuple(0.0f, "0.0"),
    tuple(0.1f, "0.1"),
    tuple(1e21, "1.0E21"),
    tuple(true, "true"),
    tuple(false, "false"),
    tuple('c', "c"),
    tuple("", ""),
    tuple(" ", " "),
    tuple("abc", "abc")
)

/**
 * Samples that are refused. Awaking a String must throw. Awaking a String? must throw too; only a null gives null.
 */
private val awakeNullable = listOf(
    null,
    emptyList<Any>(),
    emptyMap<Any, Any>()
)

/**
 * The slumberer does not coerce: only a String passes, as itself.
 */
private val slumberNonNull = listOf(
    tuple("", ""),
    tuple("abc", "abc")
)

/**
 * Everything that is not a String is refused by the slumberer, lossless conversions included.
 */
private val slumberNullable = listOf(
    0,
    0.0,
    true,
    'c',
    null,
    emptyList<Any>(),
    emptyMap<Any, Any>()
)
