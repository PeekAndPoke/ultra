@file:OptIn(ExperimentalSerializationApi::class)

package io.peekandpoke.ultra.common.model

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlinx.serialization.Contextual
import kotlinx.serialization.ContextualSerializer
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.MissingFieldException
import kotlinx.serialization.SerialName
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.descriptors.element
import kotlinx.serialization.encoding.AbstractDecoder
import kotlinx.serialization.encoding.CompositeDecoder
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.encoding.decodeStructure
import kotlinx.serialization.encoding.encodeStructure
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonTransformingSerializer
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.modules.EmptySerializersModule
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.properties.Properties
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

/** Not string-backed by its descriptor, yet yields a String: only the decoded check can catch it. */
private object SneakyAnySerializer : KSerializer<Any> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("SneakyAny")
    override fun serialize(encoder: Encoder, value: Any) = encoder.encodeString(value.toString())
    override fun deserialize(decoder: Decoder): Any = decoder.decodeString()
}

/** Registered contextually only, as `@Contextual ApiToken` would be. */
private class ApiToken(val v: String)

private object ApiTokenSerializer : KSerializer<ApiToken> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("ApiToken", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: ApiToken) = encoder.encodeString(value.v)
    override fun deserialize(decoder: Decoder): ApiToken = ApiToken(decoder.decodeString())
}

private val apiTokenModule = SerializersModule { contextual(ApiToken::class, ApiTokenSerializer) }

@Serializable
@JvmInline
private value class Checked(val v: String) {
    init {
        check(v.startsWith("ok")) { "bad $v" }
    }
}

@Serializable
@JvmInline
private value class Wrapped(val email: Email)

@Serializable
private data class PropsConf(
    val plain: Redacted<String>,
    val email: Redacted<Email>,
    val nullableEmail: Redacted<Email?>,
    val deep: Redacted<Wrapped>,
    val emails: List<Redacted<Email>>,
    val aws: Redacted<Inner>,
    val maybe: Redacted<String?>? = null,
    val maybeInner: Redacted<String?> = Redacted("default"),
)

@Serializable
@JvmInline
private value class ApiKey(val v: String)

@Serializable
private data class KeyConf(val key: Redacted<@Contextual ApiKey>)

@Serializable
@JvmInline
private value class TokenBox(@Contextual val t: ApiToken)

@Serializable
private data class IntConf(val n: Redacted<Int>)

private data class Box<T>(val v: T)

private class BoxSerializer<T>(private val t: KSerializer<T>) : KSerializer<Box<T>> {
    override val descriptor: SerialDescriptor = t.descriptor
    override fun serialize(encoder: Encoder, value: Box<T>) = t.serialize(encoder, value.v)
    override fun deserialize(decoder: Decoder): Box<T> = Box(t.deserialize(decoder))
}

/** Reads `{"v": x}` as `x`: the raw token is an object, only the decoded value can be checked. */
private object UnwrapV : JsonTransformingSerializer<String>(String.serializer()) {
    override fun transformDeserialize(element: JsonElement): JsonElement = element.jsonObject.getValue("v")
}

@Serializable
private sealed class Shape {
    @Serializable
    @SerialName("circle")
    data class Circle(val r: Int) : Shape()
}

private data class Maybe(val v: String?)

/** Reads its String through `decodeNullableSerializableValue`, not `decodeString()` directly. */
private object MaybeSerializer : KSerializer<Maybe> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("Maybe", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: Maybe) = encoder.encodeString(value.v.orEmpty())
    override fun deserialize(decoder: Decoder): Maybe =
        Maybe(decoder.decodeNullableSerializableValue(String.serializer().nullable))
}

/** Throws a MissingFieldException whose message and cause quote the input. */
private object LeakyMissingSerializer : KSerializer<String> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("Leaky", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: String) = encoder.encodeString(value)
    // The constructor with a cause is deprecated at error level; a format or a hand-written serializer may still use it
    @Suppress("DEPRECATION_ERROR")
    override fun deserialize(decoder: Decoder): String =
        throw MissingFieldException(listOf("f"), "s3cret", RuntimeException("s3cret"))
}

/** A structure with one String element, read with `decodeStringElement`: the guard does not see it. */
private object StructStringSerializer : KSerializer<Any> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("StructString") {
        element<String>("v")
    }
    override fun serialize(encoder: Encoder, value: Any) =
        encoder.encodeStructure(descriptor) { encodeStringElement(descriptor, 0, value.toString()) }
    override fun deserialize(decoder: Decoder): Any = decoder.decodeStructure(descriptor) {
        decodeElementIndex(descriptor)
        decodeStringElement(descriptor, 0)
    }
}

@Serializable
private data class AnyConf(val x: Redacted<@Serializable(with = StructStringSerializer::class) Any>)

/** A non-JSON format that holds one string, or null. */
private class StringOnlyDecoder(
    private val value: String?,
    override val serializersModule: SerializersModule = EmptySerializersModule(),
) : AbstractDecoder() {
    override fun decodeElementIndex(descriptor: SerialDescriptor): Int = CompositeDecoder.DECODE_DONE
    override fun decodeNotNullMark(): Boolean = value != null
    override fun decodeString(): String = value ?: throw SerializationException("null")
}

private val propsValid = mapOf(
    "plain" to "p",
    "email" to "a@b.c",
    "nullableEmail" to "n@b.c",
    "deep" to "d@b.c",
    "emails.0" to "x@b.c",
    "emails.1" to "y@b.c",
    "aws.region" to "eu",
    "aws.account" to "acct",
)

/**
 * A format whose value-class layer is a DIFFERENT decoder (as for formats that encode inline values
 * specially): the string is only reachable through one `decodeInline` per layer.
 */
private class InlineAwareDecoder(private val value: String, private val depth: Int) : AbstractDecoder() {
    override val serializersModule: SerializersModule = EmptySerializersModule()
    override fun decodeElementIndex(descriptor: SerialDescriptor): Int = CompositeDecoder.DECODE_DONE
    override fun decodeInline(descriptor: SerialDescriptor): Decoder = InlineAwareDecoder(value, depth - 1)
    override fun decodeString(): String =
        if (depth == 0) value else throw SerializationException("$depth value-class layers left")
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

    "an error of the inner serializer (type or validation) never quotes the input (decision D2)" {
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

    "a contextual string-backed T on a non-JSON format: resolved, so the placeholder is refused (R2-1)" {
        val serializer = RedactedSerializer(ContextualSerializer(ApiToken::class))

        serializer.deserialize(StringOnlyDecoder("tok", apiTokenModule)).value.v shouldBe "tok"

        val ex = shouldThrow<SerializationException> {
            serializer.deserialize(StringOnlyDecoder(Redacted.PLACEHOLDER, apiTokenModule))
        }
        ex.message shouldContain "placeholder"
    }

    "a lying class descriptor that reads decodeString() is refused by the guard (R2-1, D3)" {
        RedactedSerializer(SneakyAnySerializer).deserialize(StringOnlyDecoder("real")).value shouldBe "real"

        val ex = shouldThrow<SerializationException> {
            RedactedSerializer(SneakyAnySerializer).deserialize(StringOnlyDecoder(Redacted.PLACEHOLDER))
        }
        ex.message shouldContain "placeholder"
    }

    "a null for a nullable string-backed T on a non-JSON format reads as Redacted(null)" {
        RedactedSerializer(String.serializer().nullable).deserialize(StringOnlyDecoder(null)).value shouldBe null
    }

    "any inner exception is masked, e.g. a value-class init check (R2-2)" {
        val ex = shouldThrow<SerializationException> {
            Json.decodeFromString(RedactedSerializer(Checked.serializer()), "\"s3cret\"")
        }
        ex.message shouldNotContain "s3cret"
        ex.cause shouldBe null

        Json.decodeFromString(RedactedSerializer(Checked.serializer()), "\"ok-1\"").value shouldBe Checked("ok-1")
    }

    "a missing field stays a MissingFieldException that names the field, not its sibling's value (R3 M2)" {
        val ex = shouldThrow<MissingFieldException> {
            Json.decodeFromJsonElement(
                RedactedSerializer(Inner.serializer()),
                Json.parseToJsonElement("""{"region":"s3cret"}"""),
            )
        }
        ex.missingFields shouldBe listOf("account")
        ex.cause shouldBe null
        ex.message shouldNotContain "s3cret"

        // Through the streaming decoder, which may wrap it: no message in the chain quotes the input
        val streamed = shouldThrow<SerializationException> {
            Json.decodeFromString(RedactedSerializer(Inner.serializer()), """{"region":"s3cret"}""")
        }
        generateSequence<Throwable>(streamed) { it.cause }.forEach { it.message.orEmpty() shouldNotContain "s3cret" }
        streamed.message shouldContain "account"
    }

    "D2 on the non-JSON path: Properties masks the input and keeps only missing field names (R3 M3)" {
        val ex = shouldThrow<SerializationException> {
            Properties.decodeFromStringMap(IntConf.serializer(), mapOf("n" to "s3cret"))
        }
        generateSequence<Throwable>(ex) { it.cause }.forEach { it.message.orEmpty() shouldNotContain "s3cret" }

        val missing = shouldThrow<SerializationException> {
            Properties.decodeFromStringMap(
                PropsConf.serializer(),
                propsValid - "aws.account" + ("aws.region" to "s3cret"),
            )
        }
        generateSequence<Throwable>(missing) { it.cause }.forEach { it.message.orEmpty() shouldNotContain "s3cret" }
        missing.message shouldContain "account"
    }

    "an UNREGISTERED @Contextual value class falls back to its own serializer, still guarded (R3-1, D3)" {
        val real = Properties.decodeFromStringMap(KeyConf.serializer(), mapOf("key" to "k-1"))
        real.key.value shouldBe ApiKey("k-1")

        shouldThrow<SerializationException> {
            Properties.decodeFromStringMap(KeyConf.serializer(), mapOf("key" to Redacted.PLACEHOLDER))
        }.message shouldContain "placeholder"

        // The same with the toy decoder and the fallback spelled out
        val serializer = RedactedSerializer(ContextualSerializer(ApiKey::class, ApiKey.serializer(), emptyArray()))
        shouldThrow<SerializationException> {
            serializer.deserialize(StringOnlyDecoder(Redacted.PLACEHOLDER))
        }.message shouldContain "placeholder"
    }

    "a @Contextual field inside a value-class layer is guarded (R3-1, D3)" {
        val serializer = RedactedSerializer(TokenBox.serializer())

        serializer.deserialize(StringOnlyDecoder("tok", apiTokenModule)).value.t.v shouldBe "tok"

        shouldThrow<SerializationException> {
            serializer.deserialize(StringOnlyDecoder(Redacted.PLACEHOLDER, apiTokenModule))
        }.message shouldContain "placeholder"
    }

    "a generic contextual provider works and is guarded (R3 M1)" {
        val module = SerializersModule { contextual(Box::class) { args -> BoxSerializer(args[0]) } }
        val serializer = RedactedSerializer(ContextualSerializer(Box::class, null, arrayOf(String.serializer())))

        serializer.deserialize(StringOnlyDecoder("x", module)).value shouldBe Box("x")

        shouldThrow<SerializationException> {
            serializer.deserialize(StringOnlyDecoder(Redacted.PLACEHOLDER, module))
        }.message shouldContain "placeholder"
    }

    "a structured T whose own String field holds the placeholder is NOT refused by the outer guard (D3)" {
        // Fields of a structured T are that type's business; a nested Redacted would guard itself.
        val back = Properties.decodeFromStringMap(
            PropsConf.serializer(),
            propsValid + ("aws.region" to Redacted.PLACEHOLDER),
        )
        back.aws.value shouldBe Inner(region = Redacted.PLACEHOLDER, account = "acct")
    }

    "the decoded check after every branch: a JsonTransformingSerializer yielding the placeholder (R3, D3)" {
        Json.decodeFromString(RedactedSerializer(UnwrapV), """{"v":"real"}""").value shouldBe "real"

        shouldThrow<SerializationException> {
            Json.decodeFromString(RedactedSerializer(UnwrapV), """{"v":"${Redacted.PLACEHOLDER}"}""")
        }.message shouldContain "placeholder"
    }

    "a real tag-based format (Properties) reads every shape (R2-4)" {
        val back = Properties.decodeFromStringMap(PropsConf.serializer(), propsValid)

        back.plain.value shouldBe "p"
        back.email.value shouldBe Email("a@b.c")
        back.nullableEmail.value shouldBe Email("n@b.c")
        back.deep.value shouldBe Wrapped(Email("d@b.c"))
        back.emails.map { it.value } shouldBe listOf(Email("x@b.c"), Email("y@b.c"))
        back.aws.value shouldBe Inner(region = "eu", account = "acct")
        back.maybe shouldBe null
        back.maybeInner.value shouldBe "default"

        val present = Properties.decodeFromStringMap(PropsConf.serializer(), propsValid + ("maybe" to "m"))
        present.maybe?.value shouldBe "m"
    }

    "a real tag-based format (Properties) refuses the placeholder in each string-backed position (R2-4)" {
        listOf("plain", "email", "nullableEmail", "deep", "emails.1", "maybe", "maybeInner").forEach { key ->
            val ex = shouldThrow<SerializationException> {
                Properties.decodeFromStringMap(PropsConf.serializer(), propsValid + (key to Redacted.PLACEHOLDER))
            }
            ex.message shouldContain "placeholder"
        }
    }

    "a value class is read through one decodeInline per layer (R2-4)" {
        RedactedSerializer(Email.serializer()).deserialize(InlineAwareDecoder("a@b.c", 1)).value shouldBe
                Email("a@b.c")
        RedactedSerializer(Wrapped.serializer()).deserialize(InlineAwareDecoder("d@b.c", 2)).value shouldBe
                Wrapped(Email("d@b.c"))

        shouldThrow<SerializationException> {
            RedactedSerializer(Wrapped.serializer()).deserialize(InlineAwareDecoder(Redacted.PLACEHOLDER, 2))
        }.message shouldContain "placeholder"
    }

    "a polymorphic T on JSON keeps the caller's Json configuration, array polymorphism included (R3 M4)" {
        val serializer = RedactedSerializer(Shape.serializer())

        Json.decodeFromString(serializer, """{"type":"circle","r":1}""").value shouldBe Shape.Circle(1)

        val arrayJson = Json { useArrayPolymorphism = true }
        arrayJson.decodeFromString(serializer, """["circle",{"r":1}]""").value shouldBe Shape.Circle(1)
    }

    "a custom serializer reading through decodeNullableSerializableValue is guarded (R4 M3a)" {
        RedactedSerializer(MaybeSerializer).deserialize(StringOnlyDecoder("real")).value shouldBe Maybe("real")

        shouldThrow<SerializationException> {
            RedactedSerializer(MaybeSerializer).deserialize(StringOnlyDecoder(Redacted.PLACEHOLDER))
        }.message shouldContain "placeholder"
    }

    "a MissingFieldException from the inner serializer keeps only its field names (R4 M3b)" {
        val ex = shouldThrow<MissingFieldException> {
            RedactedSerializer(LeakyMissingSerializer).deserialize(StringOnlyDecoder("x"))
        }
        ex.missingFields shouldBe listOf("f")
        generateSequence<Throwable>(ex) { it.cause }.forEach { it.message.orEmpty() shouldNotContain "s3cret" }
    }

    "the decoded check on a non-JSON format: a String read inside a structure is refused (R4 M3c)" {
        Properties.decodeFromStringMap(AnyConf.serializer(), mapOf("x.v" to "real")).x.value shouldBe "real"

        shouldThrow<SerializationException> {
            Properties.decodeFromStringMap(AnyConf.serializer(), mapOf("x.v" to Redacted.PLACEHOLDER))
        }.message shouldContain "placeholder"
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
