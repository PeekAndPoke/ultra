package io.peekandpoke.ultra.slumber.adjudication

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.peekandpoke.ultra.slumber.AwakerException
import io.peekandpoke.ultra.slumber.Codec
import io.peekandpoke.ultra.slumber.awake
import io.peekandpoke.ultra.slumber.matrix.shouldEqualStrictly

// ULTRA-00340 step D, cluster C-4: a nullable parameter with a non-null default awoke to null when the key was
// absent (D1) and fell back when the value failed. Fixed in F3 by decision 9: an absent key gives the default (all 56
// types in the "nullable default" column of matrix/RoundTripMatrixSpec.kt), an explicit null gives null, and an
// unreadable value is an AwakerException (decision 1).

data class C4Theme(val theme: String? = "dark")

data class C4Flags(val notify: Boolean? = true, val tags: Set<String>? = emptySet())

/** Step D of ULTRA-00340, cluster C-4. */
class C4NullableDefaultSpec : StringSpec({

    val codec = Codec.default

    "P2A-2 (decision 9): an unreadable value is refused, it takes neither the default nor null" {
        shouldThrow<AwakerException> { codec.awake(C4Theme::class, mapOf("theme" to listOf(1))) }.path shouldEqualStrictly
                "root.theme"
    }

    "D1 (decision 9): an absent key takes the default, not null" {
        codec.awake(C4Theme::class, emptyMap<String, Any?>()) shouldEqualStrictly C4Theme()
        codec.awake(C4Flags::class, emptyMap<String, Any?>()) shouldEqualStrictly C4Flags()
    }

    "an explicit null stays null (today and after the fix)" {
        codec.awake(C4Theme::class, mapOf("theme" to null)) shouldEqualStrictly C4Theme(theme = null)
        codec.awake(C4Flags::class, mapOf("notify" to null, "tags" to null)) shouldEqualStrictly
                C4Flags(notify = null, tags = null)
    }
})
