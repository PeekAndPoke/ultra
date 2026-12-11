package io.peekandpoke.ultra.slumber

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.peekandpoke.ultra.common.model.Redacted
import io.peekandpoke.ultra.datetime.MpInstant
import io.peekandpoke.ultra.datetime.MpLocalTimeSlot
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
    val float: Float? = null,
    val string: String? = null,
)

data class HiSecret(val key: Redacted<Any>)

sealed class HiLeaf {
    /** A field-less sealed leaf: written as its discriminator alone. */
    @SerialName("hi-empty")
    object Empty : HiLeaf()
}

/** Engine-written boundary output: maps the engine writes without a step for their scalars. */
data class HiEdge(
    val next: HiEdge? = null,
    val at: MpInstant? = null,
    val slot: MpLocalTimeSlot? = null,
    val leaf: HiLeaf? = null,
    val tags: List<String>? = null,
)

/** [value] as a JsonElement, built without JsonUtil, as the expectation for it. */
fun jsonOf(value: Any?): JsonElement = when (value) {
    null -> JsonNull
    is Map<*, *> -> JsonObject(value.entries.associate { (k, v) -> k as String to jsonOf(v) })
    is List<*> -> JsonArray(value.map { jsonOf(it) })
    is String -> JsonPrimitive(value)
    is Number -> JsonPrimitive(value)
    is Boolean -> JsonPrimitive(value)
    else -> error("not JSON: $value")
}

/** A map that counts how often its entries are read. */
class CountingMap(private val inner: Map<String, Any?>) : AbstractMap<String, Any?>() {
    var entryReads = 0

    override val entries: Set<Map.Entry<String, Any?>>
        get() = inner.entries.also { entryReads++ }
}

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
        // Six objects, as chain(5) awakes: the innermost is enclosed by five; its null `next` takes no step (m-1/S2,
        // was refused). One more object puts the innermost at six.
        val five = shallow.awake(typeOf<HiNode>(), chain(5)) as HiNode

        shallow.slumber(typeOf<HiNode>(), five) shouldBe mapOf(
            "next" to mapOf("next" to mapOf("next" to mapOf("next" to mapOf("next" to mapOf("next" to null)))))
        )

        shouldThrow<SlumbererException> { shallow.slumber(typeOf<HiNode>(), HiNode(five)) }.message shouldBe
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

        // The deepest chain the engine reads it writes, and that renders as JSON.
        codec.slumber(typeOf<HiNode>(), codec.awake(typeOf<HiNode>(), chain(256))).toJsonElement()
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
        // At the root, the innermost of k lists is enclosed by k - 1; only containers count (decision 56).
        val fits = Json.parseToJsonElement("[[[[[[1]]]]]]")
        val deeper = Json.parseToJsonElement("[[[[[[[1]]]]]]]")

        shallow.awake(typeOf<JsonElement>(), fits.unwrap()) shouldBe fits
        shallow.slumber(typeOf<JsonElement>(), fits) shouldBe fits.unwrap()

        shouldThrow<AwakerException> { shallow.awake(typeOf<JsonElement>(), deeper.unwrap()) }
        shouldThrow<SlumbererException> { shallow.slumber(typeOf<JsonElement>(), deeper) }.reason shouldBe
                "nested deeper than 5 levels (SlumberConfig.maxDepth)"
    }

    "I-M1/S1: engine-written boundary output reads back through Any, Map<String, Any?> and JsonElement" {
        listOf(5, 256).forEach { maxDepth ->
            val bounded = SlumberConfig.default.copy(maxDepth = maxDepth).codec()

            // The innermost object at step maxDepth - 1: its date, slot, leaf and list maps at step maxDepth.
            var edge = HiEdge(
                at = MpInstant.Epoch,
                slot = MpLocalTimeSlot.ofSecondsOfDay(0, 60),
                leaf = HiLeaf.Empty,
                tags = emptyList(),
            )
            repeat(maxDepth - 1) { edge = HiEdge(next = edge) }

            val written = bounded.slumber(typeOf<HiEdge>(), edge)

            withClue("maxDepth $maxDepth") {
                (bounded.awake(typeOf<HiEdge>(), written) == edge) shouldBe true
                (bounded.awake(typeOf<Any>(), written) == written) shouldBe true
                (bounded.awake(typeOf<Map<String, Any?>>(), written) == written) shouldBe true
                (bounded.awake(typeOf<JsonElement>(), written) == jsonOf(written)) shouldBe true
                shouldThrow<SlumbererException> { bounded.slumber(typeOf<HiEdge>(), HiEdge(next = edge)) }
            }
        }
    }

    "QUESTION 7: a value read at the limit is refused on write, typed (HiTagged) and through Any" {
        // Typed: the innermost of chain(256) is at step 256; its defaulted `tags` would be written at step 257.
        val tagged = codec.awake(typeOf<HiTagged>(), chain(256)) as HiTagged
        shouldThrow<SlumbererException> { codec.slumber(typeOf<HiTagged>(), tagged) }.reason shouldBe
                "nested deeper than 256 levels (SlumberConfig.maxDepth)"

        // Free-form: the innermost list is enclosed by 5 containers and read; its scalar takes step 6 on write.
        val data = listOf(listOf(listOf(listOf(listOf(listOf("x"))))))
        shallow.awake(typeOf<Any>(), data) shouldBe data
        shouldThrow<SlumbererException> { shallow.slumber(typeOf<Any>(), data) }.path shouldBe "root[0][0][0][0][0][0]"
    }

    "a big integer past the depth limit gets the big-integer reason, at its full path" {
        val data = listOf(listOf(listOf(listOf(listOf(listOf(BigInteger.TWO.pow(70)))))))

        val error = shouldThrow<AwakerException> { shallow.awake(typeOf<Any>(), data) }
        error.reason shouldBe "an integer beyond the Long range is not read"
        error.path shouldBe "root[0][0][0][0][0][0]"
    }

    "a supplementary format character and a lone surrogate are replaced by one ?" {
        val tag = String(Character.toChars(0xE0041))
        val text = "a${tag}b${Char(0xD800)}c"

        shouldThrow<SlumbererException> {
            codec.createSlumbererContext().reject(input = null, reason = text)
        }.reason shouldBe "a?b?c"

        shouldThrow<AwakerException> {
            codec.awake(typeOf<HiTags>(), mapOf("tags" to mapOf(text to null)))
        }.path shouldBe "root.tags[\"a?b?c\"]"
    }

    "a reason and a log line carry no format character: bidi marks, zero-width characters, the BOM" {
        val marks = listOf(0x200E, 0x200F, 0x061C, 0x200B, 0x200D, 0xFEFF, 0x2060).map { Char(it) }
        val text = marks.joinToString("") { "x$it" }

        shouldThrow<SlumbererException> {
            codec.createSlumbererContext().reject(input = null, reason = text)
        }.reason shouldBe "x?".repeat(marks.size)

        val context = codec.createAwakerContext(null)
        context.log { text }
        context.logs.single() shouldContain "x?".repeat(marks.size)

        shouldThrow<AwakerException> {
            codec.awake(typeOf<HiTags>(), mapOf("tags" to mapOf(text to null)))
        }.path shouldBe "root.tags[\"${"x?".repeat(marks.size)}\"]"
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
        error.constructorFailure shouldBe true
    }

    "any other constructor failure names only its class" {
        val error = shouldThrow<AwakerException> { codec.awake(typeOf<HiBroken>(), mapOf("v" to 13)) }

        error.message shouldBe "Cannot read root: its constructor threw UnsupportedOperationException"
        error.message!! shouldNotContain "unlucky"
        (error.cause is UnsupportedOperationException) shouldBe true
        error.constructorFailure shouldBe true

        // Slumber's own refusal is no constructor failure.
        shouldThrow<AwakerException> { codec.awake(typeOf<HiNode>(), "x") }.constructorFailure shouldBe false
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
        error.constructorFailure shouldBe false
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

    "an integer literal beyond Long is refused when read, at its own path, in every free-form field (decision 54)" {
        val big = "123456789012345678901234567890"

        fun read(json: String): AwakerException = shouldThrow<AwakerException> {
            codec.awake(typeOf<HiFree>(), Json.parseToJsonElement(json).unwrap())
        }

        mapOf(
            """{"any": [1, $big]}""" to "root.any[1]",
            """{"any": {"a": {"b": -$big}}}""" to "root.any[\"a\"][\"b\"]",
            """{"map": {"k": $big}}""" to "root.map[\"k\"]",
            """{"json": {"k": [0, $big]}}""" to "root.json[\"k\"][1]",
            """{"string": $big}""" to "root.string",
        ).forEach { (json, path) ->
            val error = withClue(json) { read(json) }

            error.path shouldBe path
            error.reason shouldBe "an integer beyond the Long range is not read"
            error.recoverable shouldBe false
        }

        // At the root too, into an integer target, and none of them carries the value.
        shouldThrow<AwakerException> { codec.awake(typeOf<Any>(), BigInteger(big)) }.path shouldBe "root"
        shouldThrow<AwakerException> { codec.awake(typeOf<JsonPrimitive>(), BigInteger(big)) }.input shouldBe null
        shouldThrow<AwakerException> { codec.awake(typeOf<Long>(), BigInteger(big)) }.path shouldBe "root"
        shouldThrow<AwakerException> { codec.awake(typeOf<Comparable<*>>(), BigInteger(big)) }.reason shouldBe
                "an integer beyond the Long range is not read"
    }

    "a Double, Float or Number target reads an integer beyond Long as the nearest double (decision 55)" {
        val parsed = Json.parseToJsonElement(
            """{"number": 18446744073709551616, "double": 9223372036854775808, "float": -9223372036854775809}"""
        ).unwrap()

        codec.awake(typeOf<HiFree>(), parsed) shouldBe
                HiFree(number = 1.8446744073709552E19, double = 9.223372036854775807E18, float = -9.223372E18f)
        codec.awake(typeOf<HiFree>(), mapOf("number" to "18446744073709551616")) shouldBe
                HiFree(number = 1.8446744073709552E19)
        codec.awake(typeOf<Number>(), BigInteger.TWO.pow(64)) shouldBe 1.8446744073709552E19
    }

    "N3: the first integers beyond Long, 9223372036854775808 and -9223372036854775809" {
        listOf("9223372036854775808" to 9.223372036854775807E18, "-9223372036854775809" to -9.223372036854775807E18)
            .forEach { (literal, nearest) ->
                val raw = Json.parseToJsonElement(literal).unwrap()

                raw shouldBe BigInteger(literal)
                shouldThrow<AwakerException> { codec.awake(typeOf<Long>(), raw) }
                shouldThrow<AwakerException> { codec.awake(typeOf<Any>(), raw) }.reason shouldBe
                        "an integer beyond the Long range is not read"
                codec.awake(typeOf<Double>(), raw) shouldBe nearest
                codec.awake(typeOf<Number>(), raw) shouldBe nearest
            }
    }

    "S4: an integer beyond Long inside a Redacted is reported without the secret" {
        val error = shouldThrow<AwakerException> {
            codec.awake(typeOf<HiSecret>(), mapOf("key" to BigInteger("123456789012345678901234567890")))
        }

        error.input shouldBe null
        error.path shouldBe "root.key"
        error.message!! shouldNotContain "1234567890"
        error.logs shouldBe emptyList()
    }

    "m-2/S3: the search for an integer beyond Long walks each map once" {
        val counted = mutableListOf<CountingMap>()

        fun nest(levels: Int): Map<String, Any?> {
            var cur: Map<String, Any?> = CountingMap(mapOf("v" to BigInteger.TWO.pow(70))).also { counted.add(it) }
            repeat(levels) {
                cur = CountingMap(mapOf("w" to 1, "n" to cur)).also { counted.add(it) }
            }
            return cur
        }

        shouldThrow<AwakerException> { codec.awake(typeOf<Any>(), nest(6)) }.path shouldBe
                "root[\"n\"][\"n\"][\"n\"][\"n\"][\"n\"][\"n\"][\"v\"]"

        // The depth check and the search: the same count at every level, not more for the deeper maps.
        counted.map { it.entryReads }.distinct().size shouldBe 1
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
