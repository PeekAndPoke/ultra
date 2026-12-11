@file:Suppress("DEPRECATION")

package io.peekandpoke.ultra.slumber.adjudication

import io.kotest.core.spec.style.StringSpec
import io.peekandpoke.ultra.cache.FastCache
import io.peekandpoke.ultra.common.TypedAttributes
import io.peekandpoke.ultra.common.TypedKey
import io.peekandpoke.ultra.slumber.Awaker
import io.peekandpoke.ultra.slumber.SlumberConfig
import io.peekandpoke.ultra.slumber.SlumberModule
import io.peekandpoke.ultra.slumber.Slumberer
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

/**
 * Step D of ULTRA-00340, cluster C-8. ULTRA-00340 decision 17 removed the slumber cache: `withSlumberCache` is an
 * inert, deprecated shim until its last caller (funktor-rest, ULTRA-00381) is gone. The former markers are the
 * regression tests of that removal.
 */
class C8SlumberCacheSpec : StringSpec({

    fun newCache(): SlumberCache = SlumberCache(FastCache.Builder<Any?, Any?>().apply { maxEntries(1_000) }.build())

    fun freshConfig() = SlumberConfig.default.copy(lookup = SlumberConfig.Lookup())

    "P2A-4 P7B-2 P2B-14 D3: two equal instances that slumber differently each get their own output" {
        val codec = freshConfig().withSlumberCache(newCache()).codec()

        codec.slumber(C8Status(404, "Not Found"))

        codec.slumber(C8Status(404, "Gone fishing")) shouldEqualStrictly
                mapOf("value" to 404, "description" to "Gone fishing")
    }

    "D3: one cache shared by two configs serves each config its own shape" {
        val cache = newCache()
        val asString = SlumberConfig.default.prependModules(C8IntAsString).withSlumberCache(cache).codec()
        val plain = SlumberConfig.default.prependModules().withSlumberCache(cache).codec()

        asString.slumber(C8Box(1)) shouldEqualStrictly mapOf("v" to "1")
        plain.slumber(C8Box(1)) shouldEqualStrictly mapOf("v" to 1)
    }

    // Decision 17: the markers asked for "the cached config caches, the base does not". With the cache removed
    // neither writes into it, whichever config resolved the type first.
    "A3 P1A-6 P2A-5: a config with a cache resolved after its base writes nothing into the cache" {
        val cache = newCache()
        val base = freshConfig()
        val cached = base.withSlumberCache(cache)

        base.codec().slumber(C8Box(1))
        cached.codec().slumber(C8Box(1))

        cache.size shouldEqualStrictly 0
    }

    "A3 P1A-6 P2A-5: the base config never writes into a cache it was not given" {
        val cache = newCache()
        val base = freshConfig()
        val cached = base.withSlumberCache(cache)

        cached.codec().slumber(C8Box(1))
        base.codec().slumber(C8Box(2))

        cache.size shouldEqualStrictly 0
    }

    "A2 P1A-7 P1B-9: appendModules and prependModules keep the attributes" {
        val key = TypedKey<String>("C8")
        val config = SlumberConfig.default.plusAttributes(TypedAttributes.of { add(key, "x") })

        config.prependModules(C8IntAsString).attributes[key] shouldEqualStrictly "x"
        config.appendModules(C8IntAsString).attributes[key] shouldEqualStrictly "x"
    }

    "D4 P2A-4: a caller mutating a result does not change later results" {
        val codec = freshConfig().withSlumberCache(newCache()).codec()

        @Suppress("UNCHECKED_CAST")
        val first = codec.slumber(C8Box(1)) as MutableMap<String, Any?>
        first["v"] = 99

        codec.slumber(C8Box(1)) shouldEqualStrictly mapOf("v" to 1)
    }

    "P7A-6 P2C-6 D3: slumbering a chain hashes no node" {
        val codec = freshConfig().withSlumberCache(newCache()).codec()

        fun chain(depth: Int): C8Chain = (1 until depth).fold(C8Chain(0, null)) { acc, i -> C8Chain(i, acc) }

        fun hashCalls(depth: Int): Int {
            val value = chain(depth)
            C8_HASH_CALLS.set(0)
            codec.slumber(value)
            return C8_HASH_CALLS.get()
        }

        // Was 135,650 at depth 200 and 541,300 at depth 400 (quadratic) with the cache.
        hashCalls(200) shouldEqualStrictly 0
    }

    // Decision 17 settles P7C-7 by removal: nothing is retained.
    "P7C-7: a slumbered response object is not retained" {
        val cache = newCache()
        val codec = freshConfig().withSlumberCache(cache).codec()

        codec.slumber(C8Login("S3CR3T"))

        cache.keys shouldEqualStrictly emptySet<Any?>()
    }

    "D6: SlumberCache.remove honours the exclusion guard like get, has, put and getOrPut" {
        val wrapped = FastCache.Builder<Any?, Any?>().apply { maxEntries(10) }.build()
        val cache = SlumberCache(wrapped, excludedClasses = setOf(C8Box::class))

        cache.put(C8Box(1), "x")
        wrapped.put(C8Box(1), "y")

        cache.get(C8Box(1)) shouldEqualStrictly null
        cache.remove(C8Box(1)) shouldEqualStrictly null
        wrapped.get(C8Box(1)) shouldEqualStrictly "y"
    }
})
