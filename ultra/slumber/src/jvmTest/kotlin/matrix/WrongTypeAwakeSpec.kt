package io.peekandpoke.ultra.slumber.matrix

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.peekandpoke.ultra.common.model.Redacted
import io.peekandpoke.ultra.datetime.MpInstant
import io.peekandpoke.ultra.datetime.MpLocalDate
import io.peekandpoke.ultra.datetime.MpLocalDateTime
import io.peekandpoke.ultra.datetime.MpLocalTime
import io.peekandpoke.ultra.datetime.MpTimezone
import io.peekandpoke.ultra.datetime.MpZonedDateTime
import io.peekandpoke.ultra.slumber.AwakerException
import io.peekandpoke.ultra.slumber.Codec
import io.peekandpoke.ultra.slumber.slumber
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.math.BigDecimal
import java.math.BigInteger
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Date
import kotlin.reflect.KClass
import kotlin.reflect.typeOf
import kotlin.time.Duration
import kotlinx.datetime.LocalDate as KxLocalDate
import kotlinx.datetime.LocalDateTime as KxLocalDateTime

/** The wrong-typed (and numeric-edge) inputs every builtin type is awoken from. */
enum class Probe(val label: String, val value: Any) {
    Text("\"abc\"", "abc"),
    NumericText("\"42\"", "42"),
    EmptyText("\"\"", ""),
    IntNumber("42", 42),
    DoubleNumber("4.2", 4.2),
    NaN("NaN", Double.NaN),
    Bool("true", true),
    ListOfText("[\"abc\"]", listOf("abc")),
    MapOfText("{x: \"abc\"}", mapOf("x" to "abc")),
    MapWithIntKey("{1: \"abc\"}", mapOf(1 to "abc")),
    DoubleMax("Double.MAX_VALUE", Double.MAX_VALUE),
    TwoPow63("2^63 as Double", 9.223372036854775807E18),
    TwoPow32("2^32 as Long", 4_294_967_296L),
    BigLongText("\"9007199254740993\"", "9007199254740993"),
    TsNaN("{ts: NaN, timezone: \"UTC\"}", mapOf("ts" to Double.NaN, "timezone" to "UTC")),
}

/** What awaking a [Probe] does, as the non-null type, the nullable type and an optional field. */
sealed interface Wt {
    /** Refused: [AwakerException] as non-null, null as nullable, the default as an optional field. */
    data object Rejects : Wt

    /** Refused below the root: [AwakerException] as non-null AND as nullable; the default as an optional field. */
    data object RejectsNested : Wt

    /** Accepted as [value], for the non-null and the nullable type alike. */
    data class Gives(val value: Any?) : Wt

    /** A raw [type] escapes, past the nullable type and past an optional field's fallback. */
    data class Raw(val type: KClass<out Throwable>) : Wt
}

/** A deviation from [Wt.Rejects], marked with finding [ids]. */
class Dev(val outcome: Wt, val ids: String)

private fun gives(value: Any?, ids: String = "") = Dev(Wt.Gives(value), ids)
private fun rejectsNested(ids: String = "") = Dev(Wt.RejectsNested, ids)
private fun raw(type: KClass<out Throwable>, ids: String = "") = Dev(Wt.Raw(type), ids)

/** Every probe [block] gives, with [ids]. */
private fun allProbes(ids: String, block: (Probe) -> Any?): Map<Probe, Dev> =
    Probe.entries.associateWith { gives(block(it), ids) }

private val listAndMapProbes = listOf(Probe.ListOfText, Probe.MapOfText, Probe.MapWithIntKey, Probe.TsNaN)

/** What the String awaker makes of each scalar probe; lists and maps it refuses. */
private val stringCoercions: Map<Probe, String> = mapOf(
    Probe.Text to "abc",
    Probe.NumericText to "42",
    Probe.EmptyText to "",
    Probe.IntNumber to "42",
    Probe.DoubleNumber to "4.2",
    Probe.NaN to "NaN",
    Probe.Bool to "true",
    Probe.DoubleMax to "1.7976931348623157E308",
    Probe.TwoPow63 to "9.223372036854776E18",
    Probe.TwoPow32 to "4294967296",
    Probe.BigLongText to "9007199254740993",
)

/** What the kotlinx JSON awakers make of each scalar probe. */
private val jsonScalars: Map<Probe, JsonPrimitive> = mapOf(
    Probe.Text to JsonPrimitive("abc"),
    Probe.NumericText to JsonPrimitive("42"),
    Probe.EmptyText to JsonPrimitive(""),
    Probe.IntNumber to JsonPrimitive(42),
    Probe.DoubleNumber to JsonPrimitive(4.2),
    Probe.NaN to JsonPrimitive(Double.NaN),
    Probe.Bool to JsonPrimitive(true),
    Probe.DoubleMax to JsonPrimitive(Double.MAX_VALUE),
    Probe.TwoPow63 to JsonPrimitive(9.223372036854775807E18),
    Probe.TwoPow32 to JsonPrimitive(4_294_967_296L),
    Probe.BigLongText to JsonPrimitive("9007199254740993"),
)

private val jsonTsNaN = JsonObject(mapOf("ts" to JsonPrimitive(Double.NaN), "timezone" to JsonPrimitive("UTC")))

/** A `ts` of NaN reads as 0, i.e. 1970-01-01 (the `ts` row of the ULTRA-00211 ledger). */
private const val TS_NAN = "ts-NaN (ULTRA-00211)"

/**
 * Per matrix row, every probe whose outcome is not [Wt.Rejects]. A row with an empty map refuses every probe.
 * Ids as in [matrixRows]; a pinned defect is today's behaviour, not the wanted one.
 */
val wrongTyped: Map<String, Map<Probe, Dev>> = mapOf(
    // Primitives /////////////////////////////////////////////////////////////////////////////////////////
    "Boolean" to mapOf(
        Probe.Text to gives(false, "G1"),
        Probe.NumericText to gives(true),
        Probe.EmptyText to gives(false, "G1"),
        Probe.IntNumber to gives(true),
        Probe.DoubleNumber to gives(true),
        Probe.NaN to gives(false, "A-5"),
        Probe.Bool to gives(true),
        Probe.DoubleMax to gives(true),
        Probe.TwoPow63 to gives(true),
        Probe.TwoPow32 to gives(false, "G1"),
        Probe.BigLongText to gives(false, "G1"),
    ),
    "Byte" to mapOf(
        Probe.NumericText to gives(42.toByte()),
        Probe.IntNumber to gives(42.toByte()),
        Probe.DoubleNumber to gives(4.toByte(), "G5"),
        Probe.NaN to gives(0.toByte(), "G2"),
    ),
    "Short" to mapOf(
        Probe.NumericText to gives(42.toShort()),
        Probe.IntNumber to gives(42.toShort()),
        Probe.DoubleNumber to gives(4.toShort(), "G5"),
        Probe.NaN to gives(0.toShort(), "G2"),
    ),
    "Int" to mapOf(
        Probe.NumericText to gives(42),
        Probe.IntNumber to gives(42),
        Probe.DoubleNumber to gives(4, "G5"),
        Probe.NaN to gives(0, "G2"),
    ),
    "Long" to mapOf(
        Probe.NumericText to gives(42L),
        Probe.IntNumber to gives(42L),
        Probe.DoubleNumber to gives(4L, "G5"),
        Probe.TwoPow63 to gives(Long.MAX_VALUE, "G3"),
        Probe.TwoPow32 to gives(4_294_967_296L),
        Probe.BigLongText to gives(9_007_199_254_740_992L, "G3"),
    ),
    "Float" to mapOf(
        Probe.NumericText to gives(42f),
        Probe.IntNumber to gives(42f),
        Probe.DoubleNumber to gives(4.2f),
        Probe.NaN to gives(Float.NaN),
        Probe.DoubleMax to gives(Float.POSITIVE_INFINITY, "G4"),
        Probe.TwoPow63 to gives(9.223372E18f),
        Probe.TwoPow32 to gives(4.2949673E9f),
        Probe.BigLongText to gives(9.0071993E15f),
    ),
    "Double" to mapOf(
        Probe.NumericText to gives(42.0),
        Probe.IntNumber to gives(42.0),
        Probe.DoubleNumber to gives(4.2),
        Probe.NaN to gives(Double.NaN),
        Probe.DoubleMax to gives(Double.MAX_VALUE),
        Probe.TwoPow63 to gives(9.223372036854776E18),
        Probe.TwoPow32 to gives(4.294967296E9),
        Probe.BigLongText to gives(9.007199254740992E15),
    ),
    // The first character of any non-empty string; the rest is dropped (as its KDoc says).
    "Char" to mapOf(
        Probe.Text to gives('a'),
        Probe.NumericText to gives('4'),
        Probe.BigLongText to gives('9'),
    ),
    "String" to stringCoercions.mapValues { (_, v) -> gives(v) },
    // A numeric string is always a Double (G5, F9 in ULTRA-00163), whatever its digits.
    "Number" to mapOf(
        Probe.NumericText to gives(42.0, "G5"),
        Probe.IntNumber to gives(42),
        Probe.DoubleNumber to gives(4.2),
        Probe.NaN to gives(Double.NaN),
        Probe.DoubleMax to gives(Double.MAX_VALUE),
        Probe.TwoPow63 to gives(9.223372036854776E18),
        Probe.TwoPow32 to gives(4_294_967_296L),
        Probe.BigLongText to gives(9.007199254740992E15, "G5"),
    ),
    // Any, Serializable, Unit ///////////////////////////////////////////////////////////////////////////////
    "Any" to allProbes("") { it.value },
    "Serializable" to allProbes("") { it.value },
    "Unit" to allProbes("C6") { null },
    // kotlinx JSON ///////////////////////////////////////////////////////////////////////////////////////////
    "JsonElement" to jsonScalars.mapValues { (_, v) -> gives(v) } + mapOf(
        Probe.ListOfText to gives(JsonArray(listOf(JsonPrimitive("abc")))),
        Probe.MapOfText to gives(JsonObject(mapOf("x" to JsonPrimitive("abc")))),
        Probe.MapWithIntKey to raw(ClassCastException::class, "I2"),
        Probe.TsNaN to gives(jsonTsNaN),
    ),
    "JsonObject" to mapOf(
        Probe.MapOfText to gives(JsonObject(mapOf("x" to JsonPrimitive("abc")))),
        Probe.MapWithIntKey to raw(ClassCastException::class, "I2"),
        Probe.TsNaN to gives(jsonTsNaN),
    ),
    "JsonArray" to mapOf(Probe.ListOfText to gives(JsonArray(listOf(JsonPrimitive("abc"))))),
    "JsonPrimitive" to jsonScalars.mapValues { (_, v) -> gives(v) },
    // Anything at all awakes to JsonNull.
    "JsonNull" to allProbes("A-3") { JsonNull },
    // Collections ////////////////////////////////////////////////////////////////////////////////////////////
    "List" to mapOf(Probe.ListOfText to rejectsNested()),
    "Iterable" to mapOf(Probe.ListOfText to rejectsNested()),
    "Set" to mapOf(Probe.ListOfText to gives(setOf("abc"))),
    "Map" to mapOf(
        Probe.MapOfText to rejectsNested(),
        Probe.MapWithIntKey to rejectsNested(),
        Probe.TsNaN to rejectsNested(),
    ),
    "Array" to mapOf(Probe.ListOfText to gives(arrayOf("abc"))),
    "BooleanArray" to mapOf(Probe.ListOfText to gives(booleanArrayOf(false), "G1")),
    "ByteArray" to mapOf(Probe.ListOfText to rejectsNested()),
    "CharArray" to mapOf(Probe.ListOfText to gives(charArrayOf('a'))),
    "ShortArray" to mapOf(Probe.ListOfText to rejectsNested()),
    "IntArray" to mapOf(Probe.ListOfText to rejectsNested()),
    "LongArray" to mapOf(Probe.ListOfText to rejectsNested()),
    "FloatArray" to mapOf(Probe.ListOfText to rejectsNested()),
    "DoubleArray" to mapOf(Probe.ListOfText to rejectsNested()),
    // Objects ////////////////////////////////////////////////////////////////////////////////////////////////
    "Enum" to emptyMap(),
    "EnumWithBody" to emptyMap(),
    "Object" to allProbes("D7") { MxObject },
    "DataClass" to mapOf(Probe.MapOfText to rejectsNested()),
    // Any Map makes an instance: a no-arg class has no parameters to miss, and unknown keys are ignored.
    "NoArgClass" to listOf(Probe.MapOfText, Probe.MapWithIntKey, Probe.TsNaN).associateWith { gives(MxNoArg()) },
    "SealedParent" to emptyMap(),
    // The inner awaker is non-null even for a nullable use site: unreadable input throws, never null (A-4).
    "ValueClass" to stringCoercions.mapValues { (_, v) -> gives(MxVc(v)) } +
            listAndMapProbes.associateWith { rejectsNested("A-4") },
    "Redacted" to stringCoercions.mapValues { (_, v) -> gives(Redacted(v)) } +
            listAndMapProbes.associateWith { rejectsNested("A-4") },
    // java.util and java.time ////////////////////////////////////////////////////////////////////////////////
    "j.u.Date" to mapOf(Probe.TsNaN to gives(Date(0), TS_NAN)),
    "j.t.LocalDate" to mapOf(Probe.TsNaN to gives(LocalDate.of(1970, 1, 1), TS_NAN)),
    "j.t.LocalDateTime" to mapOf(Probe.TsNaN to gives(LocalDateTime.of(1970, 1, 1, 0, 0), TS_NAN)),
    "j.t.LocalTime" to mapOf(
        Probe.IntNumber to gives(LocalTime.of(0, 0, 42)),
        Probe.DoubleNumber to gives(LocalTime.of(0, 0, 4), "G5"),
        Probe.NaN to gives(LocalTime.of(0, 0), "A-5"),
    ),
    "j.t.Instant" to mapOf(Probe.TsNaN to gives(Instant.EPOCH, TS_NAN)),
    "j.t.ZonedDateTime" to mapOf(
        Probe.TsNaN to gives(ZonedDateTime.ofInstant(Instant.EPOCH, ZoneId.of("UTC")), TS_NAN),
    ),
    "j.t.ZoneId" to emptyMap(),
    // There is no awaker at all, so the IllegalStateException escapes even an optional field.
    "j.t.ZoneOffset" to Probe.entries.associateWith { raw(IllegalStateException::class, "H4") },
    // kotlinx.datetime ///////////////////////////////////////////////////////////////////////////////////////
    "kx.LocalDate" to mapOf(Probe.TsNaN to gives(KxLocalDate(1970, 1, 1), TS_NAN)),
    "kx.LocalDateTime" to mapOf(Probe.TsNaN to gives(KxLocalDateTime(1970, 1, 1, 0, 0), TS_NAN)),
    // ultra.datetime (Mp) ////////////////////////////////////////////////////////////////////////////////////
    "MpInstant" to mapOf(Probe.TsNaN to gives(MpInstant.fromEpochMillis(0), TS_NAN)),
    "MpLocalDate" to mapOf(Probe.TsNaN to gives(MpLocalDate.of(1970, 1, 1), TS_NAN)),
    "MpLocalDateTime" to mapOf(Probe.TsNaN to gives(MpLocalDateTime.of(1970, 1, 1), TS_NAN)),
    // Any number wraps into the day (H2: no range validation).
    "MpLocalTime" to mapOf(
        Probe.IntNumber to gives(MpLocalTime.ofMilliSeconds(42)),
        Probe.DoubleNumber to gives(MpLocalTime.ofMilliSeconds(4), "G5"),
        Probe.NaN to gives(MpLocalTime.ofMilliSeconds(0), "A-5"),
        Probe.DoubleMax to gives(MpLocalTime.of(7, 12, 55, 807), "H2"),
        Probe.TwoPow63 to gives(MpLocalTime.of(7, 12, 55, 807), "H2"),
        Probe.TwoPow32 to gives(MpLocalTime.of(17, 2, 47, 296), "H2"),
    ),
    "MpLocalTimeSlot" to emptyMap(),
    "MpZonedDateTime" to mapOf(Probe.TsNaN to gives(MpZonedDateTime.fromEpochMillis(0, MpTimezone.UTC), TS_NAN)),
    // Any string is a zone (H7).
    "MpTimezone" to listOf(Probe.Text, Probe.NumericText, Probe.EmptyText, Probe.BigLongText)
        .associateWith { gives(MpTimezone.of(it.value as String), "H7") },
)

private fun expectRes(what: String, actual: Pair<Res, Throwable?>, expected: Res) {
    val (res, error) = actual

    withClue("$what: ${error?.let { "${it::class.simpleName}: ${it.message}" } ?: "no exception"}") {
        res.map { normalize(it) } shouldEqualStrictly expected.map { normalize(it) }
    }
}

/** Step A of ULTRA-00340, second table: every builtin type awoken from every [Probe]. */
class WrongTypeAwakeSpec : StringSpec({

    val codec = Codec.default

    "every matrix row has a wrong-type entry, and no entry names an unknown row" {
        wrongTyped.keys shouldEqualStrictly matrixRows.map { it.name }.toSet()
    }

    matrixRows.forEach { row ->
        val devs = wrongTyped[row.name].orEmpty()

        Probe.entries.forEach { probe ->
            val dev = devs[probe]
            val ids = dev?.ids?.takeIf { it.isNotBlank() }?.let { " [$it]" } ?: ""

            "${row.name} <- ${probe.label}$ids" {
                val (nonNull, nullable) = when (val outcome = dev?.outcome ?: Wt.Rejects) {
                    Wt.Rejects -> Res.Throws(AwakerException::class) to Res.Is(null)
                    Wt.RejectsNested -> Res.Throws(AwakerException::class) to Res.Throws(AwakerException::class)
                    is Wt.Gives -> Res.Is(outcome.value) to Res.Is(outcome.value)
                    is Wt.Raw -> Res.Throws(outcome.type) to Res.Throws(outcome.type)
                }

                // An optional field awakes as the nullable type and falls back to its default on null or on an
                // AwakerException -- silently (ULTRA-00340 section 4, risk 3).
                val optional = when (nullable) {
                    Res.Is(null), Res.Throws(AwakerException::class) -> Res.Is(MxDefault(row.name, row.value))
                    is Res.Is -> Res.Is(MxDefault(row.name, nullable.value))
                    else -> nullable
                }

                expectRes("non-null", attempt { codec.awake(row.types.getValue(Dim.Root), probe.value) }, nonNull)
                expectRes("nullable", attempt { codec.awake(row.types.getValue(Dim.Nullable), probe.value) }, nullable)
                expectRes(
                    "optional field",
                    attempt {
                        codec.awake(row.types.getValue(Dim.Default), mapOf("key" to row.name, "v" to probe.value))
                    },
                    optional,
                )
            }
        }
    }

    // Types outside the builtin set, and shapes the matrix does not reach ////////////////////////////////////

    "List<*> has no awaker: resolution throws a raw NullPointerException [F1]" {
        attempt { codec.awake(typeOf<List<*>>(), listOf(1)) }.first shouldEqualStrictly
                Res.Throws(NullPointerException::class)
    }

    "Array<*> has no awaker: resolution throws a raw NullPointerException [F1]" {
        attempt { codec.awake(typeOf<Array<*>>(), listOf(1)) }.first shouldEqualStrictly
                Res.Throws(NullPointerException::class)
    }

    "Set<*> has no awaker: resolution throws a raw NullPointerException [F1]" {
        attempt { codec.awake(typeOf<Set<*>>(), listOf(1)) }.first shouldEqualStrictly
                Res.Throws(NullPointerException::class)
    }

    "Collection<Int> slumbers but cannot awake [C3]" {
        codec.slumber(typeOf<Collection<Int>>(), listOf(1)) shouldEqualStrictly listOf(1)
        attempt { codec.awake(typeOf<Collection<Int>>(), listOf(1)) }.first shouldEqualStrictly
                Res.Throws(IllegalStateException::class)
    }

    "Duration is refused both ways (stdlib value class, by design)" {
        attempt { codec.slumber(typeOf<Duration>(), Duration.ZERO) }.first shouldEqualStrictly
                Res.Throws(IllegalStateException::class)
        attempt { codec.awake(typeOf<Duration>(), 0L) }.first shouldEqualStrictly
                Res.Throws(IllegalStateException::class)
    }

    "UInt is refused both ways (stdlib value class, by design)" {
        attempt { codec.slumber(typeOf<UInt>(), 1u) }.first shouldEqualStrictly Res.Throws(IllegalStateException::class)
        attempt { codec.awake(typeOf<UInt>(), 1) }.first shouldEqualStrictly Res.Throws(IllegalStateException::class)
    }

    // A Number field awakes a BigDecimal or BigInteger (pass-through), but slumbering dispatches on the runtime class,
    // which has no slumberer: only a declared Number root slumbers it (A-6).
    listOf<Number>(BigDecimal.ONE, BigInteger.ONE).forEach { big ->
        val name = big::class.simpleName

        "$name in a Number field awakes but cannot slumber [A-6]" {
            codec.awake(typeOf<MxBox<Number>>(), mapOf("v" to big)) shouldEqualStrictly MxBox(big)
            attempt { codec.slumber(typeOf<MxBox<Number>>(), MxBox(big)) }.first shouldEqualStrictly
                    Res.Throws(IllegalStateException::class)
        }

        "$name as Any cannot slumber, as a Number root it passes through [A-6]" {
            attempt { codec.slumber(typeOf<Any>(), big) }.first shouldEqualStrictly
                    Res.Throws(IllegalStateException::class)
            codec.slumber(typeOf<Number>(), big) shouldEqualStrictly big
            codec.awake(typeOf<Number>(), big) shouldEqualStrictly big
        }
    }

    "A bare Any() recurses until StackOverflowError [C7]" {
        attempt { codec.slumber(Any()) }.first shouldEqualStrictly Res.Throws(StackOverflowError::class)
    }
})
