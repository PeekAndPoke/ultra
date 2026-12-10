package io.peekandpoke.ultra.slumber.matrix

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.peekandpoke.ultra.common.model.Redacted
import io.peekandpoke.ultra.datetime.MpInstant
import io.peekandpoke.ultra.datetime.MpLocalDate
import io.peekandpoke.ultra.datetime.MpLocalDateTime
import io.peekandpoke.ultra.datetime.MpLocalTime
import io.peekandpoke.ultra.datetime.MpLocalTimeSlot
import io.peekandpoke.ultra.datetime.MpTimezone
import io.peekandpoke.ultra.datetime.MpZonedDateTime
import io.peekandpoke.ultra.slumber.AwakerException
import io.peekandpoke.ultra.slumber.Codec
import io.peekandpoke.ultra.slumber.SlumbererException
import io.peekandpoke.ultra.slumber.slumber
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.Serializable
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.Date
import kotlin.reflect.typeOf
import kotlinx.datetime.LocalDate as KxLocalDate
import kotlinx.datetime.LocalDateTime as KxLocalDateTime

/** 2026-12-08T00:00:00Z */
private const val DAY_MS = 1_796_688_000_000L

/** 2026-12-08T10:20:30.123Z */
private const val TS_MS = 1_796_725_230_123L

/** 2026-12-08T10:20:30.123 in Europe/Berlin, i.e. 09:20:30.123Z */
private const val BERLIN_TS_MS = 1_796_721_630_123L

private val berlin = ZoneId.of("Europe/Berlin")
private val jtLocalDateTime = LocalDateTime.of(2026, 12, 8, 10, 20, 30, 123_456_789)
private val date = Date(TS_MS)
private val mpBerlin = MpTimezone.of("Europe/Berlin")
private val mpLocalDateTime = MpLocalDateTime.of(2026, 12, 8, 10, 20, 30, 123)

private fun dateMap(ts: Long, human: String, timezone: String = "UTC") =
    mapOf("ts" to ts, "timezone" to timezone, "human" to human)

/**
 * A time key writes as its number's text (P4A-2, F5), which the time awakers do not read: F5 QUESTION (read exact
 * integer text, decision 2, or refuse such keys on write). Before F5 the key stayed a number, which JSON refused.
 */
private fun timeKey(text: String) =
    pin(Dim.AsMapKey, "F5 Q", Cell(Res.Is(mapOf(text to "k")), Res.Throws(AwakerException::class)))

/** A key that writes as a Map, a List or null is refused on write, as no JSON object key (decision 20, F5; was F9). */
private val nonScalarKey = slumberThrows(Dim.AsMapKey, "decision 20", SlumbererException::class)

/**
 * Every builtin type of Slumber, with a sample, what the sample slumbers to and what that awakes to TODAY.
 *
 * The other columns are composed from that by [MatrixRow.plan]; a [Pin] records where a column deviates.
 * Ids in brackets are findings of ULTRA-00163 (as listed in ULTRA-00340 section 3); `A-n` ids are new in
 * step A, listed in ULTRA-00340 under "Step A". A pinned defect is today's behaviour, not the wanted one.
 *
 * Java factories return platform types, so their rows name the type explicitly: `typeOf<T?>()` of a
 * platform type `T!` is not nullable.
 */
val matrixRows: List<MatrixRow> = listOf(
    // Primitives /////////////////////////////////////////////////////////////////////////////////////////
    mxRow("Boolean", true, rt(true), ::MxBooleanChild),
    mxRow("Byte", 7.toByte(), rt(7.toByte()), ::MxByteChild),
    mxRow("Short", 300.toShort(), rt(300.toShort()), ::MxShortChild),
    mxRow("Int", 42, rt(42), ::MxIntChild),
    mxRow("Long", 1L shl 40, rt(1L shl 40), ::MxLongChild),
    mxRow("Float", 1.5f, rt(1.5f), ::MxFloatChild),
    mxRow("Double", 2.5, rt(2.5), ::MxDoubleChild),
    // In memory a Char stays a Char; only a JSON writer makes it a String.
    mxRow("Char", 'x', rt('x'), ::MxCharChild),
    mxRow("String", "text", rt("text"), ::MxStringChild),
    // As a key a Number is written as its text, which reads back as a Long (P4A-2, F5).
    mxRow<Number>(
        "Number", 42, rt(42), ::MxNumberChild,
        pins = listOf(pin(Dim.AsMapKey, "P4A-2", Cell(Res.Is(mapOf("42" to "k")), Res.Is(mapOf(42L to "k"))))),
    ),
    // Any, Serializable, Unit ///////////////////////////////////////////////////////////////////////////////
    mxRow<Any>("Any", "any", rt("any"), ::MxAnyChild),
    mxRow<Serializable>("Serializable", "ser", rt("ser"), ::MxSerializableChild),
    // Unit slumbers to null, even as non-null (B2), and a null awakes to Unit (C6 fixed in F5; was null).
    mxRow(
        "Unit", Unit, rt(null), ::MxUnitChild,
        pins = listOf(
            pin(Dim.NullIntoNonNull, "B2", Cell(Res.Is(null), Res.Is(Unit), awakeInput = null)),
            // Unit? cannot tell Unit from null.
            pin(Dim.Nullable, "B2", Cell(Res.Is(null), Res.Is(null))),
            nonScalarKey,
        ),
    ),
    // kotlinx JSON ///////////////////////////////////////////////////////////////////////////////////////////
    // A non-null JsonElement or JsonPrimitive awakes a null to JsonNull, a nullable one to null (decision 7, F2;
    // was JsonNull for a nullable JsonElement too, A-1). JsonNull awakes anything to JsonNull.
    mxRow<JsonElement>(
        "JsonElement", JsonPrimitive("el"), rt("el"), ::MxJsonElementChild,
        pins = listOf(
            pin(Dim.NullIntoNullable, "A-1", Cell(Res.Is(null), Res.Is(null), awakeInput = null)),
            pin(
                Dim.NullIntoNonNull, "A-1",
                Cell(Res.Throws(SlumbererException::class), Res.Is(JsonNull), awakeInput = null),
            ),
        ),
    ),
    mxRow(
        "JsonObject", JsonObject(mapOf("a" to JsonPrimitive(1))), rt(mapOf("a" to 1L)), ::MxJsonObjectChild,
        pins = listOf(nonScalarKey),
    ),
    mxRow(
        "JsonArray", JsonArray(listOf(JsonPrimitive("a"))), rt(listOf("a")), ::MxJsonArrayChild,
        pins = listOf(nonScalarKey),
    ),
    mxRow(
        "JsonPrimitive", JsonPrimitive(true), rt(true), ::MxJsonPrimitiveChild,
        pins = listOf(
            // Decision 7, P6A-5 (F2): was refused on awake.
            pin(
                Dim.NullIntoNonNull, "P6A-5",
                Cell(Res.Throws(SlumbererException::class), Res.Is(JsonNull), awakeInput = null),
            ),
            // As a key it is written as text, and reads back as a string primitive (P4A-2, F5).
            pin(Dim.AsMapKey, "P4A-2", Cell(Res.Is(mapOf("true" to "k")), Res.Is(mapOf(JsonPrimitive("true") to "k")))),
        ),
    ),
    // JsonNull is never NonNull-wrapped when slumbering, and its awaker never returns null (BuiltInModule), so
    // null is fine as non-null too.
    mxRow(
        "JsonNull", JsonNull, rt(null), ::MxJsonNullChild,
        pins = listOf(
            pin(Dim.NullIntoNullable, "A-1", Cell(Res.Is(null), Res.Is(JsonNull), awakeInput = null)),
            pin(Dim.NullIntoNonNull, "A-1", Cell(Res.Is(null), Res.Is(JsonNull), awakeInput = null)),
            nonScalarKey,
        ),
    ),
    // Collections ////////////////////////////////////////////////////////////////////////////////////////////
    mxRow("List", listOf(1, 2), rt(listOf(1, 2)), ::MxListChild, pins = listOf(nonScalarKey)),
    mxRow<Iterable<Int>>("Iterable", listOf(1, 2), rt(listOf(1, 2)), ::MxIterableChild, pins = listOf(nonScalarKey)),
    // A Set slumbers to a List.
    mxRow("Set", setOf("a", "b"), rt(listOf("a", "b")), ::MxSetChild, pins = listOf(nonScalarKey)),
    mxRow("Map", mapOf("a" to 1), rt(mapOf("a" to 1)), ::MxMapChild, pins = listOf(nonScalarKey)),
    mxRow("Array", arrayOf("a", "b"), rt(listOf("a", "b")), ::MxArrayChild, pins = listOf(nonScalarKey)),
    mxRow(
        "BooleanArray", booleanArrayOf(true, false), rt(listOf(true, false)), ::MxBooleanArrayChild,
        pins = listOf(nonScalarKey),
    ),
    // A ByteArray is a List of Bytes, not base64 (F9, C14).
    mxRow(
        "ByteArray", byteArrayOf(1, 2), rt(listOf(1.toByte(), 2.toByte())), ::MxByteArrayChild,
        pins = listOf(nonScalarKey),
    ),
    mxRow("CharArray", charArrayOf('a', 'b'), rt(listOf('a', 'b')), ::MxCharArrayChild, pins = listOf(nonScalarKey)),
    mxRow(
        "ShortArray", shortArrayOf(1, 2), rt(listOf(1.toShort(), 2.toShort())), ::MxShortArrayChild,
        pins = listOf(nonScalarKey),
    ),
    mxRow("IntArray", intArrayOf(1, 2), rt(listOf(1, 2)), ::MxIntArrayChild, pins = listOf(nonScalarKey)),
    mxRow("LongArray", longArrayOf(1, 2), rt(listOf(1L, 2L)), ::MxLongArrayChild, pins = listOf(nonScalarKey)),
    mxRow("FloatArray", floatArrayOf(1.5f), rt(listOf(1.5f)), ::MxFloatArrayChild, pins = listOf(nonScalarKey)),
    mxRow("DoubleArray", doubleArrayOf(2.5), rt(listOf(2.5)), ::MxDoubleArrayChild, pins = listOf(nonScalarKey)),
    // Objects ////////////////////////////////////////////////////////////////////////////////////////////////
    mxRow("Enum", MxEnum.Beta, rt("Beta"), ::MxEnumChild),
    // An entry with a body is written by the enum's codec everywhere (C2 fixed in F5; was refused nested).
    mxRow("EnumWithBody", MxBodyEnum.WithBody, rt("WithBody"), ::MxBodyEnumChild),
    mxRow("Object", MxObject, rt(emptyMap<String, Any?>()), ::MxObjectChild, pins = listOf(nonScalarKey)),
    mxRow("DataClass", MxPoint(1, 2), rt(mapOf("x" to 1, "y" to 2)), ::MxPointChild, pins = listOf(nonScalarKey)),
    mxRow("NoArgClass", MxNoArg(), rt(emptyMap<String, Any?>()), ::MxNoArgChild, pins = listOf(nonScalarKey)),
    mxRow<MxShape>(
        "SealedParent", MxCircle(3), rt(mapOf("r" to 3, "_type" to "circle")), ::MxShapeChild,
        pins = listOf(nonScalarKey),
    ),
    // A null slumbers to null even as non-null: a documented trade-off in BuiltInModule (reflection boxes it).
    mxRow(
        "ValueClass", MxVc("vc"), rt("vc"), ::MxVcChild,
        pins = listOf(
            pin(
                Dim.NullIntoNonNull, "by design",
                Cell(Res.Is(null), Res.Throws(AwakerException::class), awakeInput = null),
            ),
        ),
    ),
    // Reading the placeholder back throws, by design (RedactedAwaker).
    mxRow(
        "Redacted", Redacted("secret"), awakeThrows(Redacted.PLACEHOLDER, AwakerException::class), ::MxRedactedChild
    ),
    // java.util and java.time ////////////////////////////////////////////////////////////////////////////////
    // "human" is ISO-8601 in UTC (ULTRA-00340 decision 21, batch F7; was Date.toString() in the JVM zone, H6).
    mxRow(
        "j.u.Date", date, rt(dateMap(TS_MS, "2026-12-08T10:20:30.123Z")), ::MxDateChild, pins = listOf(nonScalarKey),
    ),
    mxRow<LocalDate>(
        "j.t.LocalDate", LocalDate.of(2026, 12, 8),
        rt(dateMap(DAY_MS, "2026-12-08T00:00Z[UTC]")), ::MxJtLocalDateChild, pins = listOf(nonScalarKey),
    ),
    // Below a millisecond is dropped silently (A-2).
    mxRow<LocalDateTime>(
        "j.t.LocalDateTime", jtLocalDateTime,
        rt(
            dateMap(TS_MS, "2026-12-08T10:20:30.123456789Z[UTC]"),
            LocalDateTime.of(2026, 12, 8, 10, 20, 30, 123_000_000),
        ),
        ::MxJtLocalDateTimeChild, ids = "A-2", pins = listOf(nonScalarKey),
    ),
    // Seconds of the day, an Int; below a second is dropped silently (A-2). MpLocalTime writes millis (H2).
    mxRow<LocalTime>(
        "j.t.LocalTime", LocalTime.of(10, 20, 30, 123_456_789), rt(37230, LocalTime.of(10, 20, 30)),
        ::MxJtLocalTimeChild, ids = "H2,A-2", pins = listOf(timeKey("37230")),
    ),
    mxRow<Instant>(
        "j.t.Instant", Instant.parse("2026-12-08T10:20:30.123456789Z"),
        rt(dateMap(TS_MS, "2026-12-08T10:20:30.123456789Z"), Instant.parse("2026-12-08T10:20:30.123Z")),
        ::MxJtInstantChild, ids = "A-2", pins = listOf(nonScalarKey),
    ),
    mxRow<ZonedDateTime>(
        "j.t.ZonedDateTime", ZonedDateTime.of(jtLocalDateTime, berlin),
        rt(
            dateMap(BERLIN_TS_MS, "2026-12-08T10:20:30.123456789+01:00[Europe/Berlin]", "Europe/Berlin"),
            ZonedDateTime.of(LocalDateTime.of(2026, 12, 8, 10, 20, 30, 123_000_000), berlin),
        ),
        ::MxJtZonedDateTimeChild, ids = "A-2", pins = listOf(nonScalarKey),
    ),
    mxRow<ZoneId>("j.t.ZoneId", berlin, rt("Europe/Berlin"), ::MxJtZoneIdChild),
    // Has an awaker since batch F7 (H4).
    mxRow<ZoneOffset>("j.t.ZoneOffset", ZoneOffset.ofHours(2), rt("+02:00"), ::MxJtZoneOffsetChild),
    // kotlinx.datetime ///////////////////////////////////////////////////////////////////////////////////////
    mxRow(
        "kx.LocalDate", KxLocalDate(2026, 12, 8), rt(dateMap(DAY_MS, "2026-12-08T00:00:00Z")), ::MxKxLocalDateChild,
        pins = listOf(nonScalarKey),
    ),
    mxRow(
        "kx.LocalDateTime", KxLocalDateTime(2026, 12, 8, 10, 20, 30, 123_456_789),
        rt(dateMap(TS_MS, "2026-12-08T10:20:30.123456789Z"), KxLocalDateTime(2026, 12, 8, 10, 20, 30, 123_000_000)),
        ::MxKxLocalDateTimeChild, ids = "A-2", pins = listOf(nonScalarKey),
    ),
    // ultra.datetime (Mp) ////////////////////////////////////////////////////////////////////////////////////
    mxRow(
        "MpInstant", MpInstant.fromEpochMillis(TS_MS), rt(dateMap(TS_MS, "2026-12-08T10:20:30.123Z")),
        ::MxMpInstantChild, pins = listOf(nonScalarKey),
    ),
    mxRow(
        "MpLocalDate", MpLocalDate.of(2026, 12, 8), rt(dateMap(DAY_MS, "2026-12-08T00:00:00.000Z")),
        ::MxMpLocalDateChild, pins = listOf(nonScalarKey),
    ),
    mxRow(
        "MpLocalDateTime", mpLocalDateTime, rt(dateMap(TS_MS, "2026-12-08T10:20:30.123Z")),
        ::MxMpLocalDateTimeChild, pins = listOf(nonScalarKey),
    ),
    // Milliseconds of the day, a Long; java.time.LocalTime writes seconds (H2).
    mxRow(
        "MpLocalTime", MpLocalTime.of(10, 20, 30, 123), rt(37_230_123L), ::MxMpLocalTimeChild, ids = "H2",
        pins = listOf(timeKey("37230123")),
    ),
    mxRow(
        "MpLocalTimeSlot", MpLocalTimeSlot.of(MpLocalTime.of(10, 0), MpLocalTime.of(11, 30)),
        rt(mapOf("from" to 36_000_000L, "duration" to 5_400_000L, "to" to 41_400_000L)), ::MxMpLocalTimeSlotChild,
        pins = listOf(nonScalarKey),
    ),
    mxRow(
        "MpZonedDateTime", mpLocalDateTime.atZone(mpBerlin),
        rt(dateMap(BERLIN_TS_MS, "2026-12-08T10:20:30.123[Europe/Berlin]", "Europe/Berlin")),
        ::MxMpZonedDateTimeChild, pins = listOf(nonScalarKey),
    ),
    mxRow("MpTimezone", mpBerlin, rt("Europe/Berlin"), ::MxMpTimezoneChild),
)

/** Slumbers [Plan.input], then awakes the expected slumbered value, and compares both with the plan. */
fun checkCell(codec: Codec, plan: Plan) {
    val (slumbered, slumberError) = attempt { codec.slumber(plan.type, plan.input) }
    expectRes("slumber", slumbered, slumberError, plan.expected.slumber)

    val awakeInput = when (val input = plan.expected.awakeInput) {
        FromSlumber -> when (val slumber = plan.expected.slumber) {
            is Res.Is -> slumber.value
            else -> return
        }

        else -> input
    }

    val (awoken, awakeError) = attempt { codec.awake(plan.type, awakeInput) }
    expectRes("awake", awoken, awakeError, plan.expected.awake)
}

private fun expectRes(side: String, actual: Res, error: Throwable?, expected: Res) {
    withClue("$side: ${error?.let { "${it::class.simpleName}: ${it.message}" } ?: "no exception"}") {
        actual.map { normalize(it) } shouldEqualStrictly expected.map { normalize(it) }
    }
}

/** Step A of ULTRA-00340: the round-trip matrix, every builtin type x every column of [Dim]. */
class RoundTripMatrixSpec : StringSpec({

    val codec = Codec.default

    matrixRows.forEach { row ->
        Dim.entries.forEach { dim ->
            val ids = row.idsOf(dim).let { if (it.isBlank()) "" else " [$it]" }

            "${row.name} | ${dim.label}$ids" {
                checkCell(codec, row.plan(dim))
            }
        }
    }

    // Pins beyond the matrix: shapes a row cannot express ////////////////////////////////////////////////////

    "A generic sealed child awoken through its parent keeps its type argument [E6]" {
        val child = MxGenericChild(MxPoint(1, 2))
        val slumbered = mapOf("_type" to "Generic", "v" to mapOf("x" to 1, "y" to 2))

        codec.slumber(typeOf<MxGenericParent<MxPoint>>(), child) shouldEqualStrictly slumbered
        // Fixed in batch F4 (P1A-3): v is awoken as MxPoint, it was the raw map.
        codec.awake(typeOf<MxGenericParent<MxPoint>>(), slumbered) shouldEqualStrictly child
    }

    "A generic child whose type parameter the parent cannot bind is an error when the parent is read (decision 10)" {
        val slumbered = mapOf("_type" to "Unbindable", "v" to 1)

        codec.slumber(typeOf<MxUnbindableParent>(), MxUnbindableChild(1)) shouldEqualStrictly slumbered
        attempt { codec.awake(typeOf<MxUnbindableParent>(), slumbered) }.first shouldEqualStrictly
                Res.Throws(IllegalStateException::class)
        // The child read as itself keeps the upper-bound approximation (ULTRA-00383), not decision 10.
        codec.awake(typeOf<MxUnbindableChild<*>>(), slumbered) shouldEqualStrictly MxUnbindableChild(1)
    }

    "A value class child of a sealed parent is refused on write, it has no discriminator [C1]" {
        // Decision 12, batch F4: was written as the bare "leaf", which no awaker could read back.
        attempt { codec.slumber(typeOf<MxVcParent>(), MxVcLeaf("leaf")) }.first shouldEqualStrictly
                Res.Throws(SlumbererException::class)
        attempt { codec.slumber(typeOf<List<MxVcParent>>(), listOf(MxVcLeaf("leaf"))) }.first shouldEqualStrictly
                Res.Throws(SlumbererException::class)
        attempt { codec.awake(typeOf<MxVcParent>(), "leaf") }.first shouldEqualStrictly
                Res.Throws(AwakerException::class)
    }

    "A null value class over a nullable inner comes back as null, not N(null) [D2, fixed in F3]" {
        val slumbered = codec.slumber(typeOf<MxVcNullableHolder>(), MxVcNullableHolder(null))

        slumbered shouldEqualStrictly mapOf("x" to null)
        codec.awake(typeOf<MxVcNullableHolder>(), slumbered) shouldEqualStrictly MxVcNullableHolder(null)
        codec.awake(typeOf<MxVcNullable?>(), null) shouldEqualStrictly null
        // A non-null use site still reads N(null), which is how N(null) slumbers.
        codec.awake(typeOf<MxVcNullable>(), null) shouldEqualStrictly MxVcNullable(null)
    }

    "An unregistered child is refused on write, its parent could not read it back [E3]" {
        codec.slumber(typeOf<MxOpenParent>(), MxRegisteredChild(1)) shouldEqualStrictly
                mapOf("n" to 1, "_type" to "registered")
        // Batch F4: was written with "_type" null as its parent, and as "unregistered" on its own.
        attempt { codec.slumber(typeOf<MxOpenParent>(), MxUnregisteredChild(2)) }.first shouldEqualStrictly
                Res.Throws(IllegalStateException::class)
        attempt { codec.slumber(MxUnregisteredChild(2)) }.first shouldEqualStrictly
                Res.Throws(IllegalStateException::class)
        // Stored before: read on its own it still awakes.
        codec.awake(typeOf<MxUnregisteredChild>(), mapOf("n" to 2, "_type" to null)) shouldEqualStrictly
                MxUnregisteredChild(2)
    }

    "Map<String, *> reads a null value as null (F2 fixed in F5)" {
        codec.awake(typeOf<Map<String, *>>(), mapOf("a" to null)) shouldEqualStrictly mapOf("a" to null)
    }

    "Map keys that awake to the same key are refused (F3, P4C-7, fixed in F5)" {
        attempt { codec.awake(typeOf<Map<Int, String>>(), linkedMapOf("1" to "first", 1 to "second")) }
            .first shouldEqualStrictly Res.Throws(AwakerException::class)
    }

    "Map keys that slumber to the same key are refused (F3, fixed in F5)" {
        val keys = linkedMapOf(1 to "int", "1" to "string")

        attempt { codec.slumber(typeOf<Map<Any, String>>(), keys) }.first shouldEqualStrictly
                Res.Throws(SlumbererException::class)
    }
})
