package io.peekandpoke.ultra.slumber.builtin.datetime.javatime

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.peekandpoke.ultra.slumber.AwakerException
import io.peekandpoke.ultra.slumber.Codec
import io.peekandpoke.ultra.slumber.awake
import io.peekandpoke.ultra.slumber.slumber
import java.time.ZoneId

class ZoneIdCodecSpec : StringSpec({

    "Awaking a ZoneId from valid string must work" {

        val codec = Codec.default

        val result = codec.awake(ZoneId::class, "Europe/Berlin")

        result shouldBe ZoneId.of("Europe/Berlin")
    }

    "Awaking a ZoneId child property must work" {

        data class DataClass(val zone: ZoneId)

        val codec = Codec.default

        val data = mapOf(
            "zone" to "UTC"
        )

        val result = codec.awake(DataClass::class, data)

        result shouldBe DataClass(ZoneId.of("UTC"))
    }

    "Awaking a ZoneId from invalid data is refused (decision 1)" {

        val codec = Codec.default

        val data = mapOf<String, String>()

        shouldThrow<AwakerException> { codec.awake<ZoneId?>(data) }
    }

    "Awaking a ZoneId from invalid id is refused (decision 1)" {

        val codec = Codec.default

        val data = "Invalid/ZoneId"

        shouldThrow<AwakerException> { codec.awake<ZoneId?>(data) }
    }

    "Slumbering a ZoneId must work" {

        val codec = Codec.default

        val data = ZoneId.of("Europe/Berlin")

        val result = codec.slumber(data)

        result shouldBe "Europe/Berlin"
    }
})
