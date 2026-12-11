package io.peekandpoke.ultra.slumber.builtin.primitive

import io.peekandpoke.ultra.common.tuple
import io.peekandpoke.ultra.reflection.TypeRef
import io.peekandpoke.ultra.slumber.builtin.AwakerSpecHelper
import io.peekandpoke.ultra.slumber.builtin.SlumbererSpecHelper

class CharAwakerSpec : AwakerSpecHelper(
    type = TypeRef.Char, nonNullSamples = awakeNonNull, nullableSamples = awakeNullable
)

class CharSlumberSpec : SlumbererSpecHelper(
    type = TypeRef.Char, nonNullSamples = slumberNonNull, nullableSamples = slumberNullable
)

/**
 * Samples that awake losslessly (ULTRA-00340 decision 2). These must be converted correctly to Char and to Char?
 */
private val awakeNonNull = listOf(
    tuple('a', 'a'),
    tuple('b', 'b'),
    tuple("x", 'x'),
    tuple(" ", ' ')
)

/**
 * Samples that are refused. Awaking a Char must throw. Awaking a Char? must throw too; only a null gives null.
 */
private val awakeNullable = listOf(
    "true",
    "stuff",
    "ab",
    "",
    0,
    97,
    null,
    false,
    true,
    emptyList<Any>(),
    emptyMap<Any, Any>()
)

/**
 * The slumberer does not coerce: only a Char passes, as itself.
 */
private val slumberNonNull = listOf(
    tuple('a', 'a')
)

/**
 * Everything that is not a Char is refused by the slumberer, lossless conversions included.
 */
private val slumberNullable = listOf(
    "a",
    97,
    null,
    false,
    emptyList<Any>(),
    emptyMap<Any, Any>()
)
