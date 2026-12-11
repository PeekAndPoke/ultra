package io.peekandpoke.ultra.slumber.builtin.objects

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.peekandpoke.ultra.reflection.kType
import io.peekandpoke.ultra.slumber.AwakerException
import io.peekandpoke.ultra.slumber.Codec

class NullCodecSpec : StringSpec({

    val codec = Codec.default

    "Awake Nothing type is refused (decision 1)" {
        shouldThrow<AwakerException> { codec.awake(kType<Nothing?>().type, "anything") }
    }

    "Awake Unit type is refused (decision 1)" {
        shouldThrow<AwakerException> { codec.awake(kType<Unit?>().type, "anything") }
    }

    "Slumber Nothing type returns null" {
        val result = codec.slumber(kType<Nothing?>().type, null)

        result shouldBe null
    }
})
