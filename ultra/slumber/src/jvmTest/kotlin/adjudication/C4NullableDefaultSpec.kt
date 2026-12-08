package io.peekandpoke.ultra.slumber.adjudication

import io.kotest.core.spec.style.StringSpec
import io.peekandpoke.ultra.slumber.Codec
import io.peekandpoke.ultra.slumber.awake
import io.peekandpoke.ultra.slumber.matrix.shouldEqualStrictly

// ULTRA-00340 step D, cluster C-4: a nullable parameter with a non-null default awakes to null when the key is
// absent or the value fails. The absent-key case is pinned for all 56 types by the "nullable default [D1]" column
// of matrix/RoundTripMatrixSpec.kt; this spec adds the present-but-unreadable case and the explicit null.

data class C4Theme(val theme: String? = "dark")

data class C4Flags(val notify: Boolean? = true, val tags: Set<String>? = emptySet())

/** Step D of ULTRA-00340, cluster C-4. */
class C4NullableDefaultSpec : StringSpec({

    val codec = Codec.default

    "P2A-2: an unreadable value falls back to the default, as for a non-null parameter with a default" {
        // slumber.md "Default parameter fallback": invalid data for a field with a default gives the default.
        knownDefect("P2A-2") {
            codec.awake(C4Theme::class, mapOf("theme" to listOf(1))) shouldEqualStrictly C4Theme()
        }
    }

    "an explicit null stays null (today and after the fix)" {
        codec.awake(C4Theme::class, mapOf("theme" to null)) shouldEqualStrictly C4Theme(theme = null)
        codec.awake(C4Flags::class, mapOf("notify" to null, "tags" to null)) shouldEqualStrictly
                C4Flags(notify = null, tags = null)
    }
})
