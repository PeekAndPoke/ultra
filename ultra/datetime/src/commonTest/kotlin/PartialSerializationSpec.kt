package io.peekandpoke.ultra.datetime

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json

/**
 * ULTRA-00343 batch B: `from` and `to` of every `Partial` default to null. kotlinx `Json` (default settings) does not
 * write a null end, and a missing key reads as null, the same as an explicit null. Writing the key is the app's choice
 * through `encodeDefaults = true`.
 */
@Suppress("unused")
class PartialSerializationSpec : StringSpec({

    val withDefaults = Json { encodeDefaults = true }

    /** One Partial type: its serializer, a constructor, two points and their JSON. */
    class Case<P, X>(
        val name: String,
        val serializer: KSerializer<P>,
        val make: (X?, X?) -> P,
        val x: X,
        val y: X,
        val xJson: String,
        val yJson: String,
    )

    fun <P, X> rows(case: Case<P, X>) {
        val s = case.serializer
        val x = case.x
        val y = case.y
        val xj = case.xJson
        val yj = case.yJson

        fun p(from: X?, to: X?): P = case.make(from, to)

        "${case.name}: a null end is not written" {
            Json.encodeToString(s, p(null, null)) shouldBe """{}"""
            Json.encodeToString(s, p(x, null)) shouldBe """{"from":$xj}"""
            Json.encodeToString(s, p(null, y)) shouldBe """{"to":$yj}"""
            Json.encodeToString(s, p(x, y)) shouldBe """{"from":$xj,"to":$yj}"""
        }

        "${case.name}: with encodeDefaults = true a null end is written as null" {
            withDefaults.encodeToString(s, p(x, null)) shouldBe """{"from":$xj,"to":null}"""
            withDefaults.encodeToString(s, p(null, null)) shouldBe """{"from":null,"to":null}"""
        }

        "${case.name}: a missing key and an explicit null both read as null" {
            Json.decodeFromString(s, """{}""") shouldBe p(null, null)
            Json.decodeFromString(s, """{"from":$xj}""") shouldBe p(x, null)
            Json.decodeFromString(s, """{"to":$yj}""") shouldBe p(null, y)
            Json.decodeFromString(s, """{"from":$xj,"to":null}""") shouldBe p(x, null)
            Json.decodeFromString(s, """{"from":null,"to":$yj}""") shouldBe p(null, y)
            Json.decodeFromString(s, """{"from":null,"to":null}""") shouldBe p(null, null)
            Json.decodeFromString(s, """{"from":$xj,"to":$yj}""") shouldBe p(x, y)
        }
    }

    val instantX = MpInstant.parse("2024-07-01T10:00:00Z")
    val instantY = MpInstant.parse("2024-07-02T10:00:00Z")
    val instantXJson = """{"ts":1719828000000,"timezone":"UTC","human":"2024-07-01T10:00:00.000Z"}"""
    val instantYJson = """{"ts":1719914400000,"timezone":"UTC","human":"2024-07-02T10:00:00.000Z"}"""

    val dateX = MpLocalDate.of(2024, 7, 1)
    val dateY = MpLocalDate.of(2024, 7, 5)
    val dateXJson = """{"ts":1719792000000,"timezone":"UTC","human":"2024-07-01T00:00:00.000Z"}"""
    val dateYJson = """{"ts":1720137600000,"timezone":"UTC","human":"2024-07-05T00:00:00.000Z"}"""

    rows(
        Case(
            "MpInstantRange.Partial", MpInstantRange.Partial.serializer(),
            { f, t -> MpInstantRange.Partial(from = f, to = t) },
            instantX, instantY, instantXJson, instantYJson,
        )
    )

    rows(
        Case(
            "MpZonedDateTimeRange.Partial", MpZonedDateTimeRange.Partial.serializer(),
            { f, t -> MpZonedDateTimeRange.Partial(from = f, to = t) },
            instantX.atZone(MpTimezone.of("Europe/Berlin")),
            instantY.atZone(MpTimezone.of("America/New_York")),
            """{"ts":1719828000000,"timezone":"Europe/Berlin","human":"2024-07-01T12:00:00.000[Europe/Berlin]"}""",
            """{"ts":1719914400000,"timezone":"America/New_York",""" +
                    """"human":"2024-07-02T06:00:00.000[America/New_York]"}""",
        )
    )

    rows(
        Case(
            "MpLocalDateRange.Partial", MpLocalDateRange.Partial.serializer(),
            { f, t -> MpLocalDateRange.Partial(from = f, to = t) },
            dateX, dateY, dateXJson, dateYJson,
        )
    )

    rows(
        Case(
            "MpClosedLocalDateRange.Partial", MpClosedLocalDateRange.Partial.serializer(),
            { f, t -> MpClosedLocalDateRange.Partial(from = f, to = t) },
            dateX, dateY, dateXJson, dateYJson,
        )
    )

    rows(
        Case(
            "MpLocalTimeSlot.Partial", MpLocalTimeSlot.Partial.serializer(),
            { f, t -> MpLocalTimeSlot.Partial(from = f, to = t) },
            MpLocalTime.of(10, 0), MpLocalTime.of(12, 0), "36000000", "43200000",
        )
    )
})
