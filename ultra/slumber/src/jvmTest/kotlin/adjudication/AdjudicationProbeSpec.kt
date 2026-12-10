package io.peekandpoke.ultra.slumber.adjudication

import io.kotest.core.annotation.RequiresTag
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
import io.peekandpoke.ultra.common.TypedAttributes
import io.peekandpoke.ultra.slumber.Awaker
import io.peekandpoke.ultra.slumber.AwakerException
import io.peekandpoke.ultra.slumber.Codec
import io.peekandpoke.ultra.slumber.Codec.Companion.approximatedType
import io.peekandpoke.ultra.slumber.JsonUtil.unwrap
import io.peekandpoke.ultra.slumber.SlumberConfig
import io.peekandpoke.ultra.slumber.SlumberException
import io.peekandpoke.ultra.slumber.SlumberModule
import io.peekandpoke.ultra.slumber.Slumberer
import io.peekandpoke.ultra.slumber.awake
import kotlinx.serialization.json.Json
import java.lang.management.ManagementFactory
import java.net.URI
import java.nio.file.FileSystems
import java.nio.file.Files
import java.util.Collections
import java.util.Random
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.reflect.KClass
import kotlin.reflect.KType
import kotlin.reflect.KTypeProjection
import kotlin.reflect.typeOf
import kotlin.time.Duration.Companion.minutes
import com.sun.management.ThreadMXBean as SunThreadMXBean
import kotlin.reflect.full.createType as kotlinCreateType

const val SLUMBER_ADJUDICATION_PROBE_TAG = "SlumberAdjudicationProbe"

/** A recursive body type for the depth probes. */
data class ProbeNode(val next: ProbeNode? = null, val leaf: ProbeLeaf? = null)

/** Met first at the bottom of a deep [ProbeNode] chain; its companion runs a static initializer. */
data class ProbeLeaf(val v: Int) {
    companion object {
        val table: List<Int> = (0..10).map { it * 2 }
    }

    init {
        require(table.isNotEmpty())
    }
}

/** Recursive type for the escalation probe only, so nothing else constructs [ProbeEscLeaf] first. */
data class ProbeEscNode(val next: ProbeEscNode? = null, val leaf: ProbeEscLeaf? = null)

/** Met first at the bottom of a deep [ProbeEscNode] chain; its companion runs a static initializer. */
data class ProbeEscLeaf(val v: Int) {
    companion object {
        val table: List<Int> = (0..10).map { it * 2 }
    }

    init {
        require(table.isNotEmpty())
    }
}

/** P2C-2 shape. */
data class ProbeInner(val a: String)

/** P2C-2 shape. */
data class ProbeItem(val x: ProbeInner = ProbeInner("d"))

/** P2C-2 shape. */
data class ProbeReq(val items: List<ProbeItem>, val must: String)

/** P4C-1 shape. */
data class ProbeTags(val tags: Map<String, List<Int>>)

/** P4C-8: a set element that is not Comparable, so a colliding HashMap bin cannot be searched as a tree. */
@JvmInline
value class ProbeId(val v: String)

/**
 * Measurements for ULTRA-00340 step D run D3 (C-7, C-9). Not part of the normal run: timing, concurrency and stack
 * depth. Run: `KOTEST_TAGS=SlumberAdjudicationProbe console/wt-gradle.sh :ultra:slumber:jvmTest`; the numbers land
 * in the `system-out` of the spec's JUnit XML.
 */
@Tags(SLUMBER_ADJUDICATION_PROBE_TAG)
@RequiresTag(SLUMBER_ADJUDICATION_PROBE_TAG)
class AdjudicationProbeSpec : StringSpec({

    val threadBean = ManagementFactory.getThreadMXBean() as SunThreadMXBean

    fun report(line: String) = println("PROBE $line")

    fun timeMs(block: () -> Unit): Long {
        val start = System.nanoTime()
        block()
        return (System.nanoTime() - start) / 1_000_000
    }

    /** Smallest depth in [lo, hi] for which [attempt] overflows the stack, or null. Monotonic by assumption. */
    fun overflowDepth(lo: Int, hi: Int, attempt: (Int) -> Unit): Int? {
        fun overflows(d: Int): Boolean = try {
            attempt(d)
            false
        } catch (_: StackOverflowError) {
            true
        } catch (_: Exception) {
            false
        } catch (_: SlumberException) {
            false
        }

        if (!overflows(hi)) return null
        var a = lo
        var b = hi
        while (a < b) {
            val m = (a + b) / 2
            if (overflows(m)) b = m else a = m + 1
        }
        return a
    }

    "C-7 P1A-1: 8 threads resolve 1,600 fresh Pair types on one fresh config".config(timeout = 2.minutes) {
        val leafTypes: List<KType> = listOf(
            typeOf<Int>(), typeOf<String>(), typeOf<Long>(), typeOf<Double>(), typeOf<Boolean>(),
            typeOf<Int?>(), typeOf<String?>(), typeOf<Long?>(), typeOf<Double?>(), typeOf<Boolean?>(),
            typeOf<List<Int>>(), typeOf<List<String>>(), typeOf<Set<Int>>(), typeOf<Map<String, Int>>(),
            typeOf<List<Int>?>(), typeOf<Set<String>>(), typeOf<Map<String, String>>(), typeOf<Short>(),
            typeOf<Byte>(), typeOf<Float>(), typeOf<Char>(), typeOf<Short?>(), typeOf<Byte?>(), typeOf<Float?>(),
            typeOf<Char?>(), typeOf<ProbeInner>(), typeOf<ProbeItem>(), typeOf<ProbeLeaf>(), typeOf<ProbeInner?>(),
            typeOf<ProbeItem?>(), typeOf<ProbeLeaf?>(), typeOf<List<ProbeInner>>(), typeOf<List<ProbeLeaf>>(),
            typeOf<Map<String, ProbeInner>>(), typeOf<Set<ProbeLeaf>>(), typeOf<Array<Int>>(), typeOf<IntArray>(),
            typeOf<LongArray>(), typeOf<Any>(), typeOf<Any?>(),
        )

        repeat(5) { round ->
            val calls = ConcurrentHashMap<KType, AtomicInteger>()
            val counting = object : SlumberModule {
                override fun getAwaker(type: KType, attributes: TypedAttributes): Awaker? {
                    calls.computeIfAbsent(type) { AtomicInteger() }.incrementAndGet()
                    return null
                }

                override fun getSlumberer(type: KType, attributes: TypedAttributes): Slumberer? = null
            }

            val config = SlumberConfig.default.prependModules(counting)
            val types = leafTypes.flatMap { a ->
                leafTypes.map { b ->
                    Pair::class.kotlinCreateType(listOf(KTypeProjection.invariant(a), KTypeProjection.invariant(b)))
                }
            }

            val errors = Collections.synchronizedList(mutableListOf<Throwable>())
            val start = CountDownLatch(1)
            val threads = (0 until 8).map { t ->
                Thread {
                    start.await()
                    types.shuffled(Random(t.toLong() + round * 100)).forEach { type ->
                        try {
                            config.getAwaker(type)
                            config.getSlumberer(type)
                        } catch (e: Throwable) {
                            errors.add(e)
                        }
                    }
                }.also { it.start() }
            }

            val ms = timeMs {
                start.countDown()
                threads.forEach { it.join(60_000) }
            }

            val awakers = config.lookup.awakers
            val missing = (types).count { it !in awakers.keys }
            val iterated = awakers.entries.count()
            val iteratedKeys = try {
                awakers.keys.toList()
            } catch (e: Exception) {
                report("C7 round=$round iterating the keys threw ${e::class.simpleName}: ${e.message}")
                awakers.keys.iterator().let { iter -> generateSequence { if (iter.hasNext()) iter.next() else null }.take(100_000).toList() }
            }
            errors.firstOrNull()?.let { e ->
                report("C7 round=$round first error ${e::class.simpleName}: ${e.message} at " +
                        e.stackTrace.take(5).joinToString(" < ") { "${it.className}.${it.methodName}:${it.lineNumber}" })
            }
            val distinctIterated = iteratedKeys.distinct().size
            val pairKeysNotIterated = types.toSet().minus(iteratedKeys.toSet()).size
            val pairCalls = types.map { calls[it]?.get() ?: 0 }
            val resolvedTwice = pairCalls.count { it > 1 }
            val maxCalls = pairCalls.maxOrNull()
            val sameInstance = types.all { config.getAwaker(it) === config.getAwaker(it) }

            report(
                "C7 round=$round ms=$ms errors=${errors.size} ${errors.map { it::class.simpleName }.distinct()} " +
                        "awakers.size=${awakers.size} iterated=$iterated distinctIterated=$distinctIterated " +
                        "missingPairKeys(containsKey)=$missing pairKeysNotIterated=$pairKeysNotIterated " +
                        "pairTypesResolvedMoreThanOnce=$resolvedTwice/${types.size} maxCalls=$maxCalls " +
                        "stableAfter=$sameInstance"
            )
        }
    }

    "C-7 A4: 8 threads approximate the types of about 3,000 JDK classes".config(timeout = 2.minutes) {
        val jrt = FileSystems.getFileSystem(URI.create("jrt:/"))
        val names = Files.walk(jrt.getPath("/modules/java.base/java")).use { paths ->
            paths.map { it.toString() }
                .filter { it.endsWith(".class") && !it.contains("$") && !it.endsWith("module-info.class") }
                .map { it.removePrefix("/modules/java.base/").removeSuffix(".class").replace('/', '.') }
                .toList()
        }

        val classes: List<KClass<*>> = names.mapNotNull { name ->
            try {
                val cls = Class.forName(name, false, ClassLoader.getSystemClassLoader()).kotlin
                // pre-check with the plain reflection call, so the cache is not touched here
                cls.kotlinCreateType(cls.typeParameters.map { KTypeProjection.invariant(it.upperBounds[0]) })
                cls
            } catch (_: Throwable) {
                null
            }
        }.take(3_000)

        // Since ULTRA-00340 batch F1 the cache is a ClassValue: no size to read, so the probe checks the results.
        val results = ConcurrentHashMap<KClass<*>, KType>()
        val conflicts = AtomicInteger()

        val errors = Collections.synchronizedList(mutableListOf<Throwable>())
        val start = CountDownLatch(1)
        val threads = (0 until 8).map { t ->
            Thread {
                start.await()
                classes.shuffled(Random(t.toLong())).forEach { cls ->
                    try {
                        val type = cls.approximatedType()
                        if (results.putIfAbsent(cls, type).let { it != null && it != type }) conflicts.incrementAndGet()
                    } catch (e: Throwable) {
                        errors.add(e)
                    }
                }
            }.also { it.start() }
        }

        val ms = timeMs {
            start.countDown()
            threads.forEach { it.join(60_000) }
        }

        report(
            "A4 classes=${classes.size} ms=$ms errors=${errors.size} " +
                    "${errors.map { it::class.simpleName }.distinct()} results=${results.size} conflicts=$conflicts"
        )
    }

    "C-9 P1C-1 P2C-2: tracking pass time for N and 2N swallowed failures".config(timeout = 5.minutes) {
        val codec = Codec.default

        fun body(n: Int): Map<String, Any?> = mapOf(
            "items" to (0 until n).flatMap {
                listOf(mapOf("x" to emptyMap<String, Any?>()), mapOf("x" to mapOf("a" to null)))
            }
        )

        // warm-up
        repeat(3) {
            try {
                codec.awake(typeOf<ProbeReq>(), body(500))
            } catch (_: AwakerException) {
            }
        }

        listOf(1_000, 2_000, 4_000, 8_000).forEach { n ->
            val input = body(n)
            var messageLength = 0
            val times = (0 until 3).map {
                timeMs {
                    try {
                        codec.awake(typeOf<ProbeReq>(), input)
                    } catch (e: AwakerException) {
                        messageLength = e.message!!.length
                    }
                }
            }.sorted()
            val okTimes = (0 until 3).map {
                timeMs { codec.awake(typeOf<ProbeReq>(), input + ("must" to "m")) }
            }.sorted()

            report("P1C-1 pairs=$n rejectedMs=$times acceptedMs=$okTimes messageChars=$messageLength")
        }
    }

    "C-9 P1C-2 P4C-1: allocation of the tracking pass under one long map key".config(timeout = 5.minutes) {
        val codec = Codec.default

        fun allocated(block: () -> Unit): Long {
            val before = threadBean.getThreadAllocatedBytes(Thread.currentThread().id)
            block()
            return threadBean.getThreadAllocatedBytes(Thread.currentThread().id) - before
        }

        val n = 10_000

        listOf(1, 1_000, 10_000).forEach { k ->
            val input = mapOf("tags" to mapOf("a".repeat(k) to (List(n) { 1 } + listOf(null))))
            var messageLength = 0
            val run = {
                try {
                    codec.awake(typeOf<ProbeTags>(), input)
                } catch (e: AwakerException) {
                    messageLength = e.message!!.length
                }
                Unit
            }
            run()
            val bytes = allocated(run)
            val ms = timeMs(run)

            report("P4C-1 keyChars=$k elements=$n allocatedMB=${bytes / 1_000_000} ms=$ms messageChars=$messageLength")
        }
    }

    "C-9 P1C-3 P2C-3 P3C-2 P4C-3 P7C-2: depth at which a StackOverflowError appears".config(timeout = 5.minutes) {
        // Without the depth limit (F2), to measure the stack's margin over the default of 256.
        val codec = SlumberConfig.default.copy(maxDepth = Int.MAX_VALUE).codec()

        fun nodeInput(d: Int): Map<String, Any?> {
            var cur: Map<String, Any?> = mapOf("leaf" to mapOf("v" to 1))
            repeat(d) { cur = mapOf("next" to cur) }
            return cur
        }

        fun deepList(d: Int): Any {
            var cur: Any = emptyList<Any?>()
            repeat(d) { cur = listOf(cur) }
            return cur
        }

        report("thread=${Thread.currentThread().name}")

        val limited = try {
            Codec.default.awake(typeOf<ProbeNode>(), nodeInput(100_000))
            "accepted"
        } catch (e: AwakerException) {
            "refused: ${e.message}"
        }
        report("P1C-3 default codec, depth 100,000: $limited")

        val awakeNode = overflowDepth(10, 1_000_000) { d -> codec.awake(typeOf<ProbeNode>(), nodeInput(d)) }
        report("P1C-3 awake data class chain: overflow from depth $awakeNode")

        val slumberList = overflowDepth(10, 1_000_000) { d -> codec.slumber(typeOf<Map<String, Any?>>(), mapOf("a" to deepList(d))) }
        report("P4C-3 slumber Map<String, Any?> with nested lists: overflow from depth $slumberList")

        val awakeAny = overflowDepth(10, 1_000_000) { d -> codec.awake(typeOf<Map<String, Any?>>(), mapOf("a" to deepList(d))) }
        report("P4C-3 awake Map<String, Any?> (AnyAwaker, no recursion): overflow from depth $awakeAny")

        val cyclic = mutableListOf<Any?>()
        cyclic.add(cyclic)
        val cyclicResult = try {
            codec.slumber(typeOf<List<Any?>>(), cyclic)
            "no overflow"
        } catch (_: StackOverflowError) {
            "StackOverflowError"
        }
        report("P1A-F1 P2A-F3 slumber a self-containing list: $cyclicResult")

        val parseArrays = overflowDepth(10, 1_000_000) { d -> Json.parseToJsonElement("[".repeat(d) + "]".repeat(d)) }
        report("P7C-2 kotlinx parseToJsonElement nested arrays: overflow from depth $parseArrays")

        val parseObjects = overflowDepth(10, 1_000_000) { d ->
            Json.parseToJsonElement("{\"a\":".repeat(d) + "1" + "}".repeat(d))
        }
        report("P7C-2 kotlinx parseToJsonElement nested objects: overflow from depth $parseObjects")

        val unwrapObjects = overflowDepth(10, 1_000_000) { d ->
            val parsed = try {
                Json.parseToJsonElement("{\"a\":".repeat(d) + "1" + "}".repeat(d))
            } catch (_: StackOverflowError) {
                throw IllegalStateException("parse overflowed")
            }
            parsed.unwrap(maxDepth = Int.MAX_VALUE)
        }
        report("P7C-2 JsonUtil.unwrap nested objects: overflow from depth $unwrapObjects")
    }

    "C-9 P1C-3 escalation: an overflow during the first construction of a class".config(timeout = 5.minutes) {
        // Without the depth limit (F2): the hazard the limit keeps out of reach.
        val codec = SlumberConfig.default.copy(lookup = SlumberConfig.Lookup(), maxDepth = Int.MAX_VALUE).codec()

        fun nodeInput(d: Int): Map<String, Any?> {
            var cur: Map<String, Any?> = mapOf("leaf" to mapOf("v" to 1))
            repeat(d) { cur = mapOf("next" to cur) }
            return cur
        }

        // A plain chain without a leaf, to find the threshold without touching ProbeLeaf.
        fun chain(d: Int): Map<String, Any?> {
            var cur: Map<String, Any?> = emptyMap()
            repeat(d) { cur = mapOf("next" to cur) }
            return cur
        }

        val threshold = overflowDepth(10, 1_000_000) { d -> codec.awake(typeOf<ProbeEscNode>(), chain(d)) }!!
        report("escalation: plain chain overflows from depth $threshold")

        var firstSuccess: Int? = null
        val outcomes = mutableMapOf<String, Int>()
        for (d in threshold + 20 downTo threshold - 2_000) {
            val outcome = try {
                codec.awake(typeOf<ProbeEscNode>(), nodeInput(d))
                "ok"
            } catch (_: StackOverflowError) {
                "SOE"
            } catch (e: Throwable) {
                e::class.simpleName ?: "?"
            }
            outcomes[outcome] = (outcomes[outcome] ?: 0) + 1
            if (outcome == "ok") {
                firstSuccess = d
                break
            }
        }

        val after = try {
            codec.awake(ProbeEscLeaf::class, mapOf("v" to 1)).toString()
        } catch (e: Throwable) {
            "${e::class.simpleName}: ${e.message?.take(200)}"
        }
        val afterFresh = try {
            SlumberConfig.default.copy(lookup = SlumberConfig.Lookup()).codec()
                .awake(ProbeEscLeaf::class, mapOf("v" to 1)).toString()
        } catch (e: Throwable) {
            "${e::class.simpleName}: ${e.message?.take(200)}"
        }
        val table = try {
            ProbeEscLeaf.table.size.toString()
        } catch (e: Throwable) {
            "${e::class.simpleName}"
        }

        report(
            "escalation: outcomes=$outcomes firstSuccessDepth=$firstSuccess shallowAwakeAfter=$after " +
                    "freshConfigAfter=$afterFresh ProbeEscLeaf.table=$table"
        )
    }

    "C-10 P4C-8: awaking a Set of non-Comparable elements with equal hash codes".config(timeout = 5.minutes) {
        val codec = Codec.default

        /** All 2^[blocks] strings made of "Aa" and "BB" blocks; they share one String.hashCode. */
        fun colliding(blocks: Int): List<String> = (0 until (1 shl blocks)).map { bits ->
            (0 until blocks).joinToString("") { if ((bits shr it) and 1 == 0) "Aa" else "BB" }
        }

        fun random(n: Int, length: Int): List<String> {
            val rnd = Random(4711)
            return List(n) { (0 until length).map { 'a' + rnd.nextInt(26) }.joinToString("") }
        }

        // warm-up
        repeat(3) { codec.awake(typeOf<Set<ProbeId>>(), colliding(8)) }

        listOf(12, 13, 14).forEach { blocks ->
            val bad = colliding(blocks)
            val good = random(bad.size, blocks * 2)
            val badMs = (0 until 3).map { timeMs { codec.awake(typeOf<Set<ProbeId>>(), bad) } }.sorted()
            val goodMs = (0 until 3).map { timeMs { codec.awake(typeOf<Set<ProbeId>>(), good) } }.sorted()
            val stringMs = (0 until 3).map { timeMs { codec.awake(typeOf<Set<String>>(), bad) } }.sorted()

            report("P4C-8 n=${bad.size} collidingIdMs=$badMs randomIdMs=$goodMs collidingStringMs=$stringMs")
        }
    }

    "C-13 P6A-2 P6C-3: JsonUtil.unwrap of fractional numbers against integers".config(timeout = 5.minutes) {
        fun body(n: Int, token: String) = "[" + List(n) { token }.joinToString(",") + "]"

        val n = 300_000
        val fractions = Json.parseToJsonElement(body(n, "1.5"))
        val integers = Json.parseToJsonElement(body(n, "5"))

        // warm-up
        repeat(3) {
            fractions.unwrap()
            integers.unwrap()
        }

        val parseMs = (0 until 3).map { timeMs { Json.parseToJsonElement(body(n, "1.5")) } }.sorted()
        val fractionMs = (0 until 5).map { timeMs { fractions.unwrap() } }.sorted()
        val integerMs = (0 until 5).map { timeMs { integers.unwrap() } }.sorted()

        val start = threadBean.getThreadAllocatedBytes(Thread.currentThread().id)
        fractions.unwrap()
        val fractionMb = (threadBean.getThreadAllocatedBytes(Thread.currentThread().id) - start) / 1_000_000

        val start2 = threadBean.getThreadAllocatedBytes(Thread.currentThread().id)
        integers.unwrap()
        val integerMb = (threadBean.getThreadAllocatedBytes(Thread.currentThread().id) - start2) / 1_000_000

        report(
            "P6C-3 n=$n parse(1.5)Ms=$parseMs unwrap(1.5)Ms=$fractionMs unwrap(5)Ms=$integerMs " +
                    "alloc(1.5)MB=$fractionMb alloc(5)MB=$integerMb"
        )
    }
})
