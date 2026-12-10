package io.peekandpoke.ultra.slumber

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.peekandpoke.ultra.datetime.MpInstant
import io.peekandpoke.ultra.slumber.JsonUtil.toJsonElement
import io.peekandpoke.ultra.slumber.JsonUtil.unwrap
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.math.BigInteger
import kotlin.reflect.full.primaryConstructor
import kotlin.reflect.typeOf

// ULTRA-00340 fix batch F2: hostile input, error content and JsonUtil.

data class HiNode(val next: HiNode? = null)

data class HiTagged(val next: HiTagged? = null, val tags: List<String> = emptyList())

data class HiDated(val next: HiDated? = null, val at: MpInstant = MpInstant.Epoch)

data class HiTags(val tags: Map<String, Int>)

data class HiLink(val next: HiLink?, val n: Int)

data class HiKeys(val byId: Map<Int, String>)

data class HiAny(val meta: Map<String, Any?>)

data class HiBox(val box: HiGuarded? = null)

data class HiGuarded(val amount: Int) {
    init {
        require(amount >= 0) { "amount must not be negative" }
    }
}

data class HiBroken(val v: Int) {
    init {
        if (v == 13) throw UnsupportedOperationException("unlucky")
    }
}

/** Free-form fields for an integer beyond Long (decision 54). */
data class HiFree(
    val any: Any? = null,
    val number: Number? = null,
    val map: Map<String, Any?>? = null,
    val json: JsonObject? = null,
    val double: Double? = null,
)

class HiFatal : Error("fatal")

data class HiErrorThrowing(val v: Int) {
    init {
        if (v == 13) throw HiFatal()
    }
}

/** Its require message carries a C1 control and bidi controls. */
data class HiHostileMessage(val v: Int) {
    init {
        require(v >= 0) { "a${Char(0x85)}b${Char(0x202E)}c${Char(0x2066)}d${Char(0x9F)}" }
    }
}

/** A stand-in kotlinx serializer named [name]; never called. */
class HiStubSerializer<T>(name: String) : KSerializer<T> {
    override val descriptor = PrimitiveSerialDescriptor(name, PrimitiveKind.STRING)

    override fun deserialize(decoder: Decoder): T = error("stub")

    override fun serialize(encoder: Encoder, value: T) = error("stub")
}

abstract class HiAgreeing {
    companion object : Polymorphic.Parent {
        override val childTypes = PolymorphicChildrenToSerializers(
            HiAgreeing::class,
            listOf(PolymorphicChildrenToSerializers.TypeAndSerializer(Child::class, HiStubSerializer<Child>("hi-c"))),
        )
    }

    @SerialName("hi-c")
    data class Child(val v: Int) : HiAgreeing()
}

abstract class HiDisagreeing {
    companion object : Polymorphic.Parent {
        override val childTypes = PolymorphicChildrenToSerializers(
            HiDisagreeing::class,
            listOf(PolymorphicChildrenToSerializers.TypeAndSerializer(Child::class, HiStubSerializer<Child>("other"))),
        )
    }

    @SerialName("hi-d")
    data class Child(val v: Int) : HiDisagreeing()
}

class HostileInputSpec : StringSpec({

    val codec = Codec.default
    val shallow = SlumberConfig.default.copy(maxDepth = 5).codec()

    fun chain(levels: Int): Map<String, Any?> {
        var cur: Map<String, Any?> = emptyMap()
        repeat(levels) { cur = mapOf("next" to cur) }
        return cur
    }

    fun lists(levels: Int): Any {
        var cur: Any = emptyList<Any?>()
        repeat(levels - 1) { cur = listOf(cur) }
        return cur
    }

    fun HiNode.levels(): Int = generateSequence(this) { it.next }.count() - 1

    // Depth (decision 4) ///////////////////////////////////////////////////////////////////////////////////////

    "awake: a value enclosed by maxDepth containers reads, one more level is refused for good" {
        shallow.awake(typeOf<HiNode>(), chain(5)).let { (it as HiNode).levels() } shouldBe 5

        val error = shouldThrow<AwakerException> { shallow.awake(typeOf<HiNode>(), chain(6)) }
        error.message shouldBe
                "Cannot read root.next.next.next.next.next.next: nested deeper than 5 levels (SlumberConfig.maxDepth)"
        error.recoverable shouldBe false
    }

    "awake: an Any value is walked for its depth" {
        // The map value `a` is at depth 2, the innermost of `lists(k)` at depth k + 1.
        shallow.awake(typeOf<HiAny>(), mapOf("meta" to mapOf("a" to lists(4)))) shouldBe
                HiAny(mapOf("a" to lists(4)))

        shouldThrow<AwakerException> {
            shallow.awake(typeOf<HiAny>(), mapOf("meta" to mapOf("a" to lists(5))))
        }.reason shouldBe "nested deeper than 5 levels (SlumberConfig.maxDepth)"
    }

    "awake: a JsonElement value is held to the same depth" {
        // At the root, the innermost of `lists(k)` is at depth k - 1.
        shallow.awake(typeOf<JsonElement>(), lists(6)) shouldBe Json.parseToJsonElement("[[[[[[]]]]]]")

        shouldThrow<AwakerException> { shallow.awake(typeOf<JsonElement>(), lists(7)) }.recoverable shouldBe false
    }

    "slumber: a value enclosed by maxDepth objects is written, one more level is refused" {
        // Five objects; the null `next` of the innermost is enclosed by five. One more object puts it at six.
        val four = shallow.awake(typeOf<HiNode>(), chain(4)) as HiNode

        shallow.slumber(typeOf<HiNode>(), four) shouldBe mapOf(
            "next" to mapOf("next" to mapOf("next" to mapOf("next" to mapOf("next" to null))))
        )

        shouldThrow<SlumbererException> { shallow.slumber(typeOf<HiNode>(), HiNode(four)) }.message shouldBe
                "Cannot write root.next.next.next.next.next.next: nested deeper than 5 levels (SlumberConfig.maxDepth)"
    }

    "the default is 256 levels, for the codec and for JsonUtil" {
        SlumberConfig.default.maxDepth shouldBe 256

        (codec.awake(typeOf<HiNode>(), chain(256)) as HiNode).levels() shouldBe 256
        shouldThrow<AwakerException> { codec.awake(typeOf<HiNode>(), chain(257)) }

        // JsonUtil counts as the engine does: the innermost of 257 lists is enclosed by 256.
        val ok = "[".repeat(257) + "]".repeat(257)
        val tooDeep = "[".repeat(258) + "]".repeat(258)

        // kotest compares at most 64 levels.
        (Json.parseToJsonElement(ok).unwrap().toJsonElement() == Json.parseToJsonElement(ok)) shouldBe true
        shouldThrow<SerializationException> { Json.parseToJsonElement(tooDeep).unwrap() }
        shouldThrow<IllegalArgumentException> { lists(258).toJsonElement() }

        // The deepest chain the engine writes (its null `next` at step 256) renders as JSON.
        codec.slumber(typeOf<HiNode>(), codec.awake(typeOf<HiNode>(), chain(255))).toJsonElement()
    }

    "whatever the engine writes, toJsonElement renders: an empty list or a date map at the deepest step (MAJOR A)" {
        // chain(255): the innermost object is at step 255; its defaulted field at step 256 writes a container.
        val tagged = codec.awake(typeOf<HiTagged>(), chain(255)) as HiTagged
        val taggedOut = codec.slumber(typeOf<HiTagged>(), tagged)
        (taggedOut.toJsonElement().unwrap() == taggedOut) shouldBe true

        val dated = codec.awake(typeOf<HiDated>(), chain(255)) as HiDated
        val datedOut = codec.slumber(typeOf<HiDated>(), dated)
        (datedOut.toJsonElement().unwrap() == datedOut) shouldBe true

        // And the rendered JSON reads back through the codec.
        codec.awake(typeOf<HiTagged>(), taggedOut.toJsonElement().unwrap()) shouldBe tagged
    }

    "JsonUtil refuses a container enclosed by more than maxDepth containers, as the engine counts" {
        // lists(k) is k nested lists: the innermost is enclosed by k - 1.
        (lists(6).toJsonElement(maxDepth = 5).unwrap(maxDepth = 5) == lists(6)) shouldBe true
        shouldThrow<IllegalArgumentException> { lists(7).toJsonElement(maxDepth = 5) }
        shouldThrow<SerializationException> { Json.parseToJsonElement("[[[[[[[]]]]]]]").unwrap(maxDepth = 5) }

        // A scalar is not a container: the date map's fields lie one deeper than the map.
        mapOf("a" to mapOf("ts" to 1)).toJsonElement(maxDepth = 1) shouldBe
                Json.parseToJsonElement("""{"a":{"ts":1}}""")
    }

    "maxDepth = Int.MAX_VALUE reads and writes a JsonElement at the root" {
        val unlimited = SlumberConfig.default.copy(maxDepth = Int.MAX_VALUE).codec()
        val element = Json.parseToJsonElement("""{"a":[1,{"b":null}]}""")

        unlimited.awake(typeOf<JsonElement>(), element.unwrap()) shouldBe element
        unlimited.slumber(typeOf<JsonElement>(), element) shouldBe element.unwrap()
    }

    "a JsonElement awakes and slumbers to the same depth" {
        // At the root, lists(k)'s innermost is at step k - 1; a scalar in it at step k.
        val fits = Json.parseToJsonElement("[[[[[1]]]]]")
        val deeper = Json.parseToJsonElement("[[[[[[1]]]]]]")

        shallow.awake(typeOf<JsonElement>(), fits.unwrap()) shouldBe fits
        shallow.slumber(typeOf<JsonElement>(), fits) shouldBe fits.unwrap()

        shouldThrow<AwakerException> { shallow.awake(typeOf<JsonElement>(), deeper.unwrap()) }
        shouldThrow<SlumbererException> { shallow.slumber(typeOf<JsonElement>(), deeper) }.reason shouldBe
                "nested deeper than 5 levels (SlumberConfig.maxDepth)"
    }

    "maxDepth takes part in equality, survives module changes and must be positive" {
        val config = SlumberConfig.default.copy(maxDepth = 7)

        (config == SlumberConfig.default) shouldBe false
        config.appendModules().maxDepth shouldBe 7
        config.prependModules().maxDepth shouldBe 7
        shouldThrow<IllegalArgumentException> { SlumberConfig(maxDepth = 0) }
    }

    // Paths and messages (decision 42) /////////////////////////////////////////////////////////////////////////

    "a map key in a path is quoted, escaped and cut" {
        shouldThrow<AwakerException> {
            codec.awake(typeOf<HiTags>(), mapOf("tags" to mapOf("a\"b\\c${Char(7)}d" to null)))
        }.path shouldBe "root.tags[\"a\\\"b\\\\c?d\"]"
    }

    "a map key that fails is marked as the key" {
        shouldThrow<AwakerException> {
            codec.awake(typeOf<HiKeys>(), mapOf("byId" to mapOf("x" to "a")))
        }.message shouldBe "Cannot read root.byId[key \"x\"]: expected Int, got String"
    }

    "a very long path keeps its head and tail" {
        val deep = SlumberConfig.default.copy(maxDepth = 1_000).codec()
        var input: Map<String, Any?> = mapOf("next" to null, "n" to "x")
        repeat(400) { input = mapOf("next" to input, "n" to 0) }

        val error = shouldThrow<AwakerException> { deep.awake(typeOf<HiLink>(), input) }

        error.path!!.length shouldBeLessThan 300
        error.path!! shouldContain "more)..."
        error.path!! shouldContain ".next.next.n"
        error.message shouldBe "Cannot read ${error.path}: expected Int, got String"
    }

    "creating a SlumberException walks no stack, as an optional field may catch it (P1C-4)" {
        AwakerException("m", emptyList(), null, null).stackTrace.size shouldBe 0
        SlumbererException("m", null).stackTrace.size shouldBe 0
    }

    "an exception leaving the codec carries the stack of the caller" {
        val error = shouldThrow<AwakerException> { codec.awake(typeOf<HiNode>(), "x") }

        error.stackTrace.first().methodName shouldBe "awakeInternal"
        error.stackTrace.any { it.className.startsWith(HostileInputSpec::class.java.name) } shouldBe true
    }

    // Constructors (P2A-7, decisions 18 and 42) ////////////////////////////////////////////////////////////////

    "a require() failure is the reason, and no default of an optional field swallows it" {
        val error = shouldThrow<AwakerException> { codec.awake(typeOf<HiBox>(), mapOf("box" to mapOf("amount" to -1))) }

        error.message shouldBe "Cannot read root.box: amount must not be negative"
        error.expectedType?.classifier shouldBe HiGuarded::class
        (error.cause is IllegalArgumentException) shouldBe true
    }

    "any other constructor failure names only its class" {
        val error = shouldThrow<AwakerException> { codec.awake(typeOf<HiBroken>(), mapOf("v" to 13)) }

        error.message shouldBe "Cannot read root: its constructor threw UnsupportedOperationException"
        error.message!! shouldNotContain "unlucky"
        (error.cause is UnsupportedOperationException) shouldBe true
    }

    "a JVM Error thrown by a constructor passes unchanged (m1, strict gate round 1)" {
        shouldThrow<HiFatal> { codec.awake(typeOf<HiErrorThrowing>(), mapOf("v" to 13)) }
    }

    "reflection's own IllegalArgumentException gets a fixed reason, not its message (m1)" {
        val ctor = HiGuarded::class.primaryConstructor!!
        val context = codec.createAwakerContext(typeOf<HiGuarded>())

        val error = shouldThrow<AwakerException> {
            context.callConstructor(ctor, mapOf(ctor.parameters.single() to "x"), mapOf("amount" to "x"), null)
        }

        error.reason shouldBe "an argument does not fit its constructor parameter"
        error.recoverable shouldBe false
        (error.cause is IllegalArgumentException) shouldBe true
    }

    "a reason carries no C1 or bidi control, and a key is cut between surrogate pairs (m2)" {
        shouldThrow<AwakerException> {
            codec.awake(typeOf<HiHostileMessage>(), mapOf("v" to -1))
        }.reason shouldBe "a?b?c?d?"

        val key = "a".repeat(63) + "${Char(0xD83D)}${Char(0xDE00)}" + "${Char(0x202E)}${Char(0x9B)}"
        shouldThrow<AwakerException> {
            codec.awake(typeOf<HiTags>(), mapOf("tags" to mapOf(key to null)))
        }.path shouldBe "root.tags[\"${"a".repeat(63)}...\"]"

        val bidi = "x${Char(0x202A)}${Char(0x2069)}${Char(0x80)}y"
        shouldThrow<AwakerException> {
            codec.awake(typeOf<HiTags>(), mapOf("tags" to mapOf(bidi to null)))
        }.path shouldBe "root.tags[\"x???y\"]"

        // A custom reason through the interface default of reject is filtered too.
        shouldThrow<SlumbererException> {
            codec.createSlumbererContext().reject(input = null, reason = "p${Char(0x202D)}q")
        }.reason shouldBe "p?q"
    }

    // Integers beyond Long (decision 54, strict gate round 1 m7) ///////////////////////////////////////////////

    "an integer literal beyond Long is refused when read, at its own path, in every free-form field" {
        val big = "123456789012345678901234567890"

        fun read(json: String): AwakerException = shouldThrow<AwakerException> {
            codec.awake(typeOf<HiFree>(), Json.parseToJsonElement(json).unwrap())
        }

        mapOf(
            """{"any": [1, $big]}""" to "root.any[1]",
            """{"any": {"a": {"b": -$big}}}""" to "root.any[\"a\"][\"b\"]",
            """{"number": $big}""" to "root.number",
            """{"map": {"k": $big}}""" to "root.map[\"k\"]",
            """{"json": {"k": [0, $big]}}""" to "root.json[\"k\"][1]",
            """{"double": $big}""" to "root.double",
        ).forEach { (json, path) ->
            val error = withClue(json) { read(json) }

            error.path shouldBe path
            error.reason shouldBe "an integer beyond the Long range is not read"
            error.recoverable shouldBe false
        }

        // At the root too, and as text into a Number.
        shouldThrow<AwakerException> { codec.awake(typeOf<Any>(), BigInteger(big)) }.path shouldBe "root"
        shouldThrow<AwakerException> { codec.awake(typeOf<HiFree>(), mapOf("number" to big)) }.path shouldBe
                "root.number"
    }

    "an integer within Long reads as before, a BigInteger holding one included" {
        val edge = Long.MAX_VALUE.toString()

        val parsed = Json.parseToJsonElement("""{"any": [$edge], "number": -$edge}""").unwrap()

        codec.awake(typeOf<HiFree>(), parsed) shouldBe HiFree(any = listOf(Long.MAX_VALUE), number = -Long.MAX_VALUE)
        codec.awake(typeOf<HiFree>(), mapOf("number" to BigInteger.valueOf(5))) shouldBe
                HiFree(number = BigInteger.valueOf(5))
        codec.awake(typeOf<Long>(), BigInteger.TWO.pow(63).negate()) shouldBe Long.MIN_VALUE
    }

    // JsonUtil (P6A-2, P6A-3, P6A-4, R3-4, decision 5) /////////////////////////////////////////////////////////

    "unwrap reads JSON numbers by the JSON grammar" {
        Json.parseToJsonElement("""[0, -0, 42, -7, 1.5, -1.5e-3, 1e3, 0e5, 0.000e-400, true, false, "NaN", null]""")
            .unwrap() shouldBe listOf(0L, 0L, 42L, -7L, 1.5, -0.0015, 1000.0, 0.0, 0.0, true, false, "NaN", null)
    }

    "unwrap keeps an integer beyond Long exact up to 2000 characters" {
        val big = "9".repeat(2_000)

        Json.parseToJsonElement("[$big]").unwrap() shouldBe listOf(BigInteger(big))
        shouldThrow<SerializationException> { Json.parseToJsonElement("[${big}9]").unwrap() }
    }

    "unwrap refuses a non-zero number that a Double reads as 0 (R3-4, decision 33)" {
        listOf("1e-400", "-1e-400", "0.0001e-400").forEach { number ->
            shouldThrow<SerializationException> { Json.parseToJsonElement("[$number]").unwrap() }
        }
    }

    "unwrap never quotes the refused token" {
        val error = shouldThrow<SerializationException> {
            Json.parseToJsonElement("""{"a": Secret-Marker-4711}""").unwrap()
        }

        error.message!! shouldNotContain "Secret"
    }

    "toJsonElement takes Char, every array and any Iterable; a non-String key is named" {
        'x'.toJsonElement() shouldBe JsonPrimitive("x")
        arrayOf("a").toJsonElement() shouldBe JsonArray(listOf(JsonPrimitive("a")))
        longArrayOf(1).toJsonElement() shouldBe JsonArray(listOf(JsonPrimitive(1L)))
        booleanArrayOf(true).toJsonElement() shouldBe JsonArray(listOf(JsonPrimitive(true)))
        charArrayOf('c').toJsonElement() shouldBe JsonArray(listOf(JsonPrimitive("c")))
        sequenceOf(1).asIterable().toJsonElement() shouldBe JsonArray(listOf(JsonPrimitive(1)))

        shouldThrow<IllegalArgumentException> { mapOf(1 to "a").toJsonElement() }.message shouldBe
                "Cannot convert a map key of type Int to a JSON object key"
    }

    // The JSON codecs (decision 7, P6A-5, P6A-6) ///////////////////////////////////////////////////////////////

    "a nullable JsonElement reads null as null, a non-null one as JsonNull" {
        codec.awake(typeOf<JsonElement?>(), null) shouldBe null
        codec.awake(typeOf<JsonElement>(), null) shouldBe JsonNull
    }

    "slumbering a JsonElement whose literal is not JSON is a SlumbererException at its path" {
        val error = shouldThrow<SlumbererException> {
            codec.slumber(typeOf<Map<String, JsonElement>>(), mapOf("a" to JsonPrimitive(Double.NaN)))
        }

        error.message shouldBe "Cannot write root[\"a\"]: Not JSON: a literal that is no number, true, false or null"
    }

    // The kotlinx bridge (P6B-8) ///////////////////////////////////////////////////////////////////////////////

    "children { add<X>() } must agree with Slumber on every identifier" {
        codec.awake(typeOf<HiAgreeing>(), mapOf("_type" to "hi-c", "v" to 1)) shouldBe HiAgreeing.Child(1)

        val error = shouldThrow<IllegalStateException> { codec.awake(typeOf<HiDisagreeing>(), emptyMap<String, Any?>()) }

        error.message!! shouldContain "Slumber writes the identifier 'hi-d', its kotlinx serializer reads 'other'"
    }
})
