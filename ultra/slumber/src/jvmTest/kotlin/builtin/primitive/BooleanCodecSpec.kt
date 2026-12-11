package io.peekandpoke.ultra.slumber.builtin.primitive

import io.peekandpoke.ultra.common.tuple
import io.peekandpoke.ultra.reflection.TypeRef
import io.peekandpoke.ultra.slumber.builtin.AwakerSpecHelper
import io.peekandpoke.ultra.slumber.builtin.SlumbererSpecHelper

class BooleanAwakerSpec : AwakerSpecHelper(
    type = TypeRef.Boolean, nonNullSamples = awakeNonNull, nullableSamples = awakeNullable
)

class BooleanSlumberSpec : SlumbererSpecHelper(
    type = TypeRef.Boolean, nonNullSamples = slumberNonNull, nullableSamples = slumberNullable
)

/**
 * Samples that awake losslessly (ULTRA-00340 decision 2). These must be converted correctly to Boolean and to Boolean?
 */
private val awakeNonNull = listOf(
    tuple(true, true),
    tuple(false, false),
    tuple("true", true),
    tuple("false", false)
)

/**
 * Samples that are refused. Awaking a Boolean must throw. Awaking a Boolean? must throw too; only a null gives null.
 */
private val awakeNullable = listOf(
    0,
    1,
    2,
    0.0,
    1.0,
    1.1,
    4294967296L,
    Double.NaN,
    "0",
    "1",
    "TRUE",
    "False",
    "yes",
    "stuff",
    "",
    'a',
    emptyList<Any>(),
    emptyMap<Any, Any>(),
    null
)

/**
 * The slumberer does not coerce: only a Boolean passes, as itself.
 */
private val slumberNonNull = listOf(
    tuple(true, true),
    tuple(false, false)
)

/**
 * Everything that is not a Boolean is refused by the slumberer, lossless conversions included.
 */
private val slumberNullable = listOf(
    "true",
    "false",
    1,
    0,
    null,
    'a',
    emptyList<Any>(),
    emptyMap<Any, Any>()
)
