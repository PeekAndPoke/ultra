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
        knownDefect("P6C-1") {
            shouldThrow<Exception> { unwrapped("[1e999]") }
            shouldThrow<Exception> { unwrapped("[-1e999]") }
        }

        // Today: valid JSON numbers that overflow become infinities.
        unwrapped("[1e999, -1e999]") shouldEqualStrictly listOf(Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)
    }

    "P6A-3 P6B-3 P6C-4 P7C-4 I3 (S1): unwrap refuses an unquoted token that is not JSON" {
        knownDefect("P6B-3") {
            listOf("abc", "TRUE", "NaN", "Infinity", "1d", "0x1p3", "007").forEach { token ->
                shouldThrow<Exception> { unwrapped("""{"a": $token}""") }
            }
        }

        // Today: kotlinx's tree reader keeps the token, and unwrap guesses or drops it.
        unwrapped("""{"a": abc}""") shouldEqualStrictly mapOf("a" to null)
        unwrapped("""{"a": TRUE}""") shouldEqualStrictly mapOf("a" to true)
        unwrapped("""{"a": NaN}""") shouldEqualStrictly mapOf("a" to Double.NaN)
        unwrapped("""{"a": 1d}""") shouldEqualStrictly mapOf("a" to 1.0)
        unwrapped("""{"a": 0x1p3}""") shouldEqualStrictly mapOf("a" to 8.0)
        unwrapped("""{"a": 007}""") shouldEqualStrictly mapOf("a" to 7L)
    }

    "P6B-5 P6C-5 P6A-F2 I1: an integer beyond Long is refused or kept exact, never rounded" {
        val big = "12345678901234567890"

        knownDefect("I1") {
            val result = try {
                unwrapped("[$big]")
            } catch (_: Exception) {
                // refusing it is a correct outcome
                return@knownDefect
            }
            result shouldEqualStrictly listOf(BigInteger(big))
        }

        // Today: a Double, also through a JsonElement field.
        unwrapped("[$big]") shouldEqualStrictly listOf(1.2345678901234567E19)
        val element = Json.parseToJsonElement(big)
        codec.awake(typeOf<JsonElement>(), codec.slumber(typeOf<JsonElement>(), element)) shouldEqualStrictly
                JsonPrimitive(1.2345678901234567E19)
    }

    // The JSON codecs ////////////////////////////////////////////////////////////////////////////////////////////

    "P6A-5 P6B-2: a non-null JsonPrimitive field holding JsonNull round-trips" {
        knownDefect("P6B-2", AssertionError::class, AwakerException::class) {
            codec.awake(C13Holder::class, codec.slumber(C13Holder(JsonNull))) shouldEqualStrictly C13Holder(JsonNull)
        }

        // Today: written as null, refused on read.
        codec.slumber(C13Holder(JsonNull)) shouldEqualStrictly mapOf("value" to null)
        shouldThrow<AwakerException> { codec.awake(C13Holder::class, mapOf("value" to null)) }
    }

    "P6A-6 P6B-6: slumbering JsonNull as a declared JsonElement gives null" {
        knownDefect("P6A-6", AssertionError::class, SlumbererException::class) {
            codec.slumber(typeOf<JsonElement>(), JsonNull) shouldEqualStrictly null
        }

        // Today: the untyped call gives null, the typed one throws.
        codec.slumber(JsonNull) shouldEqualStrictly null
        shouldThrow<SlumbererException> { codec.slumber(typeOf<JsonElement>(), JsonNull) }
    }

    "P6A-8 P6B-7: toJsonElement renders a Set and an array as a JSON array" {
        knownDefect("P6A-8") {
            setOf(1, 2).toJsonElement() shouldEqualStrictly JsonArray(listOf(JsonPrimitive(1), JsonPrimitive(2)))
            intArrayOf(1).toJsonElement() shouldEqualStrictly JsonArray(listOf(JsonPrimitive(1)))
        }

        // Today: the toString() of the collection, as a JSON string; awaking a JsonElement does the same.
        setOf(1, 2).toJsonElement() shouldEqualStrictly JsonPrimitive("[1, 2]")
        codec.awake(typeOf<JsonElement>(), setOf(1, 2)) shouldEqualStrictly JsonPrimitive("[1, 2]")
    }

    "P6C-6 pin (decision): toJsonElement writes any other object as its toString()" {
        C13Secret("u", "S3CR3T").toJsonElement() shouldEqualStrictly JsonPrimitive("C13Secret(user=u, password=S3CR3T)")
    }

    // slumber_helpers.kt /////////////////////////////////////////////////////////////////////////////////////////

    "P6A-9: PolymorphicChildrenToSerializers equals a Set of the same types, both ways" {
        val c2s = PolymorphicChildrenToSerializers(
            C13Base::class,
            listOf(PolymorphicChildrenToSerializers.TypeAndSerializer(C13ChildA::class, C13StubSerializer)),
        )
        val plain: Set<KClass<out C13Base>> = setOf(C13ChildA::class)

        knownDefect("P6A-9") {
            (c2s == plain) shouldEqualStrictly (plain == c2s)
            c2s.hashCode() shouldEqualStrictly plain.hashCode()
        }

        // Today: the Set says equal, the data class says not.
        (plain == c2s) shouldEqualStrictly true
        (c2s == plain) shouldEqualStrictly false
    }
})
