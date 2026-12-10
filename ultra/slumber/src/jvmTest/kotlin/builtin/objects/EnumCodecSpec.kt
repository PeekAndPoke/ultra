package io.peekandpoke.ultra.slumber.builtin.objects

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.peekandpoke.ultra.slumber.AwakerException
import io.peekandpoke.ultra.slumber.Codec
import io.peekandpoke.ultra.slumber.awake
import io.peekandpoke.ultra.slumber.slumber

enum class TestColor { RED, GREEN, BLUE }

class EnumCodecSpec : StringSpec({

    val codec = Codec.default

    "Awake from valid string" {
        codec.awake<TestColor>("RED") shouldBe TestColor.RED
        codec.awake<TestColor>("GREEN") shouldBe TestColor.GREEN
        codec.awake<TestColor>("BLUE") shouldBe TestColor.BLUE
    }

    "Awake from invalid string is refused (decision 1) for nullable type" {
        shouldThrow<AwakerException> { codec.awake<TestColor?>("INVALID") }
    }

    "Awake from non-string is refused (decision 1) for nullable type" {
        shouldThrow<AwakerException> { codec.awake<TestColor?>(123) }
        shouldThrow<AwakerException> { codec.awake<TestColor?>(mapOf("a" to 1)) }
    }

    "Awake from null returns null for nullable type" {
        codec.awake<TestColor?>(null) shouldBe null
    }

    "Enum names are case-sensitive" {
        shouldThrow<AwakerException> { codec.awake<TestColor?>("red") }
        shouldThrow<AwakerException> { codec.awake<TestColor?>("Red") }
    }

    "Slumber produces enum name" {
        codec.slumber(TestColor.RED) shouldBe "RED"
        codec.slumber(TestColor.GREEN) shouldBe "GREEN"
    }

    "Roundtrip" {
        TestColor.entries.forEach { color ->
            codec.awake<TestColor>(codec.slumber(color)) shouldBe color
        }
    }
})
