package io.peekandpoke.ultra.slumber.adjudication

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.peekandpoke.ultra.slumber.AwakerException
import io.peekandpoke.ultra.slumber.Codec
import io.peekandpoke.ultra.slumber.JsonUtil.toJsonElement
import io.peekandpoke.ultra.slumber.JsonUtil.unwrap
import io.peekandpoke.ultra.slumber.PolymorphicChildrenToSerializers
import io.peekandpoke.ultra.slumber.SlumbererException
import io.peekandpoke.ultra.slumber.awake
import io.peekandpoke.ultra.slumber.matrix.shouldEqualStrictly
import io.peekandpoke.ultra.slumber.slumber
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import java.math.BigInteger
import kotlin.reflect.KClass
import kotlin.reflect.typeOf

// ULTRA-00340 step D, cluster C-13: kotlinx interop.

data class C13Holder(val value: JsonPrimitive)

data class C13Secret(val user: String, val password: String)

open class C13Base

class C13ChildA : C13Base()

/** Stand-in serializer; the Set behaviour under test never calls it. */
object C13StubSerializer : KSerializer<C13ChildA> {
    override val descriptor = PrimitiveSerialDescriptor("C13ChildA", PrimitiveKind.STRING)

    override fun deserialize(decoder: Decoder): C13ChildA = error("stub")

    override fun serialize(encoder: Encoder, value: C13ChildA) = error("stub")
}

/**
 * Step D of ULTRA-00340, cluster C-13. Each test states the correct behaviour behind a [knownDefect] marker; a
 * `// Today:` pin after the marker records what happens now. The cost of `unwrap` is measured in
 * `AdjudicationProbeSpec`; its stack depth in run D3 (C-9, P7C-2).
 */
class C13KotlinxInteropSpec : StringSpec({

    val codec = Codec.default

    fun unwrapped(json: String): Any? = Json.parseToJsonElement(json).unwrap()

    // JsonUtil.unwrap, the request body's text layer ////////////////////////////////////////////////////////////

    "P6A-4 P6B-4 P6C-1: unwrap refuses a number that is not finite" {
        // Fixed in F2:
        shouldThrow<SerializationException> { unwrapped("[1e999]") }
        shouldThrow<SerializationException> { unwrapped("[-1e999]") }
    }

    "P6A-3 P6B-3 P6C-4 P7C-4 I3 (S1): unwrap refuses an unquoted token that is not JSON" {
        // Fixed in F2: kotlinx's tree reader keeps the token, and unwrap refuses it.
        listOf("abc", "TRUE", "NaN", "Infinity", "1d", "0x1p3", "007").forEach { token ->
            shouldThrow<SerializationException> { unwrapped("""{"a": $token}""") }
        }
    }

    "P6B-5 P6C-5 P6A-F2 I1: an integer beyond Long is refused or kept exact, never rounded" {
        val big = "12345678901234567890"

        // Fixed in F2 (decision 5): kept exact by the reader. Decision 54: the codec refuses it at its path.
        unwrapped("[$big]") shouldEqualStrictly listOf(BigInteger(big))
        val element = Json.parseToJsonElement(big)
        shouldThrow<AwakerException> {
            codec.awake(typeOf<JsonElement>(), codec.slumber(typeOf<JsonElement>(), element))
        }.reason shouldEqualStrictly "an integer beyond the Long range is not read"
    }

    // The JSON codecs ////////////////////////////////////////////////////////////////////////////////////////////

    "P6A-5 P6B-2: a non-null JsonPrimitive field holding JsonNull round-trips" {
        // Fixed in F2 (decision 7): written as null, read back as JsonNull for the non-null type.
        codec.awake(C13Holder::class, codec.slumber(C13Holder(JsonNull))) shouldEqualStrictly C13Holder(JsonNull)
        codec.slumber(C13Holder(JsonNull)) shouldEqualStrictly mapOf("value" to null)
    }

    "P6A-6 P6B-6: slumbering JsonNull as a declared JsonElement gives null" {
        // Fixed in F2: typed and untyped alike.
        codec.slumber(typeOf<JsonElement>(), JsonNull) shouldEqualStrictly null
        codec.slumber(JsonNull) shouldEqualStrictly null
        // Anything else that writes nothing is still refused for the non-null type.
        shouldThrow<SlumbererException> { codec.slumber(typeOf<JsonElement>(), "not a JsonElement") }
    }

    "P6A-8 P6B-7: toJsonElement renders a Set and an array as a JSON array" {
        // Fixed in F2: also when awaking a JsonElement.
        setOf(1, 2).toJsonElement() shouldEqualStrictly JsonArray(listOf(JsonPrimitive(1), JsonPrimitive(2)))
        intArrayOf(1).toJsonElement() shouldEqualStrictly JsonArray(listOf(JsonPrimitive(1)))
        codec.awake(typeOf<JsonElement>(), setOf(1, 2)) shouldEqualStrictly
                JsonArray(listOf(JsonPrimitive(1), JsonPrimitive(2)))
    }

    "P6C-6 (decision 8): toJsonElement refuses any other object, naming its type but not its value" {
        val error = shouldThrow<IllegalArgumentException> { C13Secret("u", "S3CR3T").toJsonElement() }

        error.message shouldEqualStrictly "Cannot convert a C13Secret to a JsonElement"
    }

    // slumber_helpers.kt /////////////////////////////////////////////////////////////////////////////////////////

    "P6A-9: PolymorphicChildrenToSerializers equals a Set of the same types, both ways" {
        val c2s = PolymorphicChildrenToSerializers(
            C13Base::class,
            listOf(PolymorphicChildrenToSerializers.TypeAndSerializer(C13ChildA::class, C13StubSerializer)),
        )
        val plain: Set<KClass<out C13Base>> = setOf(C13ChildA::class)

        // Fixed in F8 (was: the Set said equal, the data class said not).
        (c2s == plain) shouldEqualStrictly true
        (plain == c2s) shouldEqualStrictly true
        c2s.hashCode() shouldEqualStrictly plain.hashCode()
        (c2s == setOf<KClass<*>>()) shouldEqualStrictly false
        // A List of the same types is not a Set.
        (c2s == listOf<KClass<*>>(C13ChildA::class)) shouldEqualStrictly false

        // Equality is the Set's: base and serializers take no part.
        val otherBase = PolymorphicChildrenToSerializers(
            Any::class,
            listOf(PolymorphicChildrenToSerializers.TypeAndSerializer(C13ChildA::class, C13StubSerializer)),
        )
        (c2s == otherBase) shouldEqualStrictly true
        c2s.hashCode() shouldEqualStrictly otherBase.hashCode()
    }
})
