package io.peekandpoke.ultra.slumber.builtin.primitive

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.peekandpoke.ultra.common.tuple
import io.peekandpoke.ultra.reflection.TypeRef
import io.peekandpoke.ultra.slumber.Codec
import io.peekandpoke.ultra.slumber.awake
import io.peekandpoke.ultra.slumber.builtin.AwakerSpecHelper
import io.peekandpoke.ultra.slumber.builtin.SlumbererSpecHelper
import java.math.BigDecimal
import java.math.BigInteger
import kotlin.reflect.typeOf

class NumberAwakerSpec : AwakerSpecHelper(
    type = TypeRef.Number, nonNullSamples = awakeNonNull, nullableSamples = awakeNullable
)

/** The text "NaN" into a Number, checked by isNaN: `shouldBe` never equals NaN (ULTRA-00340 strict round 4, S4-1). */
class NumberAwakerNaNSpec : StringSpec({
    "Awaking a kotlin.Number and a kotlin.Number? from 'NaN' (kotlin.String) gives NaN" {
        (Codec.default.awake(typeOf<Number>(), "NaN") as Double).isNaN() shouldBe true
        (Codec.default.awake(typeOf<Number?>(), "NaN") as Double).isNaN() shouldBe true
    }
})

class NumberSlumberSpec : SlumbererSpecHelper(
    type = TypeRef.Number, nonNullSamples = slumberNonNull, nullableSamples = slumberNullable
)

/**
 * Samples that awake losslessly (ULTRA-00340 decision 2). These must be converted correctly to Number and to Number?
 */
private val awakeNonNull = listOf(
    // The non-finite texts, exactly (ULTRA-00340 decisions 3, 59; master read them).
    tuple("Infinity", Double.POSITIVE_INFINITY),
    tuple("-Infinity", Double.NEGATIVE_INFINITY),
    tuple(0, 0),
    tuple(0.toByte(), 0.toByte()),
    tuple(0.toShort(), 0.toShort()),
    tuple(0L, 0L),
    tuple(0.0, 0.0),
    tuple(0.0f, 0.0f),
    tuple(BigInteger.TWO.pow(62), BigInteger.TWO.pow(62)),
    // Beyond the Long range: the nearest Double (ULTRA-00340 decision 55).
    tuple(BigInteger.TWO.pow(64), 1.8446744073709552E19),
    tuple("18446744073709551616", 1.8446744073709552E19),
    tuple(BigDecimal("0.10"), BigDecimal("0.10")),
    tuple("0", 0L),
    tuple("9007199254740993", 9007199254740993L),
    tuple("0.0", 0.0),
    tuple("4.5", 4.5)
)

/**
 * Samples that are refused. Awaking a Number must throw. Awaking a Number? must throw too; only a null gives null.
 */
private val awakeNullable = listOf(
    "1e999",
    "0x10",
    " 1",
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
 * The slumberer does not coerce: only a Number passes, as itself.
 */
private val slumberNonNull = listOf(
    tuple(0, 0),
    tuple(0L, 0L),
    tuple(0.5, 0.5),
    tuple(BigInteger.TWO.pow(64), BigInteger.TWO.pow(64))
)

/**
 * Everything that is not a Number is refused by the slumberer, lossless conversions included.
 */
private val slumberNullable = listOf(
    "0",
    null,
    false,
    true,
    'a',
    "",
    emptyList<Any>(),
    emptyMap<Any, Any>()
)
