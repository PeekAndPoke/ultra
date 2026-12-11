package io.peekandpoke.ultra.slumber.builtin.datetime.javatime

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.peekandpoke.ultra.slumber.AwakerException
import io.peekandpoke.ultra.slumber.Codec
import io.peekandpoke.ultra.slumber.awake
import io.peekandpoke.ultra.slumber.slumber
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

class ZonedDateTimeCodecSpec : StringSpec({

    val codec = Codec.default
    val epochMs = 1649116800000L
    val berlinZone = ZoneId.of("Europe/Berlin")
    val zdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(epochMs), berlinZone)

    data class Wrapper(val dt: ZonedDateTime)

    "Slumber - pure" {
        val result = codec.slumber(zdt)

        result shouldBe mapOf(
            "ts" to epochMs,
            "timezone" to "Europe/Berlin",
            "human" to zdt.toString(),
        )
    }

    "Awake - pure with timezone" {
        val input = mapOf("ts" to epochMs, "timezone" to "Europe/Berlin")
        val result = codec.awake<ZonedDateTime>(input)

        result shouldBe zdt
    }

    "Awake - missing timezone is refused (decision 1)" {
        val input = mapOf("ts" to epochMs)
        shouldThrow<AwakerException> { codec.awake<ZonedDateTime?>(input) }
    }

    "Awake - from non-map is refused (decision 1)" {
        shouldThrow<AwakerException> { codec.awake<ZonedDateTime?>("not a map") }
    }

    "Awake - wrapped" {
        val input = mapOf("dt" to mapOf("ts" to epochMs, "timezone" to "Europe/Berlin"))
        val result = codec.awake<Wrapper>(input)

        result shouldBe Wrapper(zdt)
    }

    "Roundtrip preserves timezone" {
        val result = codec.awake<ZonedDateTime>(codec.slumber(zdt))

        result shouldBe zdt
        result!!.zone shouldBe berlinZone
    }
})
