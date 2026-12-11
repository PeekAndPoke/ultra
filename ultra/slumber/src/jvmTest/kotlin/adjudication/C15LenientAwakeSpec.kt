package io.peekandpoke.ultra.slumber.adjudication

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.peekandpoke.ultra.slumber.AwakerException
import io.peekandpoke.ultra.slumber.Codec
import io.peekandpoke.ultra.slumber.awake
import io.peekandpoke.ultra.slumber.matrix.shouldEqualStrictly
import kotlinx.serialization.SerialName
import java.time.ZonedDateTime

// ULTRA-00340 step D, cluster C-15: a malformed value under a nullable or optional type silently became null or the
// default. Decision 1 ("strict everywhere", batch F3): a present but unreadable value is an AwakerException under a
// nullable or optional type too; only a real null or an absent key gives null or the default. The per-type cells are
// in matrix/WrongTypeAwakeSpec.kt. The test names keep the finding ids.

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

/** Step D of ULTRA-00340, cluster C-15, as decided: strict everywhere (decision 1). */
class C15LenientAwakeSpec : StringSpec({

    val codec = Codec.default

    "P1B-1: a malformed scalar in a nullable field is refused" {
        shouldThrow<AwakerException> { codec.awake(C15Price::class, mapOf("price" to "12 EUR")) }.path shouldEqualStrictly
                "root.price"
        codec.awake(C15Price::class, mapOf("price" to null)) shouldEqualStrictly C15Price(null)
    }

    "P1B-1: an unknown enum constant in a nullable field is refused" {
        shouldThrow<AwakerException> { codec.awake(C15Doc::class, mapOf("status" to "Archived")) }
    }

    "P3B-8 P3C-6: an unknown or missing identifier is an error under a nullable or optional type (decision 1 (a))" {
        shouldThrow<AwakerException> {
            codec.awake(C15Shapes::class, mapOf("payload" to mapOf("_type" to "old.Foo", "r" to 1)))
        }

        shouldThrow<AwakerException> { codec.awake(C15Shapes::class, mapOf("payload" to mapOf("r" to 1))) }

        shouldThrow<AwakerException> {
            codec.awake(C15ShapeList::class, mapOf("shapes" to listOf(mapOf("_type" to "old.Foo"))))
        }

        // The optional field no longer swallows it (F3; took its default before).
        shouldThrow<AwakerException> {
            codec.awake(C15Shapes::class, mapOf("payload" to null, "other" to mapOf("_type" to "typo")))
        }.path shouldEqualStrictly "root.other"

        // A null under the nullable list element is still null.
        codec.awake(C15ShapeList::class, mapOf("shapes" to listOf(null))) shouldEqualStrictly C15ShapeList(listOf(null))
    }

    "P2B-2: a missing required key in an optional section is an error, not the default" {
        shouldThrow<AwakerException> {
            codec.awake(C15Config::class, mapOf("security" to mapOf("secret" to "real")))
        }.message shouldEqualStrictly "Cannot read root.security: missing field 'ttl'"

        // An absent section still takes its default.
        codec.awake(C15Config::class, emptyMap<String, Any?>()) shouldEqualStrictly C15Config()
    }

    "P2B-2: one unreadable element of an optional list is an error, not the default" {
        shouldThrow<AwakerException> {
            codec.awake(
                C15Order::class,
                mapOf("items" to listOf(mapOf("status" to "Active"), mapOf("status" to "Gone"))),
            )
        }.path shouldEqualStrictly "root.items[1].status"
    }

    "P2B-7: a nullable data-class field reports a wrong shape and a bad nested value alike (decision 1 (b))" {
        shouldThrow<AwakerException> {
            codec.awake(C15Person::class, mapOf("address" to emptyMap<String, Any?>()))
        }.message shouldEqualStrictly "Cannot read root.address: missing field 'zip'"
        shouldThrow<AwakerException> {
            codec.awake(C15Person::class, mapOf("address" to "x"))
        }.message shouldEqualStrictly "Cannot read root.address: expected C15Address, got String"

        val e = shouldThrow<AwakerException> {
            codec.awake(C15Person::class, mapOf("address" to mapOf("zip" to null)))
        }
        // F2 (decision 42) message format.
        e.message?.lineSequence()?.first() shouldEqualStrictly "Cannot read root.address.zip: expected String, got null"

        codec.awake(C15Person::class, mapOf("address" to null)) shouldEqualStrictly C15Person(null)
    }

    "P5C-6: a zone unknown to this JVM in a nullable temporal field is refused" {
        val input = mapOf("until" to mapOf("ts" to 0L, "timezone" to "Mars/Base"))

        shouldThrow<AwakerException> { codec.awake(C15Expiry::class, input) }
    }
})
