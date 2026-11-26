package io.peekandpoke.monko

import com.mongodb.client.model.Filters
import com.mongodb.kotlin.client.coroutine.MongoClient
import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.peekandpoke.monko.lang.MongoPropertyPath
import io.peekandpoke.monko.lang.dsl.and
import io.peekandpoke.monko.lang.dsl.gt
import io.peekandpoke.monko.lang.dsl.gte
import io.peekandpoke.monko.lang.dsl.lte
import io.peekandpoke.monko.lang.dsl.or
import io.peekandpoke.monko.lang.dsl.toFieldPath
import io.peekandpoke.ultra.datetime.MpClosedLocalDateRange
import io.peekandpoke.ultra.datetime.MpInstant
import io.peekandpoke.ultra.datetime.MpInstantRange
import io.peekandpoke.ultra.datetime.MpLocalDate
import io.peekandpoke.ultra.datetime.MpTimezone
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
 *
 * A closed date range includes its `to`, stored as the `ts` of that day's start in UTC, so the end compares with gte:
 * `and(or(Filters.eq(from, null), from.ts lte d), or(Filters.eq(to, null), to.ts gte d))`, `d` the day's `ts`.
 */
class MonkoOpenRangeQuerySpec : FreeSpec() {

    data class Booking(val label: String, val period: MpInstantRange.Partial, val days: MpClosedLocalDateRange.Partial)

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

    private fun day(n: Int): MpLocalDate = MpLocalDate.of(2024, 1, 1).plusDays(n)

    // the same shapes as closed date ranges; 6 to 6 is one day there
    private val documents = listOf(
        Booking("forever", MpInstantRange.forever, MpClosedLocalDateRange.forever),
        Booking("beginningAt(4)", MpInstantRange.beginningAt(hour(4)), MpClosedLocalDateRange.beginningAt(day(4))),
        Booking("endingAt(8)", MpInstantRange.endingAt(hour(8)), MpClosedLocalDateRange.endingAt(day(8))),
        Booking(
            "4 to 8",
            MpInstantRange(hour(4), hour(8)).asPartialRange(),
            MpClosedLocalDateRange(day(4), day(8)).asPartialRange(),
        ),
        Booking(
            "8 to 4, reversed",
            MpInstantRange.Partial(hour(8), hour(4)),
            MpClosedLocalDateRange.Partial(day(8), day(4)),
        ),
        Booking("6 to 6", MpInstantRange.Partial(hour(6), hour(6)), MpClosedLocalDateRange.Partial(day(6), day(6))),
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

    private suspend fun BookingsRepo.containingDay(d: MpLocalDate): List<String> {
        val millis = d.atStartOfDay(MpTimezone.UTC).toEpochMillis()

        return find { r ->
            val days = MongoPropertyPath.start(r)
                .append<MpClosedLocalDateRange.Partial, MpClosedLocalDateRange.Partial>("days")
            val from = days.property<MpLocalDate>("from")
            val to = days.property<MpLocalDate>("to")

            filter(
                and(
                    or(Filters.eq(from.toFieldPath(), null), from.property<Long>("ts") lte millis),
                    or(Filters.eq(to.toFieldPath(), null), to.property<Long>("ts") gte millis),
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

        listOf(2, 4, 6, 8, 10).forEach { n ->
            "the closed date query for day $n finds exactly the ranges whose Partial contains the day" {
                val repo = seeded()

                val expected = documents.filter { it.days.contains(day(n)) }.map { it.label }

                repo.containingDay(day(n)) shouldContainExactlyInAnyOrder expected
            }
        }

        "the closed date query includes the last day: day 8 is in 4 to 8 and in endingAt(8); 6 to 6 holds day 6" {
            val repo = seeded()

            repo.containingDay(day(8)) shouldContainExactlyInAnyOrder
                    listOf("forever", "beginningAt(4)", "endingAt(8)", "4 to 8")
            repo.containingDay(day(6)) shouldContainExactlyInAnyOrder
                    listOf("forever", "beginningAt(4)", "endingAt(8)", "4 to 8", "6 to 6")
            repo.containingDay(day(9)) shouldContainExactlyInAnyOrder listOf("forever", "beginningAt(4)")
        }

        "the expected answers, written out" {
            val repo = seeded()

            repo.containing(hour(2)) shouldContainExactlyInAnyOrder listOf("forever", "endingAt(8)")
            repo.containing(hour(4)) shouldContainExactlyInAnyOrder
                    listOf("forever", "beginningAt(4)", "endingAt(8)", "4 to 8")
            // the empty Partial(6, 6) contains nothing, not even 6
            repo.containing(hour(6)) shouldContainExactlyInAnyOrder
                    listOf("forever", "beginningAt(4)", "endingAt(8)", "4 to 8")
            repo.containing(hour(8)) shouldContainExactlyInAnyOrder listOf("forever", "beginningAt(4)")
            repo.containing(hour(10)) shouldContainExactlyInAnyOrder listOf("forever", "beginningAt(4)")
        }
    }
}
