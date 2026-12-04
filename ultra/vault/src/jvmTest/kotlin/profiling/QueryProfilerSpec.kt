package io.peekandpoke.ultra.vault.profiling

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.matchers.types.shouldBeSameInstanceAs
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

class QueryProfilerSpec : StringSpec({

    // StopWatch.Null //////////////////////////////////////////////////////////////////////////////

    "StopWatch.Null has empty entriesNs" {
        QueryProfiler.StopWatch.Null.entriesNs.shouldBeEmpty()
    }

    "StopWatch.Null has totalNs of 0" {
        QueryProfiler.StopWatch.Null.totalNs shouldBe 0
    }

    "StopWatch.Null has count of 0" {
        QueryProfiler.StopWatch.Null.count shouldBe 0
    }

    "StopWatch.Null invoke executes block and returns result" {
        val result = QueryProfiler.StopWatch.Null { 42 }

        result shouldBe 42
    }

    "StopWatch.Null async executes block and returns result" {
        val result = QueryProfiler.StopWatch.Null.async { "hello" }

        result shouldBe "hello"
    }

    // StopWatch.Impl //////////////////////////////////////////////////////////////////////////////

    "StopWatch.Impl starts with empty entriesNs" {
        val sw = QueryProfiler.StopWatch.Impl()

        sw.entriesNs.shouldBeEmpty()
        sw.totalNs shouldBe 0
        sw.count shouldBe 0
    }

    "StopWatch.Impl invoke records timing and returns result" {
        val sw = QueryProfiler.StopWatch.Impl()

        val result = sw { "result" }

        result shouldBe "result"
        sw.count shouldBe 1
        sw.entriesNs.size shouldBe 1
        (sw.totalNs >= 0) shouldBe true
    }

    "StopWatch.Impl invoke called multiple times accumulates entries" {
        val sw = QueryProfiler.StopWatch.Impl()

        sw { 1 }
        sw { 2 }
        sw { 3 }

        sw.count shouldBe 3
        sw.entriesNs.size shouldBe 3
    }

    "StopWatch.Impl async records timing and returns result" {
        val sw = QueryProfiler.StopWatch.Impl()

        val result = sw.async { "async-result" }

        result shouldBe "async-result"
        sw.count shouldBe 1
        (sw.totalNs >= 0) shouldBe true
    }

    "StopWatch.Impl entriesNs is a snapshot that later timings do not change" {
        val sw = QueryProfiler.StopWatch.Impl()
        sw { 1 }

        val snapshot = sw.entriesNs
        sw { 2 }

        snapshot.size shouldBe 1
        sw.entriesNs.size shouldBe 2
    }

    "StopWatch.Impl can be read while another thread records, e.g. a deferred hook while insights collects" {
        val sw = QueryProfiler.StopWatch.Impl()
        val writes = 200_000
        val done = AtomicBoolean(false)
        val failure = AtomicReference<Throwable?>(null)

        val writer = thread(name = "stopwatch-writer") {
            try {
                repeat(writes) { sw { } }
            } finally {
                done.set(true)
            }
        }

        val reader = thread(name = "stopwatch-reader") {
            try {
                var sink = 0L
                while (!done.get()) {
                    sink += sw.totalNs + sw.count + sw.entriesNs.sum()
                }
                println("stopwatch-reader done, $sink")
            } catch (e: Throwable) {
                failure.set(e)
            }
        }

        // Bounded: a hang fails the test instead of the build (incident 2026-11-14)
        writer.join(60_000)
        reader.join(60_000)

        writer.isAlive shouldBe false
        reader.isAlive shouldBe false
        failure.get() shouldBe null
        sw.count shouldBe writes
    }

    // Entry.Null //////////////////////////////////////////////////////////////////////////////////

    "Entry.Null has null properties and setting them is a no-op" {
        val entry = QueryProfiler.Entry.Null

        entry.query shouldBe null
        entry.vars shouldBe null
        entry.count shouldBe null
        entry.totalCount shouldBe null
        entry.queryExplained shouldBe null

        // Setting should be a no-op
        entry.query = "SELECT 1"
        entry.vars = mapOf("x" to 1)
        entry.count = 10
        entry.totalCount = 100
        entry.queryExplained = "explained"

        entry.query shouldBe null
        entry.vars shouldBe null
        entry.count shouldBe null
        entry.totalCount shouldBe null
        entry.queryExplained shouldBe null
    }

    "Entry.Null stopwatches are StopWatch.Null" {
        val entry = QueryProfiler.Entry.Null

        entry.measureQuery shouldBe QueryProfiler.StopWatch.Null
        entry.measureIterator shouldBe QueryProfiler.StopWatch.Null
        entry.measureSerializer shouldBe QueryProfiler.StopWatch.Null
        entry.measureDeserializer shouldBe QueryProfiler.StopWatch.Null
        entry.measureExplain shouldBe QueryProfiler.StopWatch.Null
    }

    "Entry.Null totalNs is 0" {
        QueryProfiler.Entry.Null.totalNs shouldBe 0
    }

    // Entry.Impl //////////////////////////////////////////////////////////////////////////////////

    "Entry.Impl stores connection, queryLanguage, and query" {
        val entry = QueryProfiler.Entry.Impl(
            connection = "mydb",
            queryLanguage = "AQL",
            query = "FOR doc IN col RETURN doc",
        )

        entry.connection shouldBe "mydb"
        entry.queryLanguage shouldBe "AQL"
        entry.query shouldBe "FOR doc IN col RETURN doc"
    }

    "Entry.Impl mutable properties can be set" {
        val entry = QueryProfiler.Entry.Impl(connection = "db", queryLanguage = "AQL")

        entry.vars = mapOf("x" to 1)
        entry.count = 5
        entry.totalCount = 50
        entry.queryExplained = "plan"

        entry.vars shouldBe mapOf("x" to 1)
        entry.count shouldBe 5
        entry.totalCount shouldBe 50
        entry.queryExplained shouldBe "plan"
    }

    "Entry.Impl stopwatches are StopWatch.Impl instances" {
        val entry = QueryProfiler.Entry.Impl(connection = "db", queryLanguage = "AQL")

        entry.measureQuery.shouldBeInstanceOf<QueryProfiler.StopWatch.Impl>()
        entry.measureIterator.shouldBeInstanceOf<QueryProfiler.StopWatch.Impl>()
        entry.measureSerializer.shouldBeInstanceOf<QueryProfiler.StopWatch.Impl>()
        entry.measureDeserializer.shouldBeInstanceOf<QueryProfiler.StopWatch.Impl>()
        entry.measureExplain.shouldBeInstanceOf<QueryProfiler.StopWatch.Impl>()
    }

    // The total: the work done in sequence, each part once, explain apart (ULTRA-00375) ////////////

    "StopWatch.Impl reads the clock it is given" {
        val sw = QueryProfiler.StopWatch.Impl(nanoTime = ticking(stepNs = 7))

        sw { }
        sw.async { }

        sw.entriesNs shouldBe listOf(7L, 7L)
    }

    "Entry.Impl totalNs adds query, iterator, serializer and deserializer, each once, and leaves explain out" {
        // One distinct power of two per watch, in the order measured below: any part swapped or left out shows
        val durations = listOf(1L, 2L, 4L, 8L, 16L).iterator()
        var now = 0L
        var started = false
        val clock: () -> Long = {
            if (started) now += durations.next()
            started = !started
            now
        }

        val entry = QueryProfiler.Entry.Impl(connection = "db", queryLanguage = "AQL", query = null, nanoTime = clock)

        entry.measureSerializer { }
        entry.measureQuery { }
        entry.measureIterator { }
        entry.measureDeserializer { }
        entry.measureExplain { }

        entry.measureSerializer.totalNs shouldBe 1
        entry.measureQuery.totalNs shouldBe 2
        entry.measureIterator.totalNs shouldBe 4
        entry.measureDeserializer.totalNs shouldBe 8
        entry.measureExplain.totalNs shouldBe 16
        entry.totalNs shouldBe 15
    }

    "DefaultQueryProfiler hands its clock to the entries it makes" {
        val profiler = DefaultQueryProfiler(explainQueries = false, nanoTime = ticking(stepNs = 3))

        profiler.profile("conn", "AQL", "q") { entry -> entry.measureQuery { } }

        profiler.entries.single().measureQuery.entriesNs shouldBe listOf(3L)
    }

    // NullQueryProfiler ///////////////////////////////////////////////////////////////////////////

    "NullQueryProfiler has explainQueries=false and empty entries" {
        NullQueryProfiler.explainQueries shouldBe false
        NullQueryProfiler.entries.shouldBeEmpty()
    }

    "NullQueryProfiler profile passes Entry.Null to block and returns result" {
        val result = NullQueryProfiler.profile("conn", "AQL", "query") { entry ->
            entry shouldBe QueryProfiler.Entry.Null
            "done"
        }

        result shouldBe "done"
    }

    // DefaultQueryProfiler ////////////////////////////////////////////////////////////////////////

    "DefaultQueryProfiler publishes its entries through a volatile field, for readers on other threads" {
        val field = DefaultQueryProfiler::class.java.getDeclaredField("entries")

        Modifier.isVolatile(field.modifiers) shouldBe true
    }

    "DefaultQueryProfiler starts with empty entries" {
        val profiler = DefaultQueryProfiler(explainQueries = false)

        profiler.entries.shouldBeEmpty()
    }

    "DefaultQueryProfiler profile creates an Entry.Impl and adds it to entries" {
        val profiler = DefaultQueryProfiler(explainQueries = true)

        val result = profiler.profile("conn", "AQL", "FOR x IN col RETURN x") { entry ->
            entry.shouldBeInstanceOf<QueryProfiler.Entry.Impl>()
            entry.query shouldBe "FOR x IN col RETURN x"
            "result-value"
        }

        result shouldBe "result-value"
        profiler.entries.size shouldBe 1
        profiler.explainQueries shouldBe true
    }

    "DefaultQueryProfiler profile accumulates entries across multiple calls" {
        val profiler = DefaultQueryProfiler(explainQueries = false)

        profiler.profile("conn1", "AQL", "q1") { "r1" }
        profiler.profile("conn2", "AQL", "q2") { "r2" }
        profiler.profile("conn3", "AQL", "q3") { "r3" }

        profiler.entries.size shouldBe 3
    }

    // ValuesWithheldQueryProfiler (ULTRA-00171) ////////////////////////////////////////////////////

    "a withholding profiler records into its inner one, marked, without values or a plan, and never explains" {
        val inner = DefaultQueryProfiler(explainQueries = true)
        val profiler = inner.withholdingValues()

        profiler.explainQueries shouldBe false

        val result = profiler.profile("conn", "aql", "FOR d IN c FILTER d.t == @v1") { entry ->
            entry.vars = mapOf("v1" to "secret")
            entry.queryExplained = "secret"
            "done"
        }

        result shouldBe "done"
        profiler.entries shouldBe inner.entries

        val entry = inner.entries.single().shouldBeInstanceOf<QueryProfiler.Entry.Impl>()

        entry.valuesWithheld shouldBe true
        entry.vars shouldBe mapOf("v1" to null)
        entry.queryExplained shouldBe null
        entry.query shouldBe "FOR d IN c FILTER d.t == @v1"
    }

    "the inner profiler's own queries keep their values; wrapping twice is wrapping once" {
        val inner = DefaultQueryProfiler(explainQueries = false)

        inner.profile("conn", "aql", "q") { it.vars = mapOf("v1" to "kept") }

        inner.entries.single().vars shouldBe mapOf("v1" to "kept")
        inner.entries.single().valuesWithheld shouldBe false
        val withheld = inner.withholdingValues()

        withheld.withholdingValues() shouldBeSameInstanceAs withheld
    }
})

/** A clock that moves [stepNs] on every read: a block with nothing measured inside it takes exactly one step. */
private fun ticking(stepNs: Long): () -> Long {
    val now = AtomicLong(0)

    return { now.getAndAdd(stepNs) }
}
