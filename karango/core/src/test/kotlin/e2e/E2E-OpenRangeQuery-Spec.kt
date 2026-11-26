package io.peekandpoke.karango.e2e

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.peekandpoke.karango.aql.AND
import io.peekandpoke.karango.aql.FOR
import io.peekandpoke.karango.aql.GT
import io.peekandpoke.karango.aql.IS_NULL
import io.peekandpoke.karango.aql.LTE
import io.peekandpoke.karango.aql.OR
import io.peekandpoke.karango.aql.RETURN
import io.peekandpoke.karango.testdomain.TestOpenRange
import io.peekandpoke.karango.testdomain.period
import io.peekandpoke.karango.testdomain.testOpenRanges
import io.peekandpoke.ultra.datetime.MpInstant
import io.peekandpoke.ultra.datetime.MpInstantRange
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
 */
@Suppress("ClassName")
class `E2E-OpenRangeQuery-Spec` : StringSpec({

    val base = MpInstant.parse("2024-01-01T00:00:00Z")

    fun hour(n: Int): MpInstant = base.plus(n.hours)

    val documents = listOf(
        TestOpenRange(label = "forever", period = MpInstantRange.forever),
        TestOpenRange(label = "beginningAt(4)", period = MpInstantRange.beginningAt(hour(4))),
        TestOpenRange(label = "endingAt(8)", period = MpInstantRange.endingAt(hour(8))),
        TestOpenRange(label = "4 to 8", period = MpInstantRange(hour(4), hour(8)).asPartialRange()),
        TestOpenRange(label = "8 to 4, reversed", period = MpInstantRange.Partial(hour(8), hour(4))),
        TestOpenRange(label = "6 to 6, empty", period = MpInstantRange.Partial(hour(6), hour(6))),
    )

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

    "the expected answers, written out" {
        val repo = database.testOpenRanges.apply { removeAll() }
        documents.forEach { repo.insert(it) }

        contains(hour(2)) shouldContainExactlyInAnyOrder listOf("forever", "endingAt(8)")
        contains(hour(4)) shouldContainExactlyInAnyOrder listOf("forever", "beginningAt(4)", "endingAt(8)", "4 to 8")
        contains(hour(8)) shouldContainExactlyInAnyOrder listOf("forever", "beginningAt(4)")
        contains(hour(10)) shouldContainExactlyInAnyOrder listOf("forever", "beginningAt(4)")
    }
})
