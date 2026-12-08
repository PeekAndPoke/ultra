package io.peekandpoke.ultra.datetime

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.descriptors.elementNames
import kotlinx.serialization.json.Json
import kotlin.jvm.JvmInline

/** A value class around one of the four object types, as a map key. */
@Serializable
@JvmInline
value class DateKeyForSerializerWireFormatSpec(val date: MpLocalDate)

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

    // The four object types: a structured descriptor (ULTRA-00364, breaking for map keys) //////////////////////////

    val objectSerializers: List<Pair<KSerializer<*>, String>> = listOf(
        MpInstant.serializer() to "MpInstantSerializer",
        MpZonedDateTime.serializer() to "MpZonedDateTimeSerializer",
        MpLocalDateTime.serializer() to "MpLocalDateTimeSerializer",
        MpLocalDate.serializer() to "MpLocalDateSerializer",
    )

    "MpInstant, MpZonedDateTime, MpLocalDateTime, MpLocalDate: a CLASS descriptor shaped like MpDateTimeRawData" {
        objectSerializers.forEach { (serializer, serialName) ->
            withClue(serialName) {
                val descriptor = serializer.descriptor

                descriptor.kind shouldBe StructureKind.CLASS
                descriptor.serialName shouldBe serialName
                descriptor.elementNames.toList() shouldBe listOf("ts", "timezone", "human")
                descriptor.getElementDescriptor(0).kind shouldBe PrimitiveKind.LONG
                descriptor.getElementDescriptor(1).kind shouldBe PrimitiveKind.STRING
                descriptor.getElementDescriptor(2).kind shouldBe PrimitiveKind.STRING
                descriptor.isElementOptional(2) shouldBe true
            }
        }
    }

    val dateKeyed = MapSerializer(MpLocalDate.serializer(), Int.serializer())
    val dateMap = mapOf(MpLocalDate.of(2022, 4, 5) to 1)
    val structuredKeys = Json { allowStructuredMapKeys = true }

    "as a map key, plain Json refuses to encode" {
        val keys = listOf(
            MpInstant.serializer() to instant,
            MpZonedDateTime.serializer() to instant.atZone(MpTimezone.of("Europe/Berlin")),
            MpLocalDateTime.serializer() to MpLocalDateTime.of(2022, 4, 5, 10, 50, 45, 123),
            MpLocalDate.serializer() to MpLocalDate.of(2022, 4, 5),
        )

        keys.forEach { (serializer, key) ->
            withClue(serializer.descriptor.serialName) {
                @Suppress("UNCHECKED_CAST")
                val mapSerializer = MapSerializer(serializer as KSerializer<Any>, Int.serializer())

                shouldThrow<SerializationException> {
                    json.encodeToString(mapSerializer, mapOf(key to 1))
                }.message shouldContain "can't be used in JSON as a key in the map"
            }
        }
    }

    "as a map key, allowStructuredMapKeys writes key and value as an array and reads it back" {
        val expected = """[{"ts":1649116800000,"timezone":"UTC","human":"2022-04-05T00:00:00.000Z"},1]"""

        structuredKeys.encodeToString(dateKeyed, dateMap) shouldBe expected
        structuredKeys.decodeFromString(dateKeyed, expected) shouldBe dateMap
    }

    "as a map key, the old object-as-key text no longer decodes, with either setting" {
        val old = """{{"ts":1649116800000,"timezone":"UTC","human":"2022-04-05T00:00:00.000Z"}:1}"""

        shouldThrow<SerializationException> {
            json.decodeFromString(dateKeyed, old)
        }.message shouldContain "can't be used in JSON as a key in the map"

        shouldThrow<SerializationException> {
            structuredKeys.decodeFromString(dateKeyed, old)
        }.message shouldContain "Expected start of the array"
    }

    "as a map key inside a value class, the same: plain Json refuses to encode" {
        val serializer = MapSerializer(DateKeyForSerializerWireFormatSpec.serializer(), Int.serializer())
        val map = mapOf(DateKeyForSerializerWireFormatSpec(MpLocalDate.of(2022, 4, 5)) to 1)

        shouldThrow<SerializationException> {
            json.encodeToString(serializer, map)
        }.message shouldContain "can't be used in JSON as a key in the map"

        structuredKeys.encodeToString(serializer, map) shouldBe
                """[{"ts":1649116800000,"timezone":"UTC","human":"2022-04-05T00:00:00.000Z"},1]"""
    }
})
