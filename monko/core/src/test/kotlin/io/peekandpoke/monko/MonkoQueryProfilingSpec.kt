package io.peekandpoke.monko

import com.mongodb.client.model.Filters
import com.mongodb.kotlin.client.coroutine.MongoClient
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.peekandpoke.ultra.reflection.kType
import io.peekandpoke.ultra.vault.Database
import io.peekandpoke.ultra.vault.NullEntityCache
import io.peekandpoke.ultra.vault.Stored
import io.peekandpoke.ultra.vault.profiling.DefaultQueryProfiler
import io.peekandpoke.ultra.vault.profiling.QueryProfiler

/**
 * What the profiler records for a Monko find (ULTRA-00375): the work done in sequence for the caller, each part once.
 * The fetch and the deserialization are measured apart, the count of a filtered find as a second query, and the
 * EXPLAIN is recorded apart and not added. Timed by a fake clock. Needs MongoDB.
 */
class MonkoQueryProfilingSpec : StringSpec() {

    data class Item(val name: String)

    class ItemsRepo(driver: MonkoDriver) : MonkoRepository<Item>(
        name = "monko_query_profiling_spec",
        storedType = kType(),
        driver = driver,
    )

    /** One clock step: a measured block with nothing measured inside it takes exactly this long. */
    private val step = 1_000_000L

    private val config = MongoDbConfig.forUnitTests

    private val client: MongoClient by lazy { config.toMongoClient() }

    private fun repo(profiler: QueryProfiler): ItemsRepo = ItemsRepo(
        MonkoDriver(
            lazyCodec = lazy {
                MonkoCodec(
                    config = getMonkoDefaultSlumberConfig(),
                    database = Database.withNoRepos,
                    entityCache = NullEntityCache,
                )
            },
            lazyClient = lazy { client },
            lazyDatabase = lazy { client.getDatabase(config.database) },
            lazyProfiler = lazy { profiler },
        )
    )

    /** Runs [find] with a fresh profiler on the three seeded items. */
    private suspend fun profiled(
        explain: Boolean,
        find: suspend ItemsRepo.() -> MonkoCursor<Stored<Item>>,
    ): Pair<QueryProfiler.Entry, MonkoCursor<Stored<Item>>> {
        val profiler = TickingQueryProfiler(explainQueries = explain, stepNs = step)
        val cursor = repo(profiler).find()

        cursor.toList().map { it().name }.sorted() shouldBe listOf("a", "b", "c")

        return profiler.entries.single() to cursor
    }

    /**
     * The waits for documents not yet arrived, one step each. How many there are is up to the database and the
     * threads: three small documents usually come in one batch, so mostly none.
     */
    private val QueryProfiler.Entry.waits: Int
        get() = measureIterator.count.also { measureIterator.entriesNs.forEach { it shouldBe step } }

    /** The sequential work: everything but the explain. */
    private val QueryProfiler.Entry.sequentialNs: Long
        get() = measureQuery.totalNs + measureIterator.totalNs + measureSerializer.totalNs + measureDeserializer.totalNs

    init {
        "Setup: three items" {
            repo(DefaultQueryProfiler(explainQueries = false)).apply {
                removeAll()
                listOf("a", "b", "c").forEach { insert(Item(it)) }
            }
        }

        "the query and each deserialization are measured once, nothing measured inside another" {
            val (entry, _) = profiled(explain = false) { findAll() }

            withClue("the deserialization ran inside the query's timing, so the total counted it twice") {
                entry.measureQuery.entriesNs shouldBe listOf(step)
            }
            entry.measureDeserializer.entriesNs shouldBe listOf(step, step, step)
            entry.totalNs shouldBe (4 + entry.waits) * step
        }

        "the count of a filtered find is measured as a second query" {
            val (entry, cursor) = profiled(explain = false) { find { filter(Filters.exists("name")) } }

            cursor.fullCount shouldBe 3L
            entry.measureQuery.entriesNs shouldBe listOf(step, step)
            entry.totalNs shouldBe (5 + entry.waits) * step
        }

        "the EXPLAIN is recorded apart and not added to the total" {
            val (entry, _) = profiled(explain = true) { findAll() }

            entry.queryExplained.shouldNotBeNull()
            entry.measureExplain.entriesNs shouldBe listOf(step)
            entry.totalNs shouldBe entry.sequentialNs
        }

        "Cursor.timeMs is the entry's total in milliseconds, the explain left out" {
            val (entry, cursor) = profiled(explain = true) { findAll() }

            entry.measureExplain.count shouldBe 1
            cursor.timeMs shouldBe entry.sequentialNs / 1_000_000.0
            cursor.timeMs shouldBe (4 + entry.waits).toDouble()
        }
    }
}
