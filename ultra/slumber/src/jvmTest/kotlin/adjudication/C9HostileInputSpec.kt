package io.peekandpoke.ultra.slumber.adjudication

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.peekandpoke.ultra.common.TypedAttributes
import io.peekandpoke.ultra.common.model.Redacted
import io.peekandpoke.ultra.slumber.Awaker
import io.peekandpoke.ultra.slumber.AwakerException
import io.peekandpoke.ultra.slumber.Codec
import io.peekandpoke.ultra.slumber.JsonUtil.unwrap
import io.peekandpoke.ultra.slumber.SlumberConfig
import io.peekandpoke.ultra.slumber.SlumberException
import io.peekandpoke.ultra.slumber.SlumberModule
import io.peekandpoke.ultra.slumber.Slumberer
import io.peekandpoke.ultra.slumber.SlumbererException
import io.peekandpoke.ultra.slumber.awake
import io.peekandpoke.ultra.slumber.matrix.shouldEqualStrictly
import io.peekandpoke.ultra.slumber.slumber
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.util.concurrent.atomic.AtomicInteger
import kotlin.reflect.KType
import kotlin.reflect.typeOf

// ULTRA-00340 step D, cluster C-9: hostile input and the error machinery.

data class C9Inner(val a: String)

data class C9Item(val x: C9Inner = C9Inner("d"))

data class C9Req(val items: List<C9Item>, val must: String)

data class C9Tags(val tags: Map<String, Int>)

data class C9Node(val next: C9Node? = null)

sealed class C9Expr {
    data class Not(val inner: C9Expr) : C9Expr()

    data class Leaf(val v: Int) : C9Expr()
}

data class C9Meta(val meta: Map<String, Any?>)

data class C9Holder(val items: List<Any?>)

data class C9Aws(val region: String, val account: String, val key: String)

data class C9Conf(val aws: Redacted<C9Aws>)

data class C9Email private constructor(val v: String) {
    companion object {
        fun of(v: String): C9Email {
            require('@' in v)
            return C9Email(v)
        }
    }
}

@JvmInline
value class C9Mail(val v: String) {
    init {
        require('@' in v) { "not an email" }
    }
}

data class C9MailBox(val m: C9Mail)

data class C9Person(val name: String)

data class C9W(val items: List<Int>)

data class C9Bad(val x: Int)

data class C9Mid(val bad: C9Bad)

data class C9Outer(val mid: C9Mid)

val C9_INITS = AtomicInteger()

data class C9Counted(val v: Int) {
    init {
        C9_INITS.incrementAndGet()
    }
}

/** Every [C9Bad] fails to slumber, through the context's own error. */
object C9BadModule : SlumberModule {
    val calls = AtomicInteger()

    override fun getAwaker(type: KType, attributes: TypedAttributes): Awaker? = null

    override fun getSlumberer(type: KType, attributes: TypedAttributes): Slumberer? = when (type.classifier) {
        C9Bad::class -> object : Slumberer {
            override fun slumber(data: Any?, context: Slumberer.Context): Any? {
                calls.incrementAndGet()
                context.reportNullError(data)
            }
        }

        else -> null
    }
}

/** Iterable that yields its elements once; later iterators are empty. */
class C9OneShot(private val items: List<Any?>) : Iterable<Any?> {
    private var used = false

    override fun iterator(): Iterator<Any?> = when (used) {
        true -> emptyList<Any?>().iterator()
        false -> items.iterator().also { used = true }
    }
}

/**
 * Step D of ULTRA-00340, cluster C-9. Each test states the correct behaviour behind a [knownDefect] marker. Timings,
 * allocation and overflow depths are measured by `AdjudicationProbeSpec` (tagged, out of the normal run).
 *
 * The deep values here are never printed: their toString, hashCode and equals recurse as well.
 */
class C9HostileInputSpec : StringSpec({

    val codec = Codec.default

    fun nested(depth: Int, leaf: Map<String, Any?>, wrap: (Map<String, Any?>) -> Map<String, Any?>): Map<String, Any?> {
        var cur = leaf
        repeat(depth) { cur = wrap(cur) }
        return cur
    }

    fun awakeError(type: KType, data: Any?): AwakerException = shouldThrow<AwakerException> { codec.awake(type, data) }

    // Amplification /////////////////////////////////////////////////////////////////////////////////////////////

    "P1C-1 P2C-2 P3C-X1 P1A-10e: the error of a wide rejected body stays bounded" {
        // 1,000 pairs, about 26 KB of JSON. Each `{}` logs one line, each `{a: null}` is swallowed by the default.
        val body = mapOf(
            "items" to (0 until 1_000).flatMap {
                listOf(mapOf("x" to emptyMap<String, Any?>()), mapOf("x" to mapOf("a" to null)))
            }
        )

        val error = awakeError(typeOf<C9Req>(), body)

        error.message!!.length shouldBeLessThan 10_000

        // Fixed in F2: one line, no logs in it. Strict since F3 (decision 1): the first unreadable item ends the read,
        // the default of `x` no longer absorbs it (before: 1,000 log lines, capped at 100, and "missing field 'must'").
        error.message shouldEqualStrictly "Cannot read root.items[0].x: missing field 'a'"
        error.logs.size shouldEqualStrictly 1
    }

    "P1C-2 P4C-1 P4C-4: a long map key is not copied whole into the path" {
        val key = "k".repeat(10_000)

        val error = awakeError(typeOf<C9Tags>(), mapOf("tags" to mapOf(key to null)))

        error.message!!.length shouldBeLessThan 1_000

        // Fixed in F2: the key is quoted and cut after 64 characters.
        error.message shouldEqualStrictly "Cannot read root.tags[\"${"k".repeat(64)}...\"]: expected Int, got null"
    }

    "P1C-5 P4C-4 P7A-4 P7C-3: a map key with a line break does not forge a line of the message" {
        val error = awakeError(typeOf<C9Tags>(), mapOf("tags" to mapOf("x\nRoot Type: forged" to null)))

        // Fixed in F2: the message is one line (it no longer has a real "Root Type:" line either), the key escaped.
        error.message!!.lines().size shouldEqualStrictly 1
        error.message!!.lines().count { it.startsWith("Root Type:") } shouldEqualStrictly 0
        error.message shouldEqualStrictly "Cannot read root.tags[\"x\\nRoot Type: forged\"]: expected Int, got null"
    }

    // Depth //////////////////////////////////////////////////////////////////////////////////////////////////////

    "P1C-3 P2C-3 P4C-3: a deep body on a recursive data class is refused with an AwakerException" {
        // The overflow starts at about 2,000 levels on the test thread (AdjudicationProbeSpec).
        val input = nested(100_000, emptyMap()) { mapOf("next" to it) }

        // Fixed in F2 (decision 4): refused at 257 levels, past the optional parameter's default.
        val error = awakeError(typeOf<C9Node>(), input)
        error.reason shouldEqualStrictly "nested deeper than 256 levels (SlumberConfig.maxDepth)"
        error.recoverable shouldEqualStrictly false
    }

    "P3C-2: a deep body on a recursive sealed type is refused with an AwakerException" {
        val notId = (codec.slumber(typeOf<C9Expr>(), C9Expr.Not(C9Expr.Leaf(1))) as Map<*, *>)["_type"]
        val leafId = (codec.slumber(typeOf<C9Expr>(), C9Expr.Leaf(1)) as Map<*, *>)["_type"]

        val input = nested(100_000, mapOf("_type" to leafId, "v" to 1)) { mapOf("_type" to notId, "inner" to it) }

        // Fixed in F2 (decision 4).
        awakeError(typeOf<C9Expr>(), input).reason shouldEqualStrictly
                "nested deeper than 256 levels (SlumberConfig.maxDepth)"
    }

    "P4C-3: slumbering a deep Map<String, Any?> value is refused with a SlumbererException" {
        var deep: Any = emptyList<Any?>()
        repeat(100_000) { deep = listOf(deep) }

        // Fixed in F2 (decision 4): AnyAwaker walks the raw tree for its depth, so awake refuses it too.
        awakeError(typeOf<C9Meta>(), mapOf("meta" to mapOf("a" to deep))).recoverable shouldEqualStrictly false

        val error = shouldThrow<SlumbererException> { codec.slumber(typeOf<C9Meta>(), C9Meta(mapOf("a" to deep))) }
        error.reason shouldEqualStrictly "nested deeper than 256 levels (SlumberConfig.maxDepth)"
    }

    "P1A-F1 P2A-F3: slumbering a cyclic graph is refused with a SlumbererException" {
        val items = mutableListOf<Any?>()
        items.add(items)

        // Fixed in F2: the depth limit ends the cycle.
        shouldThrow<SlumbererException> { codec.slumber(typeOf<C9Holder>(), C9Holder(items)) }
            .reason shouldEqualStrictly "nested deeper than 256 levels (SlumberConfig.maxDepth)"
    }

    "P7C-2: JsonUtil.unwrap of a deep JSON object does not overflow the stack" {
        // kotlinx parses nested objects of this depth; nested arrays overflow inside kotlinx itself (C-13).
        val parsed = Json.parseToJsonElement("{\"a\":".repeat(100_000) + "1" + "}".repeat(100_000))

        // Fixed in F2: refused for a container enclosed by more than 256 (one rule with the engine since MAJOR A).
        shouldThrow<SerializationException> { parsed.unwrap() }.message shouldEqualStrictly
                "Nested deeper than 256 levels"
    }

    // Error contents and types //////////////////////////////////////////////////////////////////////////////////

    "P2C-4: an inner failure under Redacted does not carry the secret on .input" {
        val error = awakeError(
            typeOf<C9Conf>(),
            mapOf("aws" to mapOf("region" to "eu", "key" to "S3CR3T")),
        )

        error.input.toString() shouldNotContain "S3CR3T"

        // Fixed in F2: reported at the Redacted's own path, with no input, inner path, cause or log line.
        error.input shouldEqualStrictly null
        error.message shouldEqualStrictly "Cannot read root.aws: the redacted value cannot be read as C9Aws"
        error.cause shouldEqualStrictly null
        error.logs shouldEqualStrictly emptyList<String>()
    }

    "P1A-12 P1B-10: a wrong-typed value is not reported as 'must not be null'" {
        val error = awakeError(typeOf<C9Person>(), mapOf("name" to listOf(1)))

        error.message!!.lines().first() shouldNotContain "must not be null"

        // Fixed in F2 (decision 42):
        error.message shouldEqualStrictly "Cannot read root.name: expected String, got List"
    }

    "P2A-7 P2B-11: a constructor that rejects its input gives an AwakerException" {
        val error = shouldThrow<AwakerException> { codec.awake(typeOf<C9MailBox>(), mapOf("m" to "x")) }
        error.message!! shouldContain "root.m"

        // Fixed in F2 (decisions 18, 42): the require message is the reason, the failure the cause.
        error.message shouldEqualStrictly "Cannot read root.m: not an email"
        (error.cause is IllegalArgumentException) shouldEqualStrictly true
        error.recoverable shouldEqualStrictly false
    }

    "B1 P1A-8 P1C-4: a SlumberException is an Exception, so catch (e: Exception) handles it" {
        val error: Throwable = awakeError(typeOf<C9Person>(), emptyMap<String, Any?>())

        // Fixed in F8 (decision 18): a RuntimeException.
        (error is Exception) shouldEqualStrictly true
        (error is RuntimeException) shouldEqualStrictly true
    }

    "B8 P1A-8: a SlumberException can carry a cause" {
        // Fixed in F2 (P2A-7 needs it).
        SlumberException::class.constructors.any { ctor -> ctor.parameters.any { it.name == "cause" } } shouldEqualStrictly
                true
    }

    "P1C-6 P4A-12 P1A-10c B5: a one-shot Iterable is not accepted by the retry" {
        // Fixed in F2: one pass only.
        shouldThrow<AwakerException> {
            codec.awake(typeOf<C9W>(), mapOf("items" to C9OneShot(listOf("x"))))
        }
    }

    "P2A-11 D5 B10: a slumber failure in a nested field names the field path" {
        val badCodec = SlumberConfig.default.prependModules(C9BadModule).codec()

        val error = shouldThrow<SlumbererException> { badCodec.slumber(typeOf<C9Outer>(), C9Outer(C9Mid(C9Bad(1)))) }

        error.message!! shouldContain "root.mid.bad"

        // Fixed in F2: DataClassSlumberer steps into its fields (the depth limit needs it).
        error.message shouldEqualStrictly "Cannot write root.mid.bad: missing or of the wrong type, got C9Bad"
    }

    // Pinned today /////////////////////////////////////////////////////////////////////////////////////////////

    "P1A-9 P1B-8 B2: slumber has no contract, as a non-null value may slumber to null" {
        // Fixed in F8: the result is Any?, so `val v: Any = codec.slumber(typeOf<Unit>(), 1)` no longer compiles.
        val slumbered: Any? = codec.slumber(typeOf<Unit>(), 1)

        slumbered shouldEqualStrictly null

        // On awake the contract holds since F3 (decision 1): a present value never awakes to null.
        shouldThrow<AwakerException> { codec.awake(typeOf<Int?>(), "abc") }
    }

    "B3 P1A-15 P1B-8: slumber(KClass) returns raw data, typed as such" {
        // Fixed in F8: `slumber(KClass<*>, Any?): Any?` (was `T?`, a Map typed as a C9Person).
        val slumbered: Any? = codec.slumber(C9Person::class, C9Person("a"))

        (slumbered is Map<*, *>) shouldEqualStrictly true
    }

    "B4 P1A-10d: a slumber runs once, whatever SlumberException a slumberer throws" {
        val calls = AtomicInteger()
        val throwing = object : SlumberModule {
            override fun getAwaker(type: KType, attributes: TypedAttributes): Awaker? = null

            override fun getSlumberer(type: KType, attributes: TypedAttributes): Slumberer? = when (type.classifier) {
                C9Bad::class -> object : Slumberer {
                    override fun slumber(data: Any?, context: Slumberer.Context): Any? {
                        calls.incrementAndGet()
                        throw AwakerException("custom", emptyList(), null, null)
                    }
                }

                else -> null
            }
        }

        shouldThrow<AwakerException> {
            SlumberConfig.default.prependModules(throwing).codec().slumber(typeOf<C9Bad>(), C9Bad(1))
        }

        // Fixed in F2: no second pass (was 2).
        calls.get() shouldEqualStrictly 1
    }

    "P1A-10a B5: a rejected body constructs each object once" {
        C9_INITS.set(0)

        shouldThrow<AwakerException> {
            codec.awake(typeOf<List<C9Counted>>(), listOf(mapOf("v" to 1), mapOf("v" to 2), mapOf("v" to null)))
        }

        // Fixed in F2: no second pass (was 4).
        C9_INITS.get() shouldEqualStrictly 2
    }

    "P2C-5 pin (decision): a private constructor is called directly, its factory's validation is skipped" {
        codec.awake(typeOf<C9Email>(), mapOf("v" to "no-at-sign")).toString() shouldEqualStrictly "C9Email(v=no-at-sign)"
    }
})
