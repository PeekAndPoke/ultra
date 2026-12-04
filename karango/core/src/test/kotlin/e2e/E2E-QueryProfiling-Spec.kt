package io.peekandpoke.karango.e2e

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.longs.shouldBeGreaterThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.peekandpoke.karango.KarangoCursor
import io.peekandpoke.karango.aql.FOR
import io.peekandpoke.karango.aql.LET
import io.peekandpoke.karango.aql.RETURN
import io.peekandpoke.karango.vault.AqlTypedQuery
import io.peekandpoke.ultra.reflection.kType
import io.peekandpoke.ultra.vault.profiling.QueryProfiler

/**
 * What the profiler records for a Karango query (ULTRA-00375): the work done in sequence for the caller, each part
 * once; the EXPLAIN, which runs beside the query, is recorded apart and not added. Timed by a fake clock.
 */
@Suppress("ClassName")
class `E2E-QueryProfiling-Spec` : StringSpec() {

    /** One clock step: a measured block with nothing measured inside it takes exactly this long. */
    private val step = 1_000_000L

    /** Three results, so three deserializations; one bind variable, so one serialization. */
    private val query = AqlTypedQuery.of(
        type = kType<Long>(),
        query = "FOR x IN @numbers RETURN x",
        vars = mapOf("numbers" to listOf(1L, 2L, 3L)),
    )

    /** Runs [query] with a fresh profiler and reads the cursor to the end. */
    private suspend fun profiled(explain: Boolean): Pair<QueryProfiler.Entry, KarangoCursor<Long>> {
        val profiler = TickingQueryProfiler(explainQueries = explain, stepNs = step)
        val cursor = karangoDriver.withProfiler(profiler).query(query)

        cursor.toList() shouldBe listOf(1L, 2L, 3L)

        return profiler.entries.single() to cursor
    }

    /** The sequential work: everything but the explain. */
    private val QueryProfiler.Entry.sequentialNs: Long
        get() = measureQuery.totalNs + measureIterator.totalNs + measureSerializer.totalNs + measureDeserializer.totalNs

    init {
        "the query and each deserialization are measured once, nothing measured inside another" {
            val (entry, _) = profiled(explain = false)

            entry.measureQuery.entriesNs shouldBe listOf(step)
            entry.measureDeserializer.entriesNs shouldBe listOf(step, step, step)
        }

        "the serialization of the bind variables is measured, and counted in the total" {
            val (entry, _) = profiled(explain = false)

            entry.measureSerializer.entriesNs shouldBe listOf(step)
            entry.totalNs shouldBe 5 * step
        }

        "each fetch of a later batch is measured once, as the iterator, and counted in the total" {
            val profiler = TickingQueryProfiler(explainQueries = false, stepNs = step)

            val cursor = karangoDriver.withProfiler(profiler).query {
                queryOptions { it.batchSize(2) }

                val numbers = LET("numbers", listOf(1L, 2L, 3L, 4L, 5L))

                FOR(numbers) { RETURN(it) }
            }

            cursor.toList() shouldBe listOf(1L, 2L, 3L, 4L, 5L)

            val entry = profiler.entries.single()

            withClue("five results in batches of two: two more fetches after the query's first batch") {
                entry.measureIterator.entriesNs shouldBe listOf(step, step)
            }
            entry.measureQuery.entriesNs shouldBe listOf(step)
            entry.measureDeserializer.entriesNs shouldBe List(5) { step }
            entry.totalNs shouldBe (1 + 1 + 2 + 5) * step
        }

        "the EXPLAIN is recorded apart and not added to the total" {
            val (entry, _) = profiled(explain = true)

            entry.queryExplained.shouldNotBeNull()
            entry.measureExplain.count shouldBe 1
            entry.measureExplain.totalNs shouldBeGreaterThan 0

            withClue("the explain ran beside the query: adding it would count that time twice") {
                entry.totalNs shouldBe entry.sequentialNs
            }
        }

        "Cursor.timeMs is the entry's total in milliseconds, the explain left out" {
            val (entry, cursor) = profiled(explain = true)

            entry.measureExplain.count shouldBe 1
            cursor.timeMs shouldBe entry.sequentialNs / 1_000_000.0
        }
    }
}
