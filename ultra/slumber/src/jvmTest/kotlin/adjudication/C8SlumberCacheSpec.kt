package io.peekandpoke.ultra.slumber.adjudication

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.nulls.shouldNotBeNull
import io.peekandpoke.ultra.cache.FastCache
import io.peekandpoke.ultra.common.TypedAttributes
import io.peekandpoke.ultra.common.TypedKey
import io.peekandpoke.ultra.slumber.Awaker
import io.peekandpoke.ultra.slumber.SlumberConfig
import io.peekandpoke.ultra.slumber.SlumberModule
import io.peekandpoke.ultra.slumber.Slumberer
import io.peekandpoke.ultra.slumber.builtin.objects.DataClassSlumberer.Companion.getSlumberCache
import io.peekandpoke.ultra.slumber.builtin.objects.DataClassSlumberer.Companion.withSlumberCache
import io.peekandpoke.ultra.slumber.builtin.objects.DataClassSlumberer.SlumberCache
import io.peekandpoke.ultra.slumber.matrix.shouldEqualStrictly
import io.peekandpoke.ultra.slumber.slumber
import java.util.concurrent.atomic.AtomicInteger
import kotlin.reflect.KType

// ULTRA-00340 step D, cluster C-8: the slumber cache and the config derivations that feed it.

/** Same equality as the in-repo `HttpStatusCode` (ultra/remote): `value` only, though `description` is written. */
data class C8Status(val value: Int, val description: String) {
    override fun equals(other: Any?): Boolean = other is C8Status && other.value == value

    override fun hashCode(): Int = value.hashCode()
}

data class C8Box(val v: Int)

data class C8Login(val token: String)

/** Counts its own hashCode calls. */
data class C8Chain(val id: Int, val next: C8Chain?) {
    override fun hashCode(): Int {
        C8_HASH_CALLS.incrementAndGet()
        return 31 * id + (next?.hashCode() ?: 0)
    }

    override fun equals(other: Any?): Boolean = other is C8Chain && other.id == id && other.next == next
}

val C8_HASH_CALLS = AtomicInteger()

/** Slumbers every Int as a String. */
object C8IntAsString : SlumberModule {
    override fun getAwaker(type: KType, attributes: TypedAttributes): Awaker? = null

    override fun getSlumberer(type: KType, attributes: TypedAttributes): Slumberer? = when (type.classifier) {
        Int::class -> object : Slumberer {
            override fun slumber(data: Any?, context: Slumberer.Context): Any? = data?.toString()
        }

        else -> null
    }
}

/** Step D of ULTRA-00340, cluster C-8. Each test states the correct behaviour behind a [knownDefect] marker. */
class C8SlumberCacheSpec : StringSpec({

    fun newCache(): SlumberCache = SlumberCache(FastCache.Builder<Any?, Any?>().apply { maxEntries(1_000) }.build())

    fun freshConfig() = SlumberConfig.default.copy(lookup = SlumberConfig.Lookup())

    "P2A-4 P7B-2 P2B-14 D3: two equal instances that slumber differently each get their own output" {
        val codec = freshConfig().withSlumberCache(newCache()).codec()

        codec.slumber(C8Status(404, "Not Found"))

        knownDefect("P2A-4") {
            codec.slumber(C8Status(404, "Gone fishing")) shouldEqualStrictly
                    mapOf("value" to 404, "description" to "Gone fishing")
        }

        // Today: the first instance's output.
        codec.slumber(C8Status(404, "Gone fishing")) shouldEqualStrictly
                mapOf("value" to 404, "description" to "Not Found")
    }

    "D3: one cache shared by two configs serves each config its own shape" {
        val cache = newCache()
        val asString = SlumberConfig.default.prependModules(C8IntAsString).withSlumberCache(cache).codec()
        val plain = SlumberConfig.default.prependModules().withSlumberCache(cache).codec()

        asString.slumber(C8Box(1)) shouldEqualStrictly mapOf("v" to "1")

        knownDefect("D3") {
            plain.slumber(C8Box(1)) shouldEqualStrictly mapOf("v" to 1)
        }
    }

    "A3 P1A-6 P2A-5: a cached config caches a type its base config resolved first" {
        val cache = newCache()
        val base = freshConfig()
        val cached = base.withSlumberCache(cache)

        base.codec().slumber(C8Box(1))
        cached.codec().slumber(C8Box(1))

        knownDefect("A3/P2A-5") {
            cache.size shouldEqualStrictly 1
        }
    }

    "A3 P1A-6 P2A-5: the base config never writes into a cache it was not given" {
        val cache = newCache()
        val base = freshConfig()
        val cached = base.withSlumberCache(cache)

        cached.codec().slumber(C8Box(1))
        base.codec().slumber(C8Box(2))

        knownDefect("A3/P2A-5") {
            cache.size shouldEqualStrictly 1
        }

        // Today: the base config fills the cache too.
        cache.size shouldEqualStrictly 2
    }

    "A2 P1A-7 P1B-9: appendModules and prependModules keep the attributes" {
        val key = TypedKey<String>("C8")
        val config = SlumberConfig.default.withSlumberCache(newCache()).plusAttributes(TypedAttributes.of { add(key, "x") })

        knownDefect("A2/P1A-7") {
            config.prependModules(C8IntAsString).attributes.getSlumberCache().shouldNotBeNull()
        }
        knownDefect("A2/P1A-7") {
            config.appendModules(C8IntAsString).attributes[key] shouldEqualStrictly "x"
        }

        // Today: both reset the attributes.
        config.prependModules(C8IntAsString).attributes shouldEqualStrictly TypedAttributes.empty
        config.appendModules(C8IntAsString).attributes shouldEqualStrictly TypedAttributes.empty
    }

    "D4 P2A-4: a caller mutating a cached result does not change later results" {
        val codec = freshConfig().withSlumberCache(newCache()).codec()

        @Suppress("UNCHECKED_CAST")
        val first = codec.slumber(C8Box(1)) as MutableMap<String, Any?>
        first["v"] = 99

        knownDefect("D4") {
            codec.slumber(C8Box(1)) shouldEqualStrictly mapOf("v" to 1)
        }

        // Today: the live map is handed out again.
        codec.slumber(C8Box(1)) shouldEqualStrictly mapOf("v" to 99)
    }

    "P7A-6 P2C-6 D3: a cached slumber hashes each node of a chain a bounded number of times" {
        val codec = freshConfig().withSlumberCache(newCache()).codec()

        fun chain(depth: Int): C8Chain = (1 until depth).fold(C8Chain(0, null)) { acc, i -> C8Chain(i, acc) }

        fun hashCalls(depth: Int): Int {
            val value = chain(depth)
            C8_HASH_CALLS.set(0)
            codec.slumber(value)
            return C8_HASH_CALLS.get()
        }

        knownDefect("P2C-6") {
            hashCalls(100) shouldBeLessThanOrEqual 4 * 100
        }

        // Today: every level hashes its whole subtree, several times on a miss: quadratic, 4x for 2x the depth.
        hashCalls(200) shouldEqualStrictly 135_650
        hashCalls(400) shouldEqualStrictly 541_300
    }

    // Pinned today /////////////////////////////////////////////////////////////////////////////////////////////

    "P7C-7 pin (decision): the cache keeps every slumbered response object, secrets included, readable in-process" {
        val cache = newCache()
        val codec = freshConfig().withSlumberCache(cache).codec()

        codec.slumber(C8Login("S3CR3T"))

        cache.keys shouldEqualStrictly setOf(C8Login("S3CR3T"))
    }

    "D6 pin: SlumberCache.remove skips the exclusion guard, without consequence" {
        val wrapped = FastCache.Builder<Any?, Any?>().apply { maxEntries(10) }.build()
        val cache = SlumberCache(wrapped, excludedClasses = setOf(C8Box::class))

        cache.put(C8Box(1), "x")
        wrapped.put(C8Box(1), "y")

        // put refused the excluded key, remove reaches the wrapped cache anyway
        cache.get(C8Box(1)) shouldEqualStrictly null
        cache.remove(C8Box(1)) shouldEqualStrictly "y"
    }
})
