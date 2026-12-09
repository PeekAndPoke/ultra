package io.peekandpoke.ultra.slumber.adjudication

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.peekandpoke.ultra.slumber.AwakerException
import io.peekandpoke.ultra.slumber.Codec
import io.peekandpoke.ultra.slumber.awake
import io.peekandpoke.ultra.slumber.matrix.shouldEqualStrictly
import kotlinx.serialization.SerialName
import java.time.ZonedDateTime

// ULTRA-00340 step D, cluster C-15 (decision): a malformed value under a nullable or optional type silently
// becomes null or the default. Recorded as intended: slumber.md "Nullable vs non-nullable errors" and "Default
// parameter fallback", DataClassAwakerSpec ("nullable field and wrong data sent", "optional field and wrong data
// sent"). Per scalar type the nullable and optional cases are pinned in every cell of matrix/WrongTypeAwakeSpec.kt.
// These tests pin TODAY's behaviour per shape; they change only if the maintainer decides on a strict mode.

enum class C15Status { Active, Paused }

sealed interface C15Shape

@SerialName("circle")
data class C15Circle(val r: Int) : C15Shape

@SerialName("none")
data object C15None : C15Shape

data class C15Price(val price: Int?)

data class C15Doc(val status: C15Status?)

data class C15Shapes(val payload: C15Shape?, val other: C15Shape = C15None)

data class C15ShapeList(val shapes: List<C15Shape?>)

data class C15Address(val zip: String)

data class C15Person(val address: C15Address?)

data class C15Item(val status: C15Status)

data class C15Order(val items: List<C15Item> = emptyList())

data class C15Security(val secret: String, val ttl: Long)

data class C15Config(val security: C15Security = C15Security("default", 1))

data class C15Expiry(val until: ZonedDateTime?)

/** Step D of ULTRA-00340, cluster C-15: today's lenient behaviour, pinned for the maintainer's decision. */
class C15LenientAwakeSpec : StringSpec({

    val codec = Codec.default

    "P1B-1: a malformed scalar in a nullable field awakes to null" {
        codec.awake(C15Price::class, mapOf("price" to "12 EUR")) shouldEqualStrictly C15Price(null)
    }

    "P1B-1: an unknown enum constant in a nullable field awakes to null" {
        codec.awake(C15Doc::class, mapOf("status" to "Archived")) shouldEqualStrictly C15Doc(null)
    }

    "P3B-8 P3C-6: an unknown or missing identifier is an error under a nullable type (decision 1 (a), batch F4)" {
        shouldThrow<AwakerException> {
            codec.awake(C15Shapes::class, mapOf("payload" to mapOf("_type" to "old.Foo", "r" to 1)))
        }

        shouldThrow<AwakerException> { codec.awake(C15Shapes::class, mapOf("payload" to mapOf("r" to 1))) }

        shouldThrow<AwakerException> {
            codec.awake(C15ShapeList::class, mapOf("shapes" to listOf(mapOf("_type" to "old.Foo"))))
        }

        // Today: an optional field still swallows it and takes its default; strict mode (decision 1) is batch F3.
        codec.awake(
            C15Shapes::class,
            mapOf("payload" to null, "other" to mapOf("_type" to "typo")),
        ) shouldEqualStrictly C15Shapes(payload = null, other = C15None)
    }

    "P2B-2: a missing required key drops the whole optional section to its default" {
        codec.awake(C15Config::class, mapOf("security" to mapOf("secret" to "real"))) shouldEqualStrictly
                C15Config()
    }

    "P2B-2: one unreadable element drops the whole optional list to its default" {
        codec.awake(
            C15Order::class,
            mapOf("items" to listOf(mapOf("status" to "Active"), mapOf("status" to "Gone"))),
        ) shouldEqualStrictly C15Order(items = emptyList())
    }

    "P2B-7: a nullable data-class field absorbs a wrong shape but reports a bad nested value" {
        codec.awake(C15Person::class, mapOf("address" to emptyMap<String, Any?>())) shouldEqualStrictly
                C15Person(null)
        codec.awake(C15Person::class, mapOf("address" to "x")) shouldEqualStrictly C15Person(null)

        val e = shouldThrow<AwakerException> {
            codec.awake(C15Person::class, mapOf("address" to mapOf("zip" to null)))
        }
        // F2 (decision 42) message format.
        e.message?.lineSequence()?.first() shouldEqualStrictly "Cannot read root.address.zip: expected String, got null"
    }

    "P5C-6: a zone unknown to this JVM in a nullable temporal field awakes to null" {
        val input = mapOf("until" to mapOf("ts" to 0L, "timezone" to "Mars/Base"))

        codec.awake(C15Expiry::class, input) shouldEqualStrictly C15Expiry(null)
    }
})
