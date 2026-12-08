package io.peekandpoke.ultra.slumber.benchmark

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.annotation.RequiresTag
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import io.peekandpoke.ultra.common.TypedAttributes
import io.peekandpoke.ultra.datetime.MpInstant
import io.peekandpoke.ultra.datetime.MpLocalDate
import io.peekandpoke.ultra.datetime.MpLocalDateTime
import io.peekandpoke.ultra.datetime.MpLocalTime
import io.peekandpoke.ultra.datetime.MpTimezone
import io.peekandpoke.ultra.datetime.MpZonedDateTime
import io.peekandpoke.ultra.slumber.Awaker
import io.peekandpoke.ultra.slumber.AwakerException
import io.peekandpoke.ultra.slumber.Codec
import io.peekandpoke.ultra.slumber.SlumberConfig
import io.peekandpoke.ultra.slumber.SlumberModule
import io.peekandpoke.ultra.slumber.Slumberer
import io.peekandpoke.ultra.slumber.SlumbererException
import io.peekandpoke.ultra.slumber.builtin.objects.DataClassSlumberer.Companion.withSlumberCache
import kotlinx.datetime.Month
import kotlinx.datetime.TimeZone
import java.lang.management.ManagementFactory
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicLong
import kotlin.reflect.KType
import kotlin.reflect.typeOf
import kotlin.time.Duration.Companion.minutes
import com.sun.management.ThreadMXBean as SunThreadMXBean

/** The kotest tag that selects the benchmark; without it in `KOTEST_TAGS` the spec does not run. */
const val SLUMBER_BENCHMARK_TAG = "SlumberBenchmark"

/** Flat shape: ten scalars. */
data class BenchFlat(
    val id: String,
    val name: String,
    val count: Int,
    val rank: Int,
    val level: Int,
    val createdAt: Long,
    val updatedAt: Long,
    val ratio: Double,
    val score: Double,
    val active: Boolean,
)

/** Nested shape, level 3. */
data class BenchLeaf(val key: String, val value: Int, val weight: Double)

/** Nested shape, level 2: holds the 50-element list. */
data class BenchMiddle(val name: String, val leaves: List<BenchLeaf>)

/** Nested shape, level 1. */
data class BenchNested(val id: String, val owner: BenchFlat, val middle: BenchMiddle)

/** Sealed hierarchy, slumbered as a list of mixed children. */
sealed class BenchShape {
    data class Circle(val radius: Double) : BenchShape()
    data class Rect(val width: Double, val height: Double) : BenchShape()
    data class Label(val text: String, val size: Int) : BenchShape()
}

/** Map-heavy shape. */
data class BenchMapHeavy(
    val counts: Map<String, Int>,
    val flats: Map<String, BenchFlat>,
    val tags: Map<String, List<String>>,
)

/** Datetime-heavy shape: one of each Mp type plus a list of zoned date times. */
data class BenchDates(
    val instant: MpInstant,
    val zoned: MpZonedDateTime,
    val date: MpLocalDate,
    val dateTime: MpLocalDateTime,
    val time: MpLocalTime,
    val timezone: MpTimezone,
    val schedule: List<MpZonedDateTime>,
)

/** Rejected by [BenchRejectingModule] on slumber. */
data class BenchPoison(val reason: String)

/** Rejected on slumber after the whole [nested] graph: [tail] is a [BenchPoison]. */
data class BenchRejectSlumber(val nested: BenchNested, val tail: BenchPoison)

/**
 * A custom module whose slumberer rejects every [BenchPoison], as a validating custom codec would.
 *
 * The built-in slumberers dispatch nested values on their runtime class and so have no deep rejection of
 * their own; a custom codec throwing a [SlumbererException] is how a slumber reaches the second pass.
 */
object BenchRejectingModule : SlumberModule {
    override fun getAwaker(type: KType, attributes: TypedAttributes): Awaker? = null

    override fun getSlumberer(type: KType, attributes: TypedAttributes): Slumberer? = when (type.classifier) {
        BenchPoison::class -> object : Slumberer {
            override fun slumber(data: Any?, context: Slumberer.Context): Any? = context.reportNullError(data)
        }

        else -> null
    }
}

/**
 * Baseline benchmark of Slumber (ULTRA-00340, step B). Not part of the normal test run.
 *
 * Run: `KOTEST_TAGS=SlumberBenchmark console/wt-gradle.sh :ultra:slumber:jvmTest`. The table is printed to
 * stdout, which lands in the `system-out` of the spec's JUnit XML.
 *
 * Method per row: `WARMUP_MS` of warm-up, then `BATCHES` batches sized to about `BATCH_MS` each. ns/op is the
 * median batch (wall clock; for the threaded rows, wall time over all threads' ops). cpu ns/op and bytes/op are
 * the measured batches' `getCurrentThreadCpuTime` and `getCurrentThreadAllocatedBytes`, summed over all threads,
 * over their ops.
 */
@Tags(SLUMBER_BENCHMARK_TAG)
@RequiresTag(SLUMBER_BENCHMARK_TAG)
class SlumberBenchmarkSpec : StringSpec({

    "Slumber baseline benchmark".config(timeout = 30.minutes) {
        SlumberBenchmark().run()
    }
}) {
    companion object {
        const val WARMUP_MS = 3_000L
        const val BATCH_MS = 100L
        const val BATCHES = 30
        const val THREADS = 8
    }
}

private class SlumberBenchmark {

    private class Row(
        val shape: String,
        val direction: String,
        val nsPerOp: Double,
        val cpuNsPerOp: Double,
        val bytesPerOp: Double,
        val ops: Long,
    )

    private val threadBean = ManagementFactory.getThreadMXBean() as SunThreadMXBean

    private val rows = mutableListOf<Row>()

    @Volatile
    private var sink: Any? = null

    /** A config with its OWN Lookup: copies of [SlumberConfig.default] share its Lookup and its resolved codecs. */
    private fun freshConfig() = SlumberConfig(modules = SlumberConfig.default.modules)

    private val flatType = typeOf<BenchFlat>()
    private val nestedType = typeOf<BenchNested>()
    private val shapesType = typeOf<List<BenchShape>>()
    private val mapHeavyType = typeOf<BenchMapHeavy>()
    private val datesType = typeOf<BenchDates>()
    private val rejectSlumberType = typeOf<BenchRejectSlumber>()

    private fun flat(i: Int) = BenchFlat(
        id = "id-$i",
        name = "name-$i",
        count = i,
        rank = i * 2,
        level = i % 7,
        createdAt = 1_700_000_000_000L + i,
        updatedAt = 1_700_000_100_000L + i,
        ratio = i / 3.0,
        score = i * 1.5,
        active = i % 2 == 0,
    )

    private val flatValue = flat(1)

    private val nestedValue = BenchNested(
        id = "root",
        owner = flat(2),
        middle = BenchMiddle(
            name = "middle",
            leaves = (0 until 50).map { BenchLeaf(key = "leaf-$it", value = it, weight = it * 0.25) },
        ),
    )

    private val shapesValue: List<BenchShape> = (0 until 50).map {
        when (it % 3) {
            0 -> BenchShape.Circle(radius = it.toDouble())
            1 -> BenchShape.Rect(width = it.toDouble(), height = it * 2.0)
            else -> BenchShape.Label(text = "label-$it", size = it)
        }
    }

    private val mapHeavyValue = BenchMapHeavy(
        counts = (0 until 50).associate { "count-$it" to it },
        flats = (0 until 20).associate { "flat-$it" to flat(it) },
        tags = (0 until 10).associate { "tag-$it" to listOf("a-$it", "b-$it", "c-$it") },
    )

    private val datesValue = run {
        val berlin = TimeZone.of("Europe/Berlin")
        val dateTime = MpLocalDateTime.of(2022, Month.APRIL, 5, 12, 13, 14)

        BenchDates(
            instant = MpLocalDate.of(2022, Month.APRIL, 5).atStartOfDay(TimeZone.UTC).toInstant(),
            zoned = dateTime.atZone(berlin),
            date = MpLocalDate.of(2022, Month.APRIL, 5),
            dateTime = dateTime,
            time = MpLocalTime.of(22, 30),
            timezone = MpTimezone.of("Europe/Berlin"),
            schedule = (0 until 20).map { MpLocalDateTime.of(2022, Month.APRIL, 5, it, 0, 0).atZone(berlin) },
        )
    }

    private val rejectSlumberValue = BenchRejectSlumber(nested = nestedValue, tail = BenchPoison("rejected"))

    fun run() {
        val codec = freshConfig().codec()
        val cachedCodec = freshConfig().withSlumberCache { maxEntries(10_000) }.codec()
        val rejectingCodec = freshConfig().prependModules(BenchRejectingModule).codec()

        val flatRaw = roundTrip(codec, flatType, flatValue)
        val nestedRaw = roundTrip(codec, nestedType, nestedValue)
        val shapesRaw = roundTrip(codec, shapesType, shapesValue)
        val mapHeavyRaw = roundTrip(codec, mapHeavyType, mapHeavyValue)
        val datesRaw = roundTrip(codec, datesType, datesValue)
        roundTrip(cachedCodec, flatType, flatValue)
        roundTrip(cachedCodec, nestedType, nestedValue)

        // The cache is really in use: the same instance slumbers to the same map.
        cachedCodec.slumber(nestedType, nestedValue) shouldBeSameInstanceAs cachedCodec.slumber(nestedType, nestedValue)

        // The rejected inputs really are rejected, after the fast pass got deep into the graph.
        val rejectAwakeRaw = rejectedNestedRaw(nestedRaw)
        shouldThrow<AwakerException> { codec.awake(nestedType, rejectAwakeRaw) }
        shouldThrow<SlumbererException> { rejectingCodec.slumber(rejectSlumberType, rejectSlumberValue) }

        both("flat", codec, flatType, flatValue, flatRaw)
        both("nested", codec, nestedType, nestedValue, nestedRaw)
        both("sealed list (50)", codec, shapesType, shapesValue, shapesRaw)
        both("map-heavy", codec, mapHeavyType, mapHeavyValue, mapHeavyRaw)
        both("datetime-heavy", codec, datesType, datesValue, datesRaw)

        measure("flat, cold (fresh Lookup)", "slumber") { freshConfig().codec().slumber(flatType, flatValue) }
        measure("flat, cold (fresh Lookup)", "awake") { freshConfig().codec().awake(flatType, flatRaw) }

        measure("nested, rejected (2 passes)", "slumber") {
            try {
                rejectingCodec.slumber(rejectSlumberType, rejectSlumberValue)
            } catch (e: SlumbererException) {
                e
            }
        }
        measure("nested, rejected (2 passes)", "awake") {
            try {
                codec.awake(nestedType, rejectAwakeRaw)
            } catch (e: AwakerException) {
                e
            }
        }

        both("flat, SlumberCache", cachedCodec, flatType, flatValue, flatRaw)
        both("nested, SlumberCache", cachedCodec, nestedType, nestedValue, nestedRaw)

        val threaded = "nested, ${SlumberBenchmarkSpec.THREADS} threads, one codec"
        measureThreads(threaded, "slumber") { codec.slumber(nestedType, nestedValue) }
        measureThreads(threaded, "awake") { codec.awake(nestedType, nestedRaw) }

        printTable()
    }

    private fun roundTrip(codec: Codec, type: KType, value: Any): Any? {
        val raw = codec.slumber(type, value)
        codec.awake(type, raw) shouldBe value
        return raw
    }

    /** The nested raw data with the LAST leaf's `value` made unreadable, so the fast pass fails late. */
    @Suppress("UNCHECKED_CAST")
    private fun rejectedNestedRaw(raw: Any?): Map<String, Any?> {
        val root = raw as Map<String, Any?>
        val middle = root.getValue("middle") as Map<String, Any?>
        val leaves = middle.getValue("leaves") as List<Map<String, Any?>>
        val badLeaves = leaves.dropLast(1) + leaves.last().plus("value" to "not-a-number")

        return root.plus("middle" to middle.plus("leaves" to badLeaves))
    }

    private fun both(shape: String, codec: Codec, type: KType, value: Any, raw: Any?) {
        measure(shape, "slumber") { codec.slumber(type, value) }
        measure(shape, "awake") { codec.awake(type, raw) }
    }

    private fun measure(shape: String, direction: String, op: () -> Any?) {
        System.gc()

        val warmupOps = runFor(SlumberBenchmarkSpec.WARMUP_MS, op)
        val batchOps = (warmupOps * SlumberBenchmarkSpec.BATCH_MS / SlumberBenchmarkSpec.WARMUP_MS).coerceAtLeast(1)

        val nsPerOp = mutableListOf<Double>()
        val bytesBefore = threadBean.currentThreadAllocatedBytes
        val cpuBefore = threadBean.currentThreadCpuTime

        repeat(SlumberBenchmarkSpec.BATCHES) {
            val start = System.nanoTime()
            for (i in 0 until batchOps) {
                sink = op()
            }
            nsPerOp.add((System.nanoTime() - start).toDouble() / batchOps)
        }

        val bytes = threadBean.currentThreadAllocatedBytes - bytesBefore
        val cpu = threadBean.currentThreadCpuTime - cpuBefore
        val totalOps = batchOps * SlumberBenchmarkSpec.BATCHES

        rows.add(
            Row(shape, direction, nsPerOp.median(), cpu.toDouble() / totalOps, bytes.toDouble() / totalOps, batchOps)
        )
    }

    /** [THREADS][SlumberBenchmarkSpec.THREADS] threads run [op] together; ns/op is wall time over all threads' ops. */
    private fun measureThreads(shape: String, direction: String, op: () -> Any?) {
        System.gc()

        val threads = SlumberBenchmarkSpec.THREADS
        val warmupOps = AtomicLong()
        val warmupDone = CountDownLatch(threads)

        repeat(threads) {
            Thread {
                warmupOps.addAndGet(runFor(SlumberBenchmarkSpec.WARMUP_MS, op))
                warmupDone.countDown()
            }.start()
        }
        warmupDone.await()

        val batchOps = (warmupOps.get() / threads * SlumberBenchmarkSpec.BATCH_MS / SlumberBenchmarkSpec.WARMUP_MS)
            .coerceAtLeast(1)

        val nsPerOp = mutableListOf<Double>()
        val bytes = AtomicLong()
        val cpu = AtomicLong()

        repeat(SlumberBenchmarkSpec.BATCHES) {
            val ready = CountDownLatch(threads)
            val go = CountDownLatch(1)
            val done = CountDownLatch(threads)

            repeat(threads) {
                Thread {
                    ready.countDown()
                    go.await()
                    val before = threadBean.currentThreadAllocatedBytes
                    val cpuStart = threadBean.currentThreadCpuTime
                    for (i in 0 until batchOps) {
                        sink = op()
                    }
                    cpu.addAndGet(threadBean.currentThreadCpuTime - cpuStart)
                    bytes.addAndGet(threadBean.currentThreadAllocatedBytes - before)
                    done.countDown()
                }.start()
            }

            ready.await()
            val start = System.nanoTime()
            go.countDown()
            done.await()
            nsPerOp.add((System.nanoTime() - start).toDouble() / (batchOps * threads))
        }

        val totalOps = batchOps * threads * SlumberBenchmarkSpec.BATCHES

        rows.add(
            Row(
                shape = shape,
                direction = direction,
                nsPerOp = nsPerOp.median(),
                cpuNsPerOp = cpu.get().toDouble() / totalOps,
                bytesPerOp = bytes.get().toDouble() / totalOps,
                ops = batchOps,
            )
        )
    }

    private fun runFor(millis: Long, op: () -> Any?): Long {
        val end = System.nanoTime() + millis * 1_000_000
        var ops = 0L

        while (System.nanoTime() < end) {
            sink = op()
            ops++
        }

        return ops
    }

    private fun List<Double>.median(): Double {
        val sorted = sorted()
        val mid = sorted.size / 2

        return if (sorted.size % 2 == 0) (sorted[mid - 1] + sorted[mid]) / 2 else sorted[mid]
    }

    private fun printTable() {
        val runtime = Runtime.getRuntime()

        println("SLUMBER-BENCH java=${System.getProperty("java.version")} cpus=${runtime.availableProcessors()} " +
                "maxHeapMb=${runtime.maxMemory() / 1024 / 1024}")
        println(
            "SLUMBER-BENCH | %-36s | %-7s | %12s | %12s | %12s | %10s |".format(
                Locale.ROOT, "shape", "dir", "ns/op", "cpu ns/op", "bytes/op", "ops/batch",
            )
        )

        rows.forEach {
            println(
                "SLUMBER-BENCH | %-36s | %-7s | %12.1f | %12.1f | %12.0f | %10d |".format(
                    Locale.ROOT, it.shape, it.direction, it.nsPerOp, it.cpuNsPerOp, it.bytesPerOp, it.ops,
                )
            )
        }
    }
}
