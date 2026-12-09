package io.peekandpoke.ultra.slumber.adjudication

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.types.shouldBeInstanceOf
import io.peekandpoke.ultra.common.TypedAttributes
import io.peekandpoke.ultra.slumber.Awaker
import io.peekandpoke.ultra.slumber.Codec
import io.peekandpoke.ultra.slumber.SlumberConfig
import io.peekandpoke.ultra.slumber.SlumberModule
import io.peekandpoke.ultra.slumber.Slumberer
import io.peekandpoke.ultra.slumber.matrix.shouldEqualStrictly
import java.util.concurrent.ConcurrentMap
import kotlin.reflect.KType
import kotlin.reflect.typeOf

// ULTRA-00340 step D, cluster C-7: concurrency of the resolution caches.

/** A type no module can awake: not a data class, and its constructor takes parameters. */
class C7Unresolvable(val x: Int)

/**
 * Step D of ULTRA-00340, cluster C-7. The race itself is measured by `AdjudicationProbeSpec` (tagged, out of the
 * normal run); the markers here state the structural property a fix must give, as a race cannot be shown
 * deterministically.
 */
class C7ConcurrencySpec : StringSpec({

    "P1A-1 P1C-7 P7A-1 A1: the Lookup maps are safe for concurrent writers" {
        // A fix by a lock instead of a concurrent map replaces these assertions.
        knownDefect("P1A-1") {
            val lookup = SlumberConfig.Lookup()

            lookup.awakers.shouldBeInstanceOf<ConcurrentMap<*, *>>()
            lookup.slumberers.shouldBeInstanceOf<ConcurrentMap<*, *>>()
        }

        // Today: plain LinkedHashMaps.
        SlumberConfig.Lookup().awakers::class shouldEqualStrictly LinkedHashMap::class
    }

    "A4 P1A-1 P7A-1: the process-wide class2typeCache is safe for concurrent writers" {
        // A fix by ClassValue removes the field: that counts as fixed.
        knownDefect("A4") {
            val field = try {
                Codec::class.java.getDeclaredField("class2typeCache").also { it.isAccessible = true }
            } catch (_: NoSuchFieldException) {
                null
            }

            field?.get(null)?.shouldBeInstanceOf<ConcurrentMap<*, *>>()
        }
    }

    // Pinned today /////////////////////////////////////////////////////////////////////////////////////////////

    "A5 pin: two configs built from the same modules are never equal, the Lookup takes part in equals" {
        val a = SlumberConfig.default.copy(lookup = SlumberConfig.Lookup())
        val b = SlumberConfig.default.copy(lookup = SlumberConfig.Lookup())

        (a == b) shouldEqualStrictly false
        (a.copy(lookup = b.lookup) == b) shouldEqualStrictly true
    }

    // Changed by ULTRA-00340 decision 49 ("Null reads, present loud", ULTRA-00383 round 3): the awaker side no
    // longer fails at resolution. A type no module resolves gets a cached NoCodecAwaker; the slumberer side still
    // re-resolves on every call.
    "A6 pin: a type no module resolves is resolved once; a present value fails with IllegalStateException" {
        var calls = 0
        val counting = object : SlumberModule {
            override fun getAwaker(type: KType, attributes: TypedAttributes): Awaker? {
                if (type == typeOf<C7Unresolvable>()) calls++
                return null
            }

            override fun getSlumberer(type: KType, attributes: TypedAttributes): Slumberer? = null
        }

        val config = SlumberConfig.default.prependModules(counting)
        val codec = config.codec()

        repeat(3) {
            shouldThrow<IllegalStateException> { codec.awake(typeOf<C7Unresolvable>(), mapOf("x" to 1)) }
        }
        codec.awake(typeOf<C7Unresolvable?>(), null) shouldEqualStrictly null

        calls shouldEqualStrictly 1
        config.lookup.awakers.containsKey(typeOf<C7Unresolvable>()) shouldEqualStrictly true
    }
})
