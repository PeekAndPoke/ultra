package io.peekandpoke.ultra.slumber.adjudication

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.types.shouldBeInstanceOf
import io.peekandpoke.ultra.common.TypedAttributes
import io.peekandpoke.ultra.slumber.Awaker
import io.peekandpoke.ultra.slumber.Codec
import io.peekandpoke.ultra.slumber.SlumberConfig
import io.peekandpoke.ultra.slumber.SlumberModule
import io.peekandpoke.ultra.slumber.Slumberer
import io.peekandpoke.ultra.slumber.matrix.shouldEqualStrictly
import java.util.Collections
import java.util.Random
import java.util.concurrent.ConcurrentMap
import java.util.concurrent.CountDownLatch
import kotlin.reflect.KType
import kotlin.reflect.KTypeProjection
import kotlin.reflect.full.createType
import kotlin.reflect.typeOf

// ULTRA-00340 step D, cluster C-7: concurrency of the resolution caches. Fixed in batch F1.

/** A type no module can awake: not a data class, and its constructor takes parameters. */
class C7Unresolvable(val x: Int)

/** Step D of ULTRA-00340, cluster C-7; the regression tests of fix batch F1. */
class C7ConcurrencySpec : StringSpec({

    "P1A-1 P1C-7 P7A-1 A1: the Lookup maps are safe for concurrent writers" {
        val lookup = SlumberConfig.Lookup()

        lookup.awakers.shouldBeInstanceOf<ConcurrentMap<*, *>>()
        lookup.slumberers.shouldBeInstanceOf<ConcurrentMap<*, *>>()
    }

    // Red on the LinkedHashMap Lookup in 5 of 5 rounds of the step D probe (run D3): the keys iterated after the
    // threads joined missed between 8 and 1,596 of the 1,600 types, or the iteration threw.
    "P1A-1 A1: 8 threads resolving 1,600 types on one config leave every type resolved exactly once in the Lookup" {
        val leafTypes: List<KType> = listOf(
            typeOf<Int>(), typeOf<String>(), typeOf<Long>(), typeOf<Double>(), typeOf<Boolean>(),
            typeOf<Int?>(), typeOf<String?>(), typeOf<Long?>(), typeOf<Double?>(), typeOf<Boolean?>(),
            typeOf<List<Int>>(), typeOf<List<String>>(), typeOf<Set<Int>>(), typeOf<Map<String, Int>>(),
            typeOf<List<Int>?>(), typeOf<Set<String>>(), typeOf<Map<String, String>>(), typeOf<Short>(),
            typeOf<Byte>(), typeOf<Float>(), typeOf<Char>(), typeOf<Short?>(), typeOf<Byte?>(), typeOf<Float?>(),
            typeOf<Char?>(), typeOf<C7Unresolvable>(), typeOf<C7Unresolvable?>(), typeOf<List<C7Unresolvable>>(),
            typeOf<Map<String, C7Unresolvable>>(), typeOf<Set<Long>>(), typeOf<Set<Double>>(), typeOf<List<Long>>(),
            typeOf<List<Double>>(), typeOf<Array<Int>>(), typeOf<IntArray>(), typeOf<LongArray>(), typeOf<Any>(),
            typeOf<Any?>(), typeOf<List<Boolean>>(), typeOf<Map<String, Long>>(),
        )
        val types = leafTypes.flatMap { a ->
            leafTypes.map { b ->
                Pair::class.createType(listOf(KTypeProjection.invariant(a), KTypeProjection.invariant(b)))
            }
        }

        repeat(5) { round ->
            val config = SlumberConfig.default.copy(lookup = SlumberConfig.Lookup())
            val seen = Collections.synchronizedList(mutableListOf<Pair<KType, Awaker>>())
            val seenSlumberers = Collections.synchronizedList(mutableListOf<Pair<KType, Slumberer>>())
            val errors = Collections.synchronizedList(mutableListOf<Throwable>())
            val start = CountDownLatch(1)

            val threads = (0 until 8).map { t ->
                Thread {
                    start.await()
                    types.shuffled(Random(t.toLong() + round * 100L)).forEach { type ->
                        try {
                            seen.add(type to config.getAwaker(type))
                            seenSlumberers.add(type to config.getSlumberer(type))
                        } catch (e: Throwable) {
                            errors.add(e)
                        }
                    }
                }.also { it.start() }
            }

            start.countDown()
            threads.forEach { it.join(60_000) }

            // A thread still running would let the checks below pass on a partial state.
            threads.count { it.isAlive } shouldEqualStrictly 0
            errors.toList() shouldEqualStrictly emptyList<Throwable>()

            val keys = config.lookup.awakers.keys.toList()
            keys.size shouldEqualStrictly keys.toSet().size
            keys.containsAll(types) shouldEqualStrictly true

            // Every caller got the instance the Lookup kept, so a racing resolution never hands out a second one.
            seen.count { (type, awaker) -> config.lookup.awakers[type] !== awaker } shouldEqualStrictly 0
            seenSlumberers.size shouldEqualStrictly 8 * types.size
            seenSlumberers.count { (type, slumberer) -> config.lookup.slumberers[type] !== slumberer }
                .shouldEqualStrictly(0)
        }
    }

    "A4 P1A-1 P7A-1: the process-wide class2typeCache is safe for concurrent writers" {
        // Fixed by a ClassValue: the map field is gone, and the ClassValue pins no ClassLoader.
        val names = Codec::class.java.declaredFields.map { it.name }

        names.contains("class2typeCache") shouldEqualStrictly false
        ClassValue::class.java.isAssignableFrom(Codec::class.java.getDeclaredField("class2type").type) shouldEqualStrictly
                true
    }

    // Was pinned: two configs from the same modules were never equal, the Lookup took part in equals (A5).
    "A5: two configs built from the same modules and attributes are equal, whatever their Lookup" {
        val a = SlumberConfig.default.copy(lookup = SlumberConfig.Lookup())
        val b = SlumberConfig.default.copy(lookup = SlumberConfig.Lookup())

        (a == b) shouldEqualStrictly true
        (a.hashCode() == b.hashCode()) shouldEqualStrictly true
        (a == b.prependModules(object : SlumberModule {
            override fun getAwaker(type: KType, attributes: TypedAttributes): Awaker? = null
            override fun getSlumberer(type: KType, attributes: TypedAttributes): Slumberer? = null
        })) shouldEqualStrictly false
    }

    // Changed by ULTRA-00340 decision 49 ("Null reads, present loud", ULTRA-00383 round 3): the awaker side no
    // longer fails at resolution. A type no module resolves gets a cached NoCodecAwaker.
    "A6: a type no module resolves is resolved once; a present value fails with IllegalStateException" {
        var calls = 0
        val counting = object : SlumberModule {
            override fun getAwaker(type: KType, attributes: TypedAttributes): Awaker? {
                if (type == typeOf<C7Unresolvable>()) calls++
                return null
            }

            override fun getSlumberer(type: KType, attributes: TypedAttributes): Slumberer? = null
        }

        val config = SlumberConfig.default.prependModules(counting)
        val codec = config.codec()

        repeat(3) {
            shouldThrow<IllegalStateException> { codec.awake(typeOf<C7Unresolvable>(), mapOf("x" to 1)) }
        }
        codec.awake(typeOf<C7Unresolvable?>(), null) shouldEqualStrictly null

        calls shouldEqualStrictly 1
        config.lookup.awakers.containsKey(typeOf<C7Unresolvable>()) shouldEqualStrictly true
    }

    // Fixed in batch F1: the slumberer side re-resolved a type no module can slumber on every call. The
    // IllegalStateException half is P1A-8 (decision 18).
    "A6: a type no module can slumber is resolved once and fails on every call" {
        var calls = 0
        val counting = object : SlumberModule {
            override fun getAwaker(type: KType, attributes: TypedAttributes): Awaker? = null

            override fun getSlumberer(type: KType, attributes: TypedAttributes): Slumberer? {
                if (type == typeOf<C7Unresolvable>()) calls++
                return null
            }
        }

        // Only the counting module: BuiltInModule would slumber any class.
        val codec = SlumberConfig(modules = listOf(counting)).codec()

        repeat(3) {
            shouldThrow<IllegalStateException> { codec.slumber(typeOf<C7Unresolvable>(), C7Unresolvable(1)) }
        }

        calls shouldEqualStrictly 1
    }
})
