package io.peekandpoke.ultra.slumber.adjudication

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.peekandpoke.ultra.common.TypedAttributes
import io.peekandpoke.ultra.common.model.Redacted
import io.peekandpoke.ultra.common.model.RedactedSerializer
import io.peekandpoke.ultra.slumber.Awaker
import io.peekandpoke.ultra.slumber.AwakerException
import io.peekandpoke.ultra.slumber.Codec
import io.peekandpoke.ultra.slumber.SlumberConfig
import io.peekandpoke.ultra.slumber.SlumberModule
import io.peekandpoke.ultra.slumber.Slumberer
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlin.reflect.KType
import kotlin.reflect.typeOf

// ULTRA-00340 step D, cluster C-14 (the callers, part 7) and the closing sweep. Most of C-14 lives in consumer code
// (funktor/rest, ultra/vault, karango) and was adjudicated by probes there, run once and deleted. This spec holds what
// is reachable from ultra/slumber: the engine side of P7B-9 and P7C-6 (an awaker a module leaves unwrapped, as vault's
// StoredAwaker is), and P2B-15 (the kotlinx RedactedSerializer, ultra/common, on the classpath here; fixed in
// ULTRA-00384).

data class C14Doc(val id: String)

data class C14Docs(val items: List<C14Doc>)

data class C14Holder(val doc: C14Doc)

/** Mimics `VaultSlumberModule` for `Stored`: the awaker is NOT wrapped in `NonNullAwaker`. */
object C14UnwrappedModule : SlumberModule {
    private val docAwaker = object : Awaker {
        override fun awake(data: Any?, context: Awaker.Context): Any? =
            ((data as? Map<*, *>)?.get("id") as? String)?.let { C14Doc(it) }
    }

    override fun getAwaker(type: KType, attributes: TypedAttributes): Awaker? = when (type.classifier) {
        C14Doc::class -> docAwaker
        else -> null
    }

    override fun getSlumberer(type: KType, attributes: TypedAttributes): Slumberer? = null
}

@JvmInline
value class C14Email(val v: String)

/** What the kotlinx plugin generates for [C14Email]; ultra:slumber has the runtime but not the plugin. */
object C14EmailSerializer : KSerializer<C14Email> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("C14Email", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: C14Email) = encoder.encodeString(value.v)
    override fun deserialize(decoder: Decoder): C14Email = C14Email(decoder.decodeString())
}

/** Step D of ULTRA-00340, cluster C-14 and leftovers. */
class C14CallersSpec : StringSpec({

    "P7B-9 P7C-6 (decision 41): a module's unwrapped null for a present value is refused by the engine" {
        val codec = Codec(SlumberConfig.default.prependModules(C14UnwrappedModule))

        // The root: B2 (the contract `data != null implies returnsNotNull()`) holds now (F3; was null).
        shouldThrow<AwakerException> { codec.awake(typeOf<C14Doc>(), mapOf("x" to 1)) }

        // A List element: the engine checks every position (F3; was a list of nulls).
        shouldThrow<AwakerException> {
            codec.awake(typeOf<C14Docs>(), mapOf("items" to listOf(1, "x", emptyMap<String, Any?>())))
        }.path shouldBe "root.items[0]"

        // A stored null under the non-null element type still passes an unwrapped module: decision 11 (the engine
        // refuses a null for every non-null type) waits for vault (ULTRA-00382, `Stored` is deliberately unwrapped).
        knownDefect("decision 11") {
            shouldThrow<AwakerException> { codec.awake(typeOf<C14Docs>(), mapOf("items" to listOf(null))) }
        }

        // A data-class parameter, by contrast, refuses the null: DataClassAwaker counts it as missing.
        shouldThrow<AwakerException> {
            codec.awake(typeOf<C14Holder>(), mapOf("doc" to mapOf("x" to 1)))
        }
    }

    "P2B-15: the kotlinx RedactedSerializer rejects the placeholder for a value-class T, as Slumber does" {
        val placeholderJson = "\"${Redacted.PLACEHOLDER}\""

        // Slumber compares the raw node and refuses (today and after the fix).
        shouldThrow<AwakerException> {
            Codec.default.awake(typeOf<Redacted<C14Email>>(), Redacted.PLACEHOLDER)
        }

        // kotlinx compared the DECODED value, so C14Email("***redacted***") passed. Fixed in ULTRA-00384: it checks
        // the raw JSON token, as Slumber checks the raw node.
        shouldThrow<SerializationException> {
            Json.decodeFromString(RedactedSerializer(C14EmailSerializer), placeholderJson)
        }

        // A real value still reads, on both sides
        Json.decodeFromString(RedactedSerializer(C14EmailSerializer), "\"a@b.c\"").value shouldBe C14Email("a@b.c")
        Codec.default.awake(typeOf<Redacted<C14Email>>(), "a@b.c") shouldBe Redacted(C14Email("a@b.c"))
    }
})
