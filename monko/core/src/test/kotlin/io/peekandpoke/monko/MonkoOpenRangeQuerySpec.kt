package io.peekandpoke.monko

import com.mongodb.client.model.Filters
import com.mongodb.kotlin.client.coroutine.MongoClient
import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.peekandpoke.monko.lang.MongoPropertyPath
import io.peekandpoke.monko.lang.dsl.and
import io.peekandpoke.monko.lang.dsl.gt
import io.peekandpoke.monko.lang.dsl.lte
import io.peekandpoke.monko.lang.dsl.or
import io.peekandpoke.monko.lang.dsl.toFieldPath
import io.peekandpoke.ultra.datetime.MpInstant
import io.peekandpoke.ultra.datetime.MpInstantRange
import io.peekandpoke.ultra.reflection.kType
import io.peekandpoke.ultra.vault.Database
import io.peekandpoke.ultra.vault.New
import io.peekandpoke.ultra.vault.NullEntityCache
import io.peekandpoke.ultra.vault.Repository
import io.peekandpoke.ultra.vault.VaultHookScope
import io.peekandpoke.ultra.vault.value
import kotlin.time.Duration.Companion.hours

/**
 * ULTRA-00343: the documented query "the open range contains t" against a real MongoDB. An open end is stored as null
 * (slumber writes `to: null`), and `$lte` / `$gt` never match null, so each end needs its null case:
 *
 * `and(or(Filters.eq(from, null), from.ts lte t), or(Filters.eq(to, null), to.ts gt t))`
 *
 * For every probe the database returns exactly the documents whose `period.contains(t)` is true. Needs MongoDB.
 */
class MonkoOpenRangeQuerySpec : FreeSpec() {

    data class Booking(val label: String, val period: MpInstantRange.Partial)

    class BookingsRepo(driver: MonkoDriver) :
        MonkoRepository<Booking>(
            name = "monko_open_range_query_spec",
            storedType = kType(),
            driver = driver,
            hooks = Repository.Hooks.empty(),
        )

    private val config = MongoDbConfig.forUnitTests

    private val base = MpInstant.parse("2024-01-01T00:00:00Z")

    private fun hour(n: Int): MpInstant = base.plus(n.hours)

    private val documents = listOf(
        Booking(label = "forever", period = MpInstantRange.forever),
        Booking(label = "beginningAt(4)", period = MpInstantRange.beginningAt(hour(4))),
        Booking(label = "endingAt(8)", period = MpInstantRange.endingAt(hour(8))),
        Booking(label = "4 to 8", period = MpInstantRange(hour(4), hour(8)).asPartialRange()),
        Booking(label = "8 to 4, reversed", period = MpInstantRange.Partial(hour(8), hour(4))),
        Booking(label = "6 to 6, empty", period = MpInstantRange.Partial(hour(6), hour(6))),
    )

    private fun createRepo(): BookingsRepo {
        val client: MongoClient = config.toMongoClient()

        val driver = MonkoDriver(
            lazyCodec = lazy {
                MonkoCodec(
                    config = getMonkoDefaultSlumberConfig(),
                    database = Database.withNoRepos,
                    entityCache = NullEntityCache,
                )
            },
            lazyClient = lazy { client },
            lazyDatabase = lazy { client.getDatabase(config.database) },
            hookScope = VaultHookScope.Inline(),
        )

        return BookingsRepo(driver = driver)
    }

    private suspend fun seeded(): BookingsRepo = createRepo().apply {
        removeAll()
        documents.forEach { insert(New(_key = it.label, value = it)) }
    }

    private suspend fun BookingsRepo.containing(t: MpInstant): List<String> {
        val millis = t.toEpochMillis()

        return find { r ->
            val period = MongoPropertyPath.start(r).append<MpInstantRange.Partial, MpInstantRange.Partial>("period")
            val from = period.property<MpInstant>("from")
            val to = period.property<MpInstant>("to")

            filter(
                and(
                    or(Filters.eq(from.toFieldPath(), null), from.property<Long>("ts") lte millis),
                    or(Filters.eq(to.toFieldPath(), null), to.property<Long>("ts") gt millis),
                )
            )
        }.toList().map { it.value.label }
    }

    init {
        "the stored documents read back with their null ends" {
            val repo = seeded()

            repo.findAll().toList().map { it.value }.toSet() shouldBe documents.toSet()
        }

        listOf(2, 4, 6, 8, 10).forEach { n ->
            "the query for t = hour $n finds exactly the ranges whose Partial contains t" {
                val repo = seeded()

                val expected = documents.filter { it.period.contains(hour(n)) }.map { it.label }

                repo.containing(hour(n)) shouldContainExactlyInAnyOrder expected
            }
        }

        "the expected answers, written out" {
            val repo = seeded()

            repo.containing(hour(2)) shouldContainExactlyInAnyOrder listOf("forever", "endingAt(8)")
            repo.containing(hour(4)) shouldContainExactlyInAnyOrder
                    listOf("forever", "beginningAt(4)", "endingAt(8)", "4 to 8")
            repo.containing(hour(8)) shouldContainExactlyInAnyOrder listOf("forever", "beginningAt(4)")
            repo.containing(hour(10)) shouldContainExactlyInAnyOrder listOf("forever", "beginningAt(4)")
        }
    }
}
