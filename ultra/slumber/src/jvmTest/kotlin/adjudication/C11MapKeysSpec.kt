package io.peekandpoke.ultra.slumber.adjudication

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.peekandpoke.ultra.slumber.Codec
import io.peekandpoke.ultra.slumber.JsonUtil.toJsonElement
import io.peekandpoke.ultra.slumber.awake
import io.peekandpoke.ultra.slumber.matrix.shouldEqualStrictly
import io.peekandpoke.ultra.slumber.slumber
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.reflect.typeOf

// ULTRA-00340 step D, cluster C-11: map keys.

data class C11Stats(
    val perYear: Map<Int, Int>,
    val perId: Map<Long, String>,
    val flags: Map<Boolean, String>,
    val initials: Map<Char, String>,
)

/**
 * Step D of ULTRA-00340, cluster C-11. The REST (`SlumberRestCodec.serialize`) and Monko (`Document(slumbered)` through
 * the driver's codec registry) legs were probed once outside this module and deleted; see the ledger.
 */
class C11MapKeysSpec : StringSpec({

    val codec = Codec.default

    val stats = C11Stats(
        perYear = mapOf(2026 to 1),
        perId = mapOf(9L to "nine"),
        flags = mapOf(true to "yes"),
        initials = mapOf('a' to "alpha"),
    )

    "P4A-2 P4B-2 P6A-1 P6B-1 P7B-3: a slumbered map with non-String scalar keys renders as JSON" {
        knownDefect("P4A-2", IllegalArgumentException::class) {
            codec.slumber(stats).toJsonElement() shouldEqualStrictly JsonObject(
                mapOf(
                    "perYear" to JsonObject(mapOf("2026" to JsonPrimitive(1))),
                    "perId" to JsonObject(mapOf("9" to JsonPrimitive("nine"))),
                    "flags" to JsonObject(mapOf("true" to JsonPrimitive("yes"))),
                    "initials" to JsonObject(mapOf("a" to JsonPrimitive("alpha"))),
                )
            )
        }

        // Today: the keys keep their runtime type, which JsonUtil refuses naming it (F2; was a ClassCastException).
        val slumbered = codec.slumber(stats) as Map<*, *>
        (slumbered["perYear"] as Map<*, *>).keys.single() shouldEqualStrictly 2026
        shouldThrow<IllegalArgumentException> { slumbered.toJsonElement() }.message shouldEqualStrictly
                "Cannot convert a map key of type Int to a JSON object key"
    }

    "P4A-2 P7B-3: the string-keyed shape the REST read side accepts awakes" {
        // The direction that works: what a kotlinx client sends, and what any JSON store holds.
        codec.awake(
            typeOf<C11Stats>(),
            mapOf(
                "perYear" to mapOf("2026" to 1),
                "perId" to mapOf("9" to "nine"),
                "flags" to mapOf("true" to "yes"),
                "initials" to mapOf("a" to "alpha"),
            ),
        ) shouldEqualStrictly stats
    }

    "P6A-1 pin: a null map key fails in JsonUtil with an IllegalArgumentException (F2; was a raw NPE)" {
        shouldThrow<IllegalArgumentException> { mapOf(null to "a").toJsonElement() }.message shouldEqualStrictly
                "Cannot convert a map key of type null to a JSON object key"
    }
})
