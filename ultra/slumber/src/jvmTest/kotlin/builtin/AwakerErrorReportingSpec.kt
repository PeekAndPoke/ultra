package io.peekandpoke.ultra.slumber.builtin

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.peekandpoke.ultra.slumber.AwakerException
import io.peekandpoke.ultra.slumber.Codec
import io.peekandpoke.ultra.slumber.awake
import kotlin.reflect.typeOf

/** A sealed root, as an auth record is: its `_type` picks the subtype. */
sealed class ReportedRecord {
    data class Password(val ownerId: String, val token: String) : ReportedRecord()
}

class AwakerErrorReportingSpec : StringSpec({

    "The message names path and reason, the parts are structured, the input is never quoted (ULTRA-00300)" {

        val secret = "awaker-secret-\$2b\$10\$hash-of-the-password"

        data class Simple(
            val a: Int,
            val token: String,
        )

        val input = mapOf("token" to secret)

        val ex = shouldThrow<AwakerException> {
            Codec.default.awake(Simple::class, input)
        }

        println("ULTRA-00300 experiment C1 (missing field):\n${ex.stackTraceToString()}")

        ex.stackTraceToString() shouldNotContain secret
        // ULTRA-00340 decision 42: one short line; the structured parts and the logs carry the rest.
        ex.message shouldBe "Cannot read root: missing field 'a'"
        ex.path shouldBe "root"
        ex.reason shouldBe "missing field 'a'"
        ex.expectedType shouldBe typeOf<Simple>()
        ex.rootType shouldBe typeOf<Simple>()
        ex.logs shouldBe listOf("  - 'root': ${typeOf<Simple>()}: missing field 'a'")

        withClue("the input stays on the exception for code that wants it") {
            ex.input shouldBe input
        }
    }

    "A record whose _type was removed is not quoted either (ULTRA-00300)" {

        val secret = "awaker-secret-\$2b\$10\$hash-of-the-password"

        val stored = mapOf("ownerId" to "users/1", "token" to secret)

        val ex = shouldThrow<AwakerException> {
            Codec.default.awake(ReportedRecord::class, stored)
        }

        println("ULTRA-00300 experiment C2 (_type removed):\n${ex.stackTraceToString()}")

        ex.stackTraceToString() shouldNotContain secret
        // Names the discriminator and the known identifiers since ULTRA-00340 F4 (E9); still never the input.
        ex.message shouldBe "Cannot read root: the discriminator '_type' is missing (known identifiers: " +
                "'${ReportedRecord.Password::class.qualifiedName}')"
        ex.input shouldBe stored
    }

    "Missing parameters must be reported for simple data class" {

        data class Simple(
            val a: Int,
            val b: String,
        )

        val codec = Codec.default

        val ex = shouldThrow<AwakerException> {
            codec.awake(
                Simple::class,
                mapOf(
                    "a" to 100,
                )
            )
        }

        ex.message shouldBe "Cannot read root: missing field 'b'"
    }

    "Wrong parameters must be reported for simple data class" {

        data class Simple(
            val a: Int,
            val b: String,
        )

        val codec = Codec.default

        val ex = shouldThrow<AwakerException> {
            codec.awake(
                Simple::class,
                mapOf(
                    "a" to "xyz",
                    "b" to "xyz",
                )
            )
        }

        // P1A-12: a wrong type is named as such, not as a null.
        ex.message shouldBe "Cannot read root.a: expected Int, got String"
    }

    "Missing parameters must be reported for nested data class" {

        data class Child(
            val a: Int,
            val b: String,
        )

        data class Container(
            val a: Int,
            val child: Child,
        )

        val codec = Codec.default

        val ex = shouldThrow<AwakerException> {
            codec.awake(
                Container::class,
                mapOf(
                    "a" to 100,
                    "child" to mapOf(
                        "a" to 100,
                    )
                )
            )
        }

        ex.message shouldBe "Cannot read root.child: missing field 'b'"
        ex.logs shouldBe listOf("  - 'root.child': ${typeOf<Child>()}: missing field 'b'")
    }

    "Error in collection element reports path with index" {

        data class Container(
            val items: List<Int>,
        )

        val codec = Codec.default

        val ex = shouldThrow<AwakerException> {
            codec.awake(
                Container::class,
                mapOf(
                    "items" to listOf(1, null, 3)
                )
            )
        }

        ex.message shouldBe "Cannot read root.items[1]: expected Int, got null"
    }

    "Error in deeply nested structure (3+ levels) reports full path" {

        data class Level3(val value: Int)
        data class Level2(val level3: Level3)
        data class Level1(val level2: Level2)

        val codec = Codec.default

        val ex = shouldThrow<AwakerException> {
            codec.awake(
                Level1::class,
                mapOf(
                    "level2" to mapOf(
                        "level3" to mapOf(
                            "value" to "not_an_int"
                        )
                    )
                )
            )
        }

        ex.message shouldBe "Cannot read root.level2.level3.value: expected Int, got String"
    }
})
