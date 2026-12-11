package io.peekandpoke.funktor.rest.codec

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldMatch
import io.kotest.matchers.string.shouldNotContain
import io.peekandpoke.funktor.core.broker.CouldNotConvertException
import io.peekandpoke.ultra.datetime.MpZonedDateTime
import io.peekandpoke.ultra.reflection.kType
import io.peekandpoke.ultra.slumber.SlumberConfig
import java.util.SortedSet

/**
 * A request body is CLIENT-supplied: a value Slumber or a type's `init { require(...) }` refuses is a 400
 * ([CouldNotConvertException]), and its answer shows no value, no package and no input. A constructor's bug stays a
 * 500 (ULTRA-00053).
 */
class SlumberRestCodecSpec : StringSpec({

    val codec = SlumberRestCodec(SlumberConfig.default)

    val secret = "Secret-Marker-4711"

    "a valid body deserializes normally" {
        codec.deserialize(kType<Body>().type, """{"id":"ok","note":"n"}""") shouldBe
                Body(id = VcId("ok"), note = "n")
    }

    "a value class REJECTING the value yields CouldNotConvertException (→ 400, not 500)" {
        shouldThrow<CouldNotConvertException> {
            codec.deserialize(kType<Body>().type, """{"id":"","note":"n"}""")
        }
    }

    "the rejection message is kept for the log, the answer says why in fixed words and the simple type name" {
        val thrown = shouldThrow<CouldNotConvertException> {
            codec.deserialize(kType<Body>().type, """{"id":"  ","note":"n"}""")
        }

        thrown.message shouldBe
                "Could not convert request body to '${kType<Body>().type}': VcId must not be blank"

        withClue("an app's require text may quote the value: not the client message (ULTRA-00053 round 1)") {
            thrown.clientMessage shouldBe
                    "Could not convert request body to 'Body': a value does not satisfy its type's constraints"
        }
    }

    "a require text that ECHOES the input reaches neither the client message nor the type's package" {
        val thrown = shouldThrow<CouldNotConvertException> {
            codec.deserialize(kType<EchoingBody>().type, """{"code":"$secret"}""")
        }

        thrown.message shouldContain secret
        thrown.clientMessage shouldBe
                "Could not convert request body to 'EchoingBody': a value does not satisfy its type's constraints"
        thrown.clientMessage shouldNotContain secret
        thrown.clientMessage shouldNotContain "io.peekandpoke."
    }

    // ULTRA-00292: these were a 500 whose answer and log line quoted the whole body, a cleartext password included.

    "a body MISSING a required field is a client error, whose message names the path but no value" {
        val thrown = shouldThrow<CouldNotConvertException> {
            codec.deserialize(kType<Login>().type, """{"password":"$secret"}""")
        }

        // Slumber's line names the path and the missing field, no value (ULTRA-00340 decision 42).
        thrown.message shouldBe
                "Could not convert request body to '${kType<Login>().type}': Cannot read root: missing field 'email'"
        thrown.message shouldNotContain secret
        thrown.clientMessage shouldBe
                "Could not convert request body to 'Login': Cannot read root: missing field 'email'"
        withClue("nor does the cause, whose trace a superuser's answer shows (ULTRA-00300)") {
            thrown.stackTraceToString() shouldNotContain secret
        }
    }

    "a WRONG-TYPED field is a client error, whose message names no value" {
        val thrown = shouldThrow<CouldNotConvertException> {
            // The secret INSIDE the failing node: what Slumber's message quoted before ULTRA-00300.
            codec.deserialize(kType<Login>().type, """{"email":{"nested":"$secret"},"password":"x"}""")
        }

        thrown.message shouldNotContain secret
    }

    "a failure inside a MAP names no path: the raw key is part of it" {
        val thrown = shouldThrow<CouldNotConvertException> {
            codec.deserialize(kType<Attrs>().type, """{"attrs":{"$secret.with.dots":null}}""")
        }

        thrown.message shouldBe "Could not convert request body to '${kType<Attrs>().type}': " +
                "a value inside a map is missing or of the wrong type"

        withClue("nor does the cause: the 400 log and a superuser's trace show it (ULTRA-00053 round 3)") {
            thrown.stackTraceToString() shouldNotContain secret
        }
    }

    "a body that is NOT JSON is a client error, whose message does not quote it" {
        val thrown = shouldThrow<CouldNotConvertException> {
            codec.deserialize(kType<Login>().type, """{"email":"a@b.c","password":"$secret" oops""")
        }

        thrown.message shouldBe "Could not convert request body to '${kType<Login>().type}': the body is not valid JSON"

        withClue("nor does the cause: the 400 logs it with its trace, and kotlinx's message quotes the body") {
            thrown.stackTraceToString() shouldNotContain secret
        }

        withClue("the cause keeps none of kotlinx's text, only the offset it names (round 3: fail closed)") {
            thrown.cause.shouldNotBeNull().message shouldMatch Regex("Malformed JSON( at offset \\d+)?")
        }
    }

    "a require() in a plain data class init is normalized the same way" {
        shouldThrow<CouldNotConvertException> {
            codec.deserialize(kType<GuardedBody>().type, """{"amount":-1}""")
        }
    }

    "a constructor that throws anything but IllegalArgumentException or IllegalStateException is a 500" {
        // A server bug, not the client's value: its exception propagates (ULTRA-00053).
        shouldThrow<NullPointerException> {
            codec.deserialize(kType<Exploding>().type, """{"v":13}""")
        }

        shouldThrow<CouldNotConvertException> {
            codec.deserialize(kType<Exploding>().type, """{"v":-1}""")
        }.clientMessage shouldBe
                "Could not convert request body to 'Exploding': a value does not satisfy its type's constraints"
    }

    "a polymorphic discriminator that is missing or unknown answers fixed words, no identifier and no package" {
        listOf("""{"shape":{"r":1}}""", """{"shape":{"_type":"$secret","r":1}}""").forEach { body ->
            val thrown = shouldThrow<CouldNotConvertException> {
                codec.deserialize(kType<Drawing>().type, body)
            }

            withClue(body) {
                thrown.clientMessage shouldBe
                        "Could not convert request body to 'Drawing': the type discriminator is missing or unknown"
                thrown.clientMessage shouldNotContain "Circle"
                thrown.clientMessage shouldNotContain "io.peekandpoke."
                // The log keeps Slumber's line, the known identifiers with it.
                thrown.message shouldContain "${Shape.Circle::class.qualifiedName}"
                thrown.stackTraceToString() shouldNotContain secret
            }
        }
    }

    "a require refused under a MAP value answers the map words: the map arm wins" {
        val thrown = shouldThrow<CouldNotConvertException> {
            codec.deserialize(kType<IdMap>().type, """{"ids":{"$secret":"  "}}""")
        }

        thrown.message shouldBe "Could not convert request body to '${kType<IdMap>().type}': " +
                "a value inside a map is missing or of the wrong type"
        thrown.stackTraceToString() shouldNotContain secret
    }

    "a map KEY that does not read names no path" {
        val thrown = shouldThrow<CouldNotConvertException> {
            codec.deserialize(kType<IntKeys>().type, """{"m":{"$secret":"x"}}""")
        }

        thrown.message shouldBe "Could not convert request body to '${kType<IntKeys>().type}': " +
                "a value inside a map is missing or of the wrong type"
        thrown.stackTraceToString() shouldNotContain secret
    }

    "a failure in a map inside a list names no path" {
        val thrown = shouldThrow<CouldNotConvertException> {
            codec.deserialize(kType<Rows>().type, """{"rows":[{"$secret":null}]}""")
        }

        thrown.message shouldBe "Could not convert request body to '${kType<Rows>().type}': " +
                "a value inside a map is missing or of the wrong type"
        thrown.stackTraceToString() shouldNotContain secret
    }

    "a map key with escapes and over 64 characters names no path either" {
        val thrown = shouldThrow<CouldNotConvertException> {
            codec.deserialize(kType<Attrs>().type, """{"attrs":{"\"$secret\\${"x".repeat(70)}":null}}""")
        }

        thrown.message shouldBe "Could not convert request body to '${kType<Attrs>().type}': " +
                "a value inside a map is missing or of the wrong type"
        thrown.stackTraceToString() shouldNotContain secret
    }

    "a constructor bug under a MAP value is still a 500: the constructor arm wins over the map arm" {
        val thrown = shouldThrow<NullPointerException> {
            codec.deserialize(kType<ExplodingMap>().type, """{"m":{"$secret":{"v":13}}}""")
        }

        thrown.stackTraceToString() shouldNotContain secret
    }

    "a missing discriminator under a MAP value answers the map words: the map arm wins over the discriminator arm" {
        val thrown = shouldThrow<CouldNotConvertException> {
            codec.deserialize(kType<ShapeMap>().type, """{"shapes":{"$secret":{"r":1}}}""")
        }

        thrown.message shouldBe "Could not convert request body to '${kType<ShapeMap>().type}': " +
                "a value inside a map is missing or of the wrong type"
        thrown.stackTraceToString() shouldNotContain secret
    }

    "a failure with another cause, not from a constructor, stays a 400 with Slumber's line" {
        val thrown = shouldThrow<CouldNotConvertException> {
            codec.deserialize(kType<PlainSet>().type, """{"items":[{"x":1}]}""")
        }

        thrown.clientMessage shouldBe "Could not convert request body to 'PlainSet': " +
                "Cannot read root.items[0]: Plain cannot be stored in a sorted set"
        (thrown.cause?.cause is ClassCastException) shouldBe true
    }

    "a require text holding the map quote is the require words: only the path tells a map" {
        val thrown = shouldThrow<CouldNotConvertException> {
            codec.deserialize(kType<EchoingBody>().type, """{"code":"[\"$secret"}""")
        }

        thrown.clientMessage shouldBe
                "Could not convert request body to 'EchoingBody': a value does not satisfy its type's constraints"
    }

    // ULTRA-00294: the date awakers threw on a zone they could not read, which made this a 500.
    "a date whose zone is unknown, missing or not a string is a client error, naming the path and not the value" {
        listOf(""""$secret"""", "42", null).forEach { zone ->
            val tz = zone?.let { ""","timezone":$it""" } ?: ""
            val thrown = shouldThrow<CouldNotConvertException> {
                codec.deserialize(kType<Meeting>().type, """{"at":{"ts":1649116800000$tz}}""")
            }

            withClue("zone $zone") {
                thrown.message shouldBe "Could not convert request body to '${kType<Meeting>().type}': " +
                        "Cannot read root.at: expected MpZonedDateTime, got Map"
                thrown.message shouldNotContain secret
                thrown.clientMessage shouldNotContain secret
            }
        }
    }
})

@JvmInline
value class VcId(val value: String) {
    init {
        require(value.isNotBlank()) { "VcId must not be blank" }
    }
}

data class Body(val id: VcId, val note: String)

data class Login(val email: String, val password: String)

data class Attrs(val attrs: Map<String, String>)

data class Meeting(val at: MpZonedDateTime)

/** An app type whose require text quotes the caller's value. */
data class EchoingBody(val code: String) {
    init {
        require(code.length < 5) { "Code '$code' is too long" }
    }
}

data class GuardedBody(val amount: Int) {
    init {
        require(amount >= 0) { "amount must not be negative" }
    }
}

/** An `init` with a `require` and a bug: 13 throws a NullPointerException. */
data class Exploding(val v: Int) {
    init {
        require(v >= 0) { "v must not be negative" }
        if (v == 13) throw NullPointerException("unlucky")
    }
}

/** Children without @SerialName: their identifiers are qualified class names. */
sealed interface Shape {
    data class Circle(val r: Int) : Shape

    data class Square(val s: Int) : Shape
}

data class Drawing(val shape: Shape)

data class IdMap(val ids: Map<String, VcId>)

data class IntKeys(val m: Map<Int, String>)

data class Rows(val rows: List<Map<String, String>>)

data class ExplodingMap(val m: Map<String, Exploding>)

data class ShapeMap(val shapes: Map<String, Shape>)

/** Not Comparable: a sorted set cannot hold it. */
data class Plain(val x: Int)

data class PlainSet(val items: SortedSet<Plain>)
