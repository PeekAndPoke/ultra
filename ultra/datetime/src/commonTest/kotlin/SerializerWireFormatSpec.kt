package io.peekandpoke.ultra.datetime

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.json.Json

/** ULTRA-00364: each datetime serializer's exact JSON, and descriptors that match what is written. */
@Suppress("unused")
class SerializerWireFormatSpec : StringSpec({

    val json = Json

    // 2022-04-05T10:50:45.123Z
    val instant = MpInstant.fromEpochMillis(1_649_155_845_123)

    fun <T> pin(serializer: KSerializer<T>, value: T, expected: String) {
        json.encodeToString(serializer, value) shouldBe expected
        json.decodeFromString(serializer, expected) shouldBe value
    }

    // Exact JSON, both ways //////////////////////////////////////////////////////////////////////////////////////////

    "MpInstant: exact JSON" {
        pin(
            MpInstant.serializer(),
            instant,
            """{"ts":1649155845123,"timezone":"UTC","human":"2022-04-05T10:50:45.123Z"}""",
        )
    }

    "MpZonedDateTime: exact JSON" {
        pin(
            MpZonedDateTime.serializer(),
            instant.atZone(MpTimezone.of("Europe/Berlin")),
            """{"ts":1649155845123,"timezone":"Europe/Berlin","human":"2022-04-05T12:50:45.123[Europe/Berlin]"}""",
        )
    }

    "MpLocalDateTime: exact JSON" {
        pin(
            MpLocalDateTime.serializer(),
            MpLocalDateTime.of(2022, 4, 5, 10, 50, 45, 123),
            """{"ts":1649155845123,"timezone":"UTC","human":"2022-04-05T10:50:45.123Z"}""",
        )
    }

    "MpLocalDate: exact JSON" {
        pin(
            MpLocalDate.serializer(),
            MpLocalDate.of(2022, 4, 5),
            """{"ts":1649116800000,"timezone":"UTC","human":"2022-04-05T00:00:00.000Z"}""",
        )
    }

    "MpLocalTime: exact JSON, a number" {
        pin(MpLocalTime.serializer(), MpLocalTime.of(10, 50, 45, 123), "39045123")
        pin(MpLocalTime.serializer(), MpLocalTime.EndOfDay, "86400000")
    }

    "MpTimezone: exact JSON, a string" {
        pin(MpTimezone.serializer(), MpTimezone.of("Europe/Berlin"), "\"Europe/Berlin\"")
    }

    // Descriptors ////////////////////////////////////////////////////////////////////////////////////////////////////

    "MpLocalTime's descriptor is a LONG, its serial name unchanged" {
        MpLocalTime.serializer().descriptor.kind shouldBe PrimitiveKind.LONG
        MpLocalTime.serializer().descriptor.serialName shouldBe "MpTimeSerializer"
    }

    "MpTimezone's descriptor is a STRING, its serial name unchanged" {
        MpTimezone.serializer().descriptor.kind shouldBe PrimitiveKind.STRING
        MpTimezone.serializer().descriptor.serialName shouldBe "MpTimezoneSerializer"
    }

    // Map keys: the descriptor's kind decides how Json writes a key //////////////////////////////////////////////////

    "MpLocalTime as a map key: a quoted number, both ways" {
        pin(
            MapSerializer(MpLocalTime.serializer(), Int.serializer()),
            mapOf(MpLocalTime.of(10, 50, 45, 123) to 1),
            """{"39045123":1}""",
        )
    }

    "MpLocalDate as a map key: today an object as the key, which kotlinx Json reads back (open in ULTRA-00364)" {
        // Not valid JSON, but it round-trips through kotlinx. A structured descriptor makes Json throw here, or write
        // [key, value] pairs with allowStructuredMapKeys: the wire format of such maps would change.
        pin(
            MapSerializer(MpLocalDate.serializer(), Int.serializer()),
            mapOf(MpLocalDate.of(2022, 4, 5) to 1),
            """{{"ts":1649116800000,"timezone":"UTC","human":"2022-04-05T00:00:00.000Z"}:1}""",
        )
    }
})
