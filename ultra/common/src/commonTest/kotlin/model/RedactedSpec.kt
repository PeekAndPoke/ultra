package io.peekandpoke.ultra.common.model

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.AbstractDecoder
import kotlinx.serialization.encoding.CompositeDecoder
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.modules.EmptySerializersModule
import kotlinx.serialization.modules.SerializersModule
import kotlin.jvm.JvmInline

@Serializable
private data class Inner(val region: String, val account: String)

@Serializable
private data class Conf(
    val issuer: String,
    val signingKey: Redacted<String>,
    val aws: Redacted<Inner>,
)

@Serializable
@JvmInline
private value class Email(val v: String)

@Serializable
private data class WithEmail(val email: Redacted<Email>)

/** A string-backed custom serializer: upper-cases on read, refuses anything but letters. */
private data class Code(val v: String)

private object CodeSerializer : KSerializer<Code> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("Code", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: Code) = encoder.encodeString(value.v)
    override fun deserialize(decoder: Decoder): Code {
        val raw = decoder.decodeString()
        require(raw.all { it.isLetter() }) { "Not a code: $raw" }
        return Code(raw.uppercase())
    }
}

/** A non-JSON format that only knows strings. */
@OptIn(ExperimentalSerializationApi::class)
private class StringOnlyDecoder(private val value: String) : AbstractDecoder() {
    override val serializersModule: SerializersModule = EmptySerializersModule()
    override fun decodeElementIndex(descriptor: SerialDescriptor): Int = CompositeDecoder.DECODE_DONE
    override fun decodeString(): String = value
}

/**
 * The kotlinx half of [Redacted]. The Slumber half lives in `ultra/slumber`, and the two must agree on
 * the placeholder — that is asserted there, against this constant.
 */
class RedactedSpec : StringSpec({

    val secret = "ka2fEBWhmjPFpaPhg5Iir6tAX1COT0lG"

    val conf = Conf(
        issuer = "app",
        signingKey = Redacted(secret),
        aws = Redacted(Inner(region = "eu-central-1", account = "SECRET-ACCOUNT")),
    )

    "serializing writes the placeholder and nothing of the value" {
        val json = Json.encodeToString(Conf.serializer(), conf)

        json shouldNotContain secret
        json shouldBe """{"issuer":"app","signingKey":"${Redacted.PLACEHOLDER}",""" +
                """"aws":"${Redacted.PLACEHOLDER}"}"""
    }

    "a SUBTREE is replaced wholesale, not walked into" {
        // The reason the type is generic at all: `Redacted<Inner>` must not emit `{region, account}`
        // with only the sensitive-looking leaves swapped.
        val json = Json.encodeToString(Conf.serializer(), conf)

        json shouldNotContain "SECRET-ACCOUNT"
        json shouldNotContain "eu-central-1"
        json shouldNotContain "region"
    }

    "deserializing yields the REAL value — the asymmetry is the contract" {
        val back = Json.decodeFromString(
            Conf.serializer(),
            """{"issuer":"app","signingKey":"$secret","aws":{"region":"eu","account":"acct"}}""",
        )

        back.signingKey.value shouldBe secret
        back.aws.value shouldBe Inner(region = "eu", account = "acct")
    }

    "a scalar round trip THROWS — loud beats silent" {
        // This used to assert the opposite ("DESTROYS the value — on purpose"). The reasoning behind
        // that was about config, which is loaded from HOCON and never written back. It did not cover a
        // Redacted in a stored entity or a request DTO, where a read-modify-write silently replaced a
        // live secret with the placeholder. Worse, the value that came back was a REAL Redacted holding
        // a publicly known constant — an app rebuilt from a dump would sign JWTs with it.
        //
        // The subtree case below always threw. This makes the scalar case agree, and Slumber's
        // RedactedAwaker rejects the placeholder identically — the two codecs must not disagree about
        // whether a secret survives.
        @Serializable
        data class Scalar(val signingKey: Redacted<String>)

        val once = Json.encodeToString(Scalar.serializer(), Scalar(Redacted(secret)))

        once shouldNotContain secret

        shouldThrow<SerializationException> {
            Json.decodeFromString(Scalar.serializer(), once)
        }
    }

    "a legitimate value that merely CONTAINS the placeholder text still round-trips" {
        // The check is equality, not containment — otherwise a passphrase that happens to embed the
        // marker would be unusable.
        @Serializable
        data class Scalar(val signingKey: Redacted<String>)

        val awkward = "prefix-${Redacted.PLACEHOLDER}-suffix"

        val back = Json.decodeFromString(
            Scalar.serializer(),
            """{"signingKey":"$awkward"}""",
        )

        back.signingKey.value shouldBe awkward
    }

    "a SUBTREE round trip throws rather than yielding a broken object" {
        // `Redacted<Inner>` writes a string, so reading it back through Inner's serializer cannot work.
        // Throwing is the better outcome and is therefore pinned: the alternative would be silently
        // handing back an `Inner` whose fields are invented. A redacted subtree is GONE, and code that
        // re-reads its own output should find that out loudly.
        val once = Json.encodeToString(Conf.serializer(), conf)

        shouldThrow<SerializationException> {
            Json.decodeFromString(Conf.serializer(), once)
        }
    }

    "a string-backed T (value class) refuses the placeholder too: the RAW token is checked (P2B-15)" {
        // Comparing the DECODED value missed this: Email("***redacted***") is not equal to the String
        // placeholder, so the placeholder came back as a real Redacted. Slumber checks the raw node.
        val ex = shouldThrow<SerializationException> {
            Json.decodeFromString(WithEmail.serializer(), """{"email":"${Redacted.PLACEHOLDER}"}""")
        }
        ex.message shouldContain "placeholder"

        // The same through the tree decoder, which is a different JsonDecoder
        shouldThrow<SerializationException> {
            Json.decodeFromJsonElement(
                RedactedSerializer(Email.serializer()),
                JsonPrimitive(Redacted.PLACEHOLDER),
            )
        }
    }

    "a string-backed T still reads a real value" {
        Json.decodeFromString(WithEmail.serializer(), """{"email":"a@b.c"}""").email.value shouldBe Email("a@b.c")
    }

    "a lenient Json refuses the UNQUOTED placeholder as well" {
        val lenient = Json { isLenient = true }

        @Serializable
        data class Scalar(val signingKey: Redacted<String>)

        // Guard: lenient really does read an unquoted token as the string, so the refusal below is ours
        lenient.decodeFromString(Scalar.serializer(), """{"signingKey":abc}""").signingKey.value shouldBe "abc"

        shouldThrow<SerializationException> {
            lenient.decodeFromString(Scalar.serializer(), """{"signingKey":${Redacted.PLACEHOLDER}}""")
        }
    }

    "a non-JSON format reads a real string-backed value (decision D1: format-agnostic)" {
        RedactedSerializer(String.serializer()).deserialize(StringOnlyDecoder("real")).value shouldBe "real"
        RedactedSerializer(Email.serializer()).deserialize(StringOnlyDecoder("a@b.c")).value shouldBe Email("a@b.c")
        RedactedSerializer(CodeSerializer).deserialize(StringOnlyDecoder("abc")).value shouldBe Code("ABC")
        RedactedSerializer(String.serializer().nullable).deserialize(StringOnlyDecoder("real")).value shouldBe "real"
    }

    "a non-JSON format refuses the placeholder for a string-backed T, before the inner serializer sees it" {
        val serializers = listOf(
            RedactedSerializer(String.serializer()),
            RedactedSerializer(Email.serializer()),
            RedactedSerializer(CodeSerializer),
            RedactedSerializer(String.serializer().nullable),
        )

        serializers.forEach { serializer ->
            val ex = shouldThrow<SerializationException> {
                serializer.deserialize(StringOnlyDecoder(Redacted.PLACEHOLDER))
            }
            ex.message shouldContain "placeholder"
        }
    }

    "an inner decode error never quotes the input (decision D2)" {
        val ex = shouldThrow<SerializationException> {
            Json.decodeFromJsonElement(RedactedSerializer(Int.serializer()), JsonPrimitive("s3cret"))
        }
        ex.message shouldNotContain "s3cret"
        ex.cause shouldBe null

        // The same on the non-JSON path
        val ex2 = shouldThrow<SerializationException> {
            RedactedSerializer(CodeSerializer).deserialize(StringOnlyDecoder("s3cret!"))
        }
        ex2.message shouldNotContain "s3cret"
        ex2.cause shouldBe null
    }

    "toString redacts — including inside an enclosing data class" {
        Redacted(secret).toString() shouldBe Redacted.PLACEHOLDER

        // The failure this prevents: `JwtConfig` carried a hand-written redacting toString() and looked
        // protected, while the serializer wrote the key in full. Here toString is safe by construction,
        // so an enclosing data class's generated toString cannot leak either.
        conf.toString() shouldNotContain secret
    }

    "equality is by value, so tests can assert on what was loaded" {
        Redacted("a") shouldBe Redacted("a")
        (Redacted("a") == Redacted("b")) shouldBe false
    }

    "hashCode is CONSTANT — it must not be a digest of the secret" {
        // String.hashCode() is cheap, well known and non-cryptographic, so returning it would hand out
        // a 32-bit oracle over the secret, offline-invertible for anything short or low-entropy. The
        // reachable sink found in review was BackgroundJobQueued.calcHash, whose fallback branch hashes
        // the raw object and persists the result as an admin-readable dedupeKey.
        Redacted("a").hashCode() shouldBe 0
        Redacted("a").hashCode() shouldBe Redacted("b").hashCode()

        // the equals/hashCode contract still holds in the direction that matters
        (Redacted("a") == Redacted("a")) shouldBe true
        Redacted("a").hashCode() shouldBe Redacted("a").hashCode()
    }
})
