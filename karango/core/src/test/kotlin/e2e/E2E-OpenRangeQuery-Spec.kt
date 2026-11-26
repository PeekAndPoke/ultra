package io.peekandpoke.karango.e2e

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.peekandpoke.karango.aql.AND
import io.peekandpoke.karango.aql.FOR
import io.peekandpoke.karango.aql.GT
import io.peekandpoke.karango.aql.GTE
import io.peekandpoke.karango.aql.IS_NULL
import io.peekandpoke.karango.aql.LTE
import io.peekandpoke.karango.aql.OR
import io.peekandpoke.karango.aql.RETURN
import io.peekandpoke.karango.testdomain.TestOpenRange
import io.peekandpoke.karango.testdomain.days
import io.peekandpoke.karango.testdomain.period
import io.peekandpoke.karango.testdomain.testOpenRanges
import io.peekandpoke.ultra.datetime.MpClosedLocalDateRange
import io.peekandpoke.ultra.datetime.MpInstant
import io.peekandpoke.ultra.datetime.MpInstantRange
import io.peekandpoke.ultra.datetime.MpLocalDate
import io.peekandpoke.ultra.datetime.MpTimezone
import io.peekandpoke.ultra.datetime.from
import io.peekandpoke.ultra.datetime.to
import io.peekandpoke.ultra.datetime.ts
import io.peekandpoke.ultra.vault.value
import kotlin.time.Duration.Companion.hours

/**
 * ULTRA-00343: the documented query "the open range contains t" against ArangoDB. An open end is stored as null
 * (slumber writes `to: null`), so each end needs its null case:
 *
 * `(IS_NULL(r.period.from) OR r.period.from.ts <= t) AND (IS_NULL(r.period.to) OR r.period.to.ts > t)`
 *
 * For every probe the database returns exactly the documents whose `period.contains(t)` is true.
 *
 * A closed date range includes its `to`, stored as the `ts` of that day's start in UTC, so the end compares with GTE:
 * `(IS_NULL(r.days.from) OR r.days.from.ts <= d) AND (IS_NULL(r.days.to) OR r.days.to.ts >= d)`, `d` the day's `ts`.
 */
@Suppress("ClassName")
class `E2E-OpenRangeQuery-Spec` : StringSpec({

    val base = MpInstant.parse("2024-01-01T00:00:00Z")

    fun hour(n: Int): MpInstant = base.plus(n.hours)

    fun day(n: Int): MpLocalDate = MpLocalDate.of(2024, 1, 1).plusDays(n)

    // the same shapes as closed date ranges; 6 to 6 is one day there
    val documents = listOf(
        TestOpenRange("forever", MpInstantRange.forever, MpClosedLocalDateRange.forever),
        TestOpenRange(
            "beginningAt(4)",
            MpInstantRange.beginningAt(hour(4)),
            MpClosedLocalDateRange.beginningAt(day(4)),
        ),
        TestOpenRange("endingAt(8)", MpInstantRange.endingAt(hour(8)), MpClosedLocalDateRange.endingAt(day(8))),
        TestOpenRange(
            "4 to 8",
            MpInstantRange(hour(4), hour(8)).asPartialRange(),
            MpClosedLocalDateRange(day(4), day(8)).asPartialRange(),
        ),
        TestOpenRange(
            "8 to 4, reversed",
            MpInstantRange.Partial(hour(8), hour(4)),
            MpClosedLocalDateRange.Partial(day(8), day(4)),
        ),
        TestOpenRange(
            "6 to 6",
            MpInstantRange.Partial(hour(6), hour(6)),
            MpClosedLocalDateRange.Partial(day(6), day(6)),
        ),
    )

    suspend fun containsDay(d: MpLocalDate): List<String> {
        val millis = d.atStartOfDay(MpTimezone.UTC).toEpochMillis()

        return database.testOpenRanges.findList {
            FOR(database.testOpenRanges) { r ->
                FILTER(
                    (IS_NULL(r.days.from) OR (r.days.from.ts LTE millis)) AND
                            (IS_NULL(r.days.to) OR (r.days.to.ts GTE millis))
                )
                RETURN(r)
            }
        }.map { it.value.label }
    }

    suspend fun contains(t: MpInstant): List<String> {
        val millis = t.toEpochMillis()

        return database.testOpenRanges.findList {
            FOR(database.testOpenRanges) { r ->
                FILTER(
                    (IS_NULL(r.period.from) OR (r.period.from.ts LTE millis)) AND
                            (IS_NULL(r.period.to) OR (r.period.to.ts GT millis))
                )
                RETURN(r)
            }
        }.map { it.value.label }
    }

    "the stored documents read back with their null ends" {
        val repo = database.testOpenRanges.apply { removeAll() }
        documents.forEach { repo.insert(it) }

        repo.findAll().toList().map { it.value }.toSet() shouldBe documents.toSet()
    }

    listOf(2, 4, 6, 8, 10).forEach { n ->
        "the query for t = hour $n finds exactly the ranges whose Partial contains t" {
            val repo = database.testOpenRanges.apply { removeAll() }
            documents.forEach { repo.insert(it) }

            val expected = documents.filter { it.period.contains(hour(n)) }.map { it.label }

            contains(hour(n)) shouldContainExactlyInAnyOrder expected
        }
    }

    listOf(2, 4, 6, 8, 10).forEach { n ->
        "the closed date query for day $n finds exactly the ranges whose Partial contains the day" {
            val repo = database.testOpenRanges.apply { removeAll() }
            documents.forEach { repo.insert(it) }

            val expected = documents.filter { it.days.contains(day(n)) }.map { it.label }

            containsDay(day(n)) shouldContainExactlyInAnyOrder expected
        }
    }

    "the closed date query includes the last day: day 8 is in 4 to 8 and in endingAt(8); 6 to 6 holds day 6" {
        val repo = database.testOpenRanges.apply { removeAll() }
        documents.forEach { repo.insert(it) }

        containsDay(day(8)) shouldContainExactlyInAnyOrder listOf("forever", "beginningAt(4)", "endingAt(8)", "4 to 8")
        containsDay(day(6)) shouldContainExactlyInAnyOrder
                listOf("forever", "beginningAt(4)", "endingAt(8)", "4 to 8", "6 to 6")
        containsDay(day(9)) shouldContainExactlyInAnyOrder listOf("forever", "beginningAt(4)")
    }

    "the expected answers, written out" {
        val repo = database.testOpenRanges.apply { removeAll() }
        documents.forEach { repo.insert(it) }

        contains(hour(2)) shouldContainExactlyInAnyOrder listOf("forever", "endingAt(8)")
        contains(hour(4)) shouldContainExactlyInAnyOrder listOf("forever", "beginningAt(4)", "endingAt(8)", "4 to 8")
        // the empty Partial(6, 6) contains nothing, not even 6
        contains(hour(6)) shouldContainExactlyInAnyOrder listOf("forever", "beginningAt(4)", "endingAt(8)", "4 to 8")
        contains(hour(8)) shouldContainExactlyInAnyOrder listOf("forever", "beginningAt(4)")
        contains(hour(10)) shouldContainExactlyInAnyOrder listOf("forever", "beginningAt(4)")
    }
})
