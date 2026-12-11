package io.peekandpoke.ultra.slumber.builtin.datetime.mp

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.peekandpoke.ultra.datetime.MpTimezone
import io.peekandpoke.ultra.slumber.AwakerException
import io.peekandpoke.ultra.slumber.Codec
import io.peekandpoke.ultra.slumber.awake
import io.peekandpoke.ultra.slumber.slumber
import kotlinx.datetime.TimeZone

class MpTimezoneCodecSpec : StringSpec({

    "Awaking a Timezone from valid data must work" {

        val codec = Codec.default

        val data = "Europe/Berlin"

        val result = codec.awake(MpTimezone::class, data)

        result shouldBe MpTimezone.of("Europe/Berlin")
    }

    "Awaking a Timezone child property must work" {

        data class DataClass(val zone: MpTimezone)

        val codec = Codec.default

        val data = mapOf(
            "zone" to "Europe/Berlin"
        )

        val result = codec.awake(DataClass::class, data)

        result shouldBe DataClass(MpTimezone.of("Europe/Berlin"))

        result!!.zone.kotlinx shouldBe TimeZone.of("Europe/Berlin")
    }

    "Awaking a Timezone from invalid data is refused (decision 1)" {

        val codec = Codec.default

        val data = mapOf<String, String>()

        shouldThrow<AwakerException> { codec.awake<MpTimezone?>(data) }
    }

    "Slumbering a Timezone must work" {

        val codec = Codec.default

        val data = MpTimezone.of("Europe/Berlin")

        val result = codec.slumber(data)

        result shouldBe "Europe/Berlin"
    }

    "Slumbering a Timezone child property must work" {

        data class DataClass(val zone: MpTimezone)

        val codec = Codec.default

        val data = DataClass(MpTimezone.of("Europe/Berlin"))

        val result = codec.slumber(data)

        result shouldBe mapOf(
            "zone" to "Europe/Berlin"
        )
    }
})
