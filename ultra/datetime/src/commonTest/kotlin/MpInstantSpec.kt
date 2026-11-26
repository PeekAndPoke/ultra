package io.peekandpoke.ultra.datetime

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.comparables.shouldBeEqualComparingTo
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.Month
import kotlinx.datetime.TimeZone
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

class MpInstantSpec : StringSpec({

    "Construction" {

        MpInstant.fromEpochMillis(TestConstants.tsUTC_20220405_000000) shouldBe
                MpInstant.parse("2022-04-05T00:00:00.000Z")

        MpInstant.fromEpochSeconds(TestConstants.tsUTC_20220405_000000 / 1_000) shouldBe
                MpInstant.parse("2022-04-05T00:00:00.000Z")

        MpInstant.fromEpochMillis(253_402_300_800_000) shouldBe MpInstant.parse("+10000-01-01T00:00:00.000Z")

        MpInstant.fromEpochMillis(-377_736_739_200_000) shouldBe MpInstant.parse("-10000-01-01T00:00:00.000Z")

        MpInstant.fromEpochSeconds(253_402_300_800, 0) shouldBe
                MpInstant.parse("+10000-01-01T00:00:00.000Z")

        MpInstant.parse("2022-04-05T12:00:00Z").toEpochSeconds() shouldBe 1649160000L
    }

    "parse" {
        withClue("a valid iso string must work") {
            MpInstant.parse("2022-04-05T12:00:00Z").toEpochSeconds() shouldBe 1649160000L
        }

        withClue("an invalid iso string should throw") {
            shouldThrow<Throwable> {
                MpInstant.parse("INVALID")
            }
        }
    }

    "tryParse" {
        withClue("a valid iso string must work") {
            MpInstant.tryParse("2022-04-05T12:00:00Z")?.toEpochSeconds() shouldBe 1649160000L
        }

        withClue("an invalid iso string must return null") {
            MpInstant.tryParse("INVALID") shouldBe null
        }
    }

    "Epoch" {
        MpInstant.Epoch shouldBe MpInstant.parse("1970-01-01T00:00:00.000")
    }

    "five-digit years: -10000-01-01 and +10000-01-01" {

        MpInstant.fromEpochMillis(-377_736_739_200_000).toIsoString() shouldBe "-10000-01-01T00:00:00.000Z"

        MpInstant.parse("-10000-01-01T00:00:00.000Z").toEpochMillis() shouldBe -377_736_739_200_000

        MpInstant.fromEpochMillis(253_402_300_800_000).toIsoString() shouldBe "+10000-01-01T00:00:00.000Z"

        MpInstant.parse("+10000-01-01T00:00:00.000Z").toEpochMillis() shouldBe 253_402_300_800_000
    }

    "Equality" {
        MpInstant.parse("2022-04-01T00:00:00Z") shouldBe
                MpInstant.parse("2022-04-01T00:00:00Z")

        MpInstant.parse("2022-04-01T00:00:00.000Z") shouldNotBe
                MpInstant.parse("2022-04-01T00:00:00.001Z")
    }

    "Comparison" {

        MpInstant.parse("2022-04-01T00:00:00Z") shouldBeEqualComparingTo
                MpInstant.parse("2022-04-01T00:00:00Z")

        MpInstant.parse("2022-04-01T00:00:00Z") shouldBeLessThan
                MpInstant.parse("2022-04-02T00:00:00Z")

        MpInstant.parse("2022-04-02T00:00:00Z") shouldBeGreaterThan
                MpInstant.parse("2022-04-01T00:00:00Z")
    }

    "toString" {
        MpInstant.parse("2022-04-01T00:00:00Z")
            .toString() shouldBe "MpInstant(2022-04-01T00:00:00.000Z)"
    }

    "toIsoString" {
        MpInstant.parse("2022-04-01T01:02:03Z")
            .toIsoString() shouldBe "2022-04-01T01:02:03.000Z"

        MpInstant.parse("2022-04-01T01:02:03.001Z")
            .toIsoString() shouldBe "2022-04-01T01:02:03.001Z"

        MpInstant.parse("2022-04-01T01:02:03.012Z")
            .toIsoString() shouldBe "2022-04-01T01:02:03.012Z"
    }

    "parse - toIsoString - round trip" {
        val start = MpInstant.parse("2022-04-01T00:00:00Z")

        val result = MpInstant.parse(start.toIsoString())

        start shouldBe result
    }

    "toInstant" {
        MpInstant.now().let {
            it shouldBeSameInstanceAs it.toInstant()
        }
    }

    "atZone - Europe/Bucharest" {

        val start: MpInstant = MpLocalDateTime.of(2022, Month.APRIL, 5).toInstant(TimeZone.UTC)

        val atZone = start.atZone(MpTimezone.of("Europe/Bucharest"))

        atZone.toIsoString() shouldBe "2022-04-05T03:00:00.000[Europe/Bucharest]"
    }

    "toLocalDate(timezone)" {
        val instant = MpInstant.parse("2022-04-05T23:00:00.000Z")

        val resultUtc = instant.toLocalDate(MpTimezone.UTC)
        resultUtc shouldBe MpLocalDate.of(2022, 4, 5)

        val resultBerlin = instant.toLocalDate(MpTimezone.of("Europe/Berlin"))
        resultBerlin shouldBe MpLocalDate.of(2022, 4, 6)
    }

    "toRange(period, timezone)" {
        val instant = MpInstant.parse("2022-04-01T12:00:00.000Z")
        val period = MpDateTimePeriod(days = 2)
        val timezone = MpTimezone.UTC

        val result = instant.toRange(period, timezone)

        result shouldBe MpInstantRange(
            from = MpInstant.parse("2022-04-01T12:00:00.000Z"),
            to = MpInstant.parse("2022-04-03T12:00:00.000Z"),
        )
    }

    "plus(period, timezone)" {
        val instant = MpInstant.parse("2022-04-01T12:00:00.000Z")
        val period = MpDateTimePeriod(years = 1, months = 2, days = 3)
        val timezone = MpTimezone.UTC

        val result = instant.plus(period, timezone)

        result shouldBe MpInstant.parse("2023-06-04T12:00:00.000Z")
    }

    "minus(period, timezone)" {
        val instant = MpInstant.parse("2023-06-04T12:00:00.000Z")
        val period = MpDateTimePeriod(years = 1, months = 2, days = 3)
        val timezone = MpTimezone.UTC

        val result = instant.minus(period, timezone)

        result shouldBe MpInstant.parse("2022-04-01T12:00:00.000Z")
    }

    "toRange" {
        val result1 = MpInstant.parse("2022-04-01T12:13:14.123Z").toRange(2.days)

        result1 shouldBe MpInstantRange(
            from = MpInstant.parse("2022-04-01T12:13:14.123Z"),
            to = MpInstant.parse("2022-04-03T12:13:14.123Z"),
        )

        val result2 = MpInstant.parse("2022-04-03T12:13:14.123Z").toRange((-2).days)

        result2 shouldBe MpInstantRange(
            from = MpInstant.parse("2022-04-03T12:13:14.123Z"),
            to = MpInstant.parse("2022-04-01T12:13:14.123Z"),
        )
    }

    "plus(duration)" {
        val now = MpInstant.now()
        val result = now.plus(1.minutes)

        result.toEpochMillis() shouldBe now.toEpochMillis() + (60 * 1_000)
    }

    "plus(value, unit, timezone)" {

        val beforeDST = MpInstant.parse("2022-03-27T00:00:00.000[Europe/Berlin]")

        val afterDST = beforeDST.plus(1, DateTimeUnit.DAY, MpTimezone.of("Europe/Berlin"))

        afterDST shouldBe MpInstant.parse("2022-03-28T00:00:00.000[Europe/Berlin]")

        (afterDST - beforeDST) shouldBe 23.hours
    }

    "minus(duration)" {
        val now = MpInstant.now()
        val result = now.minus(1.minutes)

        result.toEpochMillis() shouldBe now.toEpochMillis() - (60 * 1_000)
    }

    "minus(value, unit, timezone)" {

        val beforeDST = MpInstant.parse("2022-03-28T00:00:00.000[Europe/Berlin]")

        val afterDST = beforeDST.minus(1, DateTimeUnit.DAY, MpTimezone.of("Europe/Berlin"))

        afterDST shouldBe MpInstant.parse("2022-03-27T00:00:00.000[Europe/Berlin]")

        (afterDST - beforeDST) shouldBe (-23).hours
    }

    "minus(other: MpInstant)" {
        val result = MpInstant.parse("2022-04-01T01:00:00Z") - MpInstant.parse("2022-04-01T00:00:00Z")

        result shouldBe 1.hours
    }

    "atUTC" {
        val source = MpInstant.parse("2022-04-05T12:13:14.000Z")

        val result = source.atUTC()

        result shouldBe source.atZone(TimeZone.UTC)
        result.timezone.id shouldBe "UTC"
        result.toEpochMillis() shouldBe source.toEpochMillis()
    }

    "atSystemDefaultZone" {
        val source = MpInstant.parse("2022-04-05T12:13:14.000Z")

        val result = source.atSystemDefaultZone()

        result shouldBe source.atZone(MpTimezone.systemDefault)
        result.toEpochMillis() shouldBe source.toEpochMillis()
    }
})
