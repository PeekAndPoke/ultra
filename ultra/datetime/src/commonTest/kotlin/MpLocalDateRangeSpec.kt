package io.peekandpoke.ultra.datetime

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import kotlinx.datetime.DateTimeUnit
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class MpLocalDateRangeSpec : StringSpec({

    "asClosedRange" {
        val subject: MpLocalDateRange =
            MpLocalDate.parse("2022-06-15").toRange(MpDatePeriod(days = 10))

        subject.asClosedRange.from shouldBe subject.from
        subject.asClosedRange.to shouldBe subject.to.minusDays(1)
    }

    "compareTo(period: MpTemporalPeriod) - 1 day" {

        val subject = MpLocalDate.parse("2022-06-15").toRange(MpDatePeriod(days = 1))

        withClue("Compared with empty period") {
            val period = MpDatePeriod.Zero

            (subject isGreaterThan period).shouldBeTrue()
            (subject isGreaterThanOrEqualTo period).shouldBeTrue()
            (subject isEqualTo period).shouldBeFalse()
            (subject isLessThanOrEqualTo period).shouldBeFalse()
            (subject isLessThan period).shouldBeFalse()
        }

        withClue("Compared with 1 day period") {
            val period = MpDatePeriod(days = 1)

            (subject isGreaterThan period).shouldBeFalse()
            (subject isGreaterThanOrEqualTo period).shouldBeTrue()
            (subject isEqualTo period).shouldBeTrue()
            (subject isLessThanOrEqualTo period).shouldBeTrue()
            (subject isLessThan period).shouldBeFalse()
        }

        withClue("Compared with 2 days") {
            val period = MpDatePeriod(days = 2)

            (subject isGreaterThan period).shouldBeFalse()
            (subject isGreaterThanOrEqualTo period).shouldBeFalse()
            (subject isEqualTo period).shouldBeFalse()
            (subject isLessThanOrEqualTo period).shouldBeTrue()
            (subject isLessThan period).shouldBeTrue()
        }
    }

    "Comparing must work with direct comparison operators" {

        fun range(days: Int) = MpLocalDate.parse("2022-06-15").toRange(MpDatePeriod(days = days))

        val twoDaysPeriod = MpDatePeriod(days = 2)

        (range(1) < twoDaysPeriod) shouldBe true
        (range(2) < twoDaysPeriod) shouldBe false
        (range(3) < twoDaysPeriod) shouldBe false

        (range(1) <= twoDaysPeriod) shouldBe true
        (range(2) <= twoDaysPeriod) shouldBe true
        (range(3) <= twoDaysPeriod) shouldBe false

        (range(1).compareTo(twoDaysPeriod) == 0) shouldBe false
        (range(2).compareTo(twoDaysPeriod) == 0) shouldBe true
        (range(3).compareTo(twoDaysPeriod) == 0) shouldBe false

        (range(1) >= twoDaysPeriod) shouldBe false
        (range(2) >= twoDaysPeriod) shouldBe true
        (range(3) >= twoDaysPeriod) shouldBe true

        (range(1) > twoDaysPeriod) shouldBe false
        (range(2) > twoDaysPeriod) shouldBe false
        (range(3) > twoDaysPeriod) shouldBe true
    }

    "toRange(period: MpDatePeriod)" {
        MpLocalDate.parse("2022-03-04").let { from ->
            val period = MpDatePeriod(years = 1, months = 2, days = 3)

            from.toRange(period) shouldBe MpLocalDateRange(from, from.plus(period))
        }
    }

    "asDatePeriod for invalid MpLocalDateRange" {

        val invalid = MpLocalDateRange(
            from = MpLocalDate.parse("2021-01-01"),
            to = MpLocalDate.parse("2020-01-01"),
        )

        invalid.asDatePeriod shouldBe MpDatePeriod.Zero
    }

    "asDatePeriod for valid MpLocalDateRanges" {

        val start = MpLocalDate.parse("2020-01-01")

        val inputs = listOf(
            MpDatePeriod(years = 0, months = 0, days = 0),
            MpDatePeriod(years = 0, months = 0, days = 1),
            MpDatePeriod(years = 0, months = 1, days = 1),
            MpDatePeriod(years = 1, months = 1, days = 1),
            MpDatePeriod(years = 2, months = 2, days = 2),
            MpDatePeriod(years = 20, months = 10, days = 20),
        )

        inputs.forEach { input ->
            val range = start.toRange(input)

            withClue("${range.from.formatDdMmmYyyy()}-${range.to.formatDdMmmYyyy()}  must have period $input") {
                range.asDatePeriod shouldBe input
            }
        }
    }

    "numberOfDays" {

        withClue("for invalid range") {
            MpLocalDate.parse("2022-01-01")
                .toRange(MpLocalDate.parse("2022-01-01"))
                .numberOfDays shouldBe 0
        }

        withClue("for DST switch - one day") {
            MpLocalDate.parse("2022-03-27")
                .toRange(MpLocalDate.parse("2022-03-28"))
                .numberOfDays shouldBe 1
        }

        withClue("for DST switch - one year") {
            MpLocalDate.parse("2022-03-27")
                .toRange(MpLocalDate.parse("2023-03-27"))
                .numberOfDays shouldBe 365
        }

        withClue("with leap year") {
            MpLocalDate.parse("2020-01-01")
                .toRange(MpLocalDate.parse("2021-01-01"))
                .numberOfDays shouldBe (365 + 1)
        }

        withClue("no leap year - two years, three months, four days") {
            MpLocalDate.parse("2021-01-01")
                .toRange(MpLocalDate.parse("2023-04-05"))
                .numberOfDays shouldBe (365 + 365 + 31 + 28 + 31 + 4)
        }
    }

    "numberOfNights" {

        withClue("for invalid range") {
            MpLocalDate.parse("2022-01-01")
                .toRange(MpLocalDate.parse("2022-01-01"))
                .numberOfNights shouldBe 0
        }

        withClue("for DST switch - one day") {
            MpLocalDate.parse("2022-03-27")
                .toRange(MpLocalDate.parse("2022-03-28"))
                .numberOfNights shouldBe 0
        }

        withClue("for DST switch - one year") {
            MpLocalDate.parse("2022-03-27")
                .toRange(MpLocalDate.parse("2023-03-27"))
                .numberOfNights shouldBe 365 - 1
        }

        withClue("with leap year") {
            MpLocalDate.parse("2020-01-01")
                .toRange(MpLocalDate.parse("2021-01-01"))
                .numberOfNights shouldBe 365
        }

        withClue("no leap year - two years, three months, four days") {
            MpLocalDate.parse("2021-01-01")
                .toRange(MpLocalDate.parse("2023-04-05"))
                .numberOfNights shouldBe (365 + 365 + 31 + 28 + 31 + 3)
        }
    }

    "toZonedTimeRange().fromMorningToEvening" {

        val range = MpLocalDate.parse("2020-01-01").toRange(MpLocalDate.parse("2021-01-02"))
        val timezone = MpTimezone.of("Europe/Berlin")

        val zoned = range.toZonedTimeRange(timezone).fromMorningToEvening

        zoned.from shouldBe range.from.atStartOfDay(timezone)
        zoned.from shouldBe MpZonedDateTime.parse("2020-01-01T00:00:00.000[Europe/Berlin]")

        zoned.to shouldBe range.to.atStartOfDay(timezone)
        zoned.to shouldBe MpZonedDateTime.parse("2021-01-02T00:00:00.000[Europe/Berlin]")
    }

    "toZonedTimeRange().fromMorningToEvening - DST" {

        val range = MpLocalDate.parse("2024-03-31").toClosedRange(MpLocalDate.parse("2024-10-27"))
        val timezone = MpTimezone.of("Europe/Berlin")

        val zoned = range.toZonedTimeRange(timezone).fromMorningToEvening

        zoned.from shouldBe range.from.atStartOfDay(timezone)
        zoned.from shouldBe MpZonedDateTime.parse("2024-03-31T00:00:00.000[Europe/Berlin]")

        zoned.to shouldBe range.to.atStartOfDay(timezone).plus(1, DateTimeUnit.DAY)
        zoned.to shouldBe MpZonedDateTime.parse("2024-10-28T00:00:00.000[Europe/Berlin]")
    }

    "toZonedTimeRange().fromNoonToNoon" {

        val range = MpLocalDate.parse("2020-01-01").toClosedRange(MpLocalDate.parse("2021-01-02"))
        val timezone = MpTimezone.of("Europe/Berlin")

        val zoned = range.toZonedTimeRange(timezone).fromNoonToNoon

        zoned.from shouldBe range.from.atStartOfDay(timezone)
            .atTime(MpLocalTime.of(12, 0))

        zoned.from shouldBe MpZonedDateTime.parse("2020-01-01T12:00:00.000[Europe/Berlin]")

        zoned.to shouldBe range.to.atStartOfDay(timezone)
            .atTime(MpLocalTime.of(12, 0))

        zoned.to shouldBe MpZonedDateTime.parse("2021-01-02T12:00:00.000[Europe/Berlin]")
    }

    "toZonedTimeRange().fromNoonToNoon - DST" {

        val range = MpLocalDate.parse("2024-03-31").toClosedRange(MpLocalDate.parse("2024-10-27"))
        val timezone = MpTimezone.of("Europe/Berlin")

        val zoned = range.toZonedTimeRange(timezone).fromNoonToNoon

        zoned.from shouldBe range.from.atStartOfDay(timezone)
            .atTime(MpLocalTime.of(12, 0))

        zoned.from shouldBe MpZonedDateTime.parse("2024-03-31T12:00:00.000[Europe/Berlin]")

        zoned.to shouldBe range.to.atStartOfDay(timezone)
            .atTime(MpLocalTime.of(12, 0))

        zoned.to shouldBe MpZonedDateTime.parse("2024-10-27T12:00:00.000[Europe/Berlin]")
    }

    "toZonedTimeRange().fromHourToHour" {

        val range = MpLocalDate.parse("2020-01-01").toRange(MpLocalDate.parse("2021-01-02"))
        val timezone = MpTimezone.of("Europe/Berlin")

        val zoned = range.toZonedTimeRange(timezone).fromHourToHour(
            fromHour = 15,
            toHour = 11,
        )

        zoned.from shouldBe range.from.atStartOfDay(timezone)
            .atTime(MpLocalTime.of(15, 0))

        zoned.from shouldBe MpZonedDateTime.parse("2020-01-01T15:00:00.000[Europe/Berlin]")

        zoned.to shouldBe range.to.atStartOfDay(timezone).minus(1.days)
            .atTime(MpLocalTime.of(11, 0))

        zoned.to shouldBe MpZonedDateTime.parse("2021-01-01T11:00:00.000[Europe/Berlin]")
    }

    "toZonedTimeRange().fromHourToHour - DST shift" {

        val range = MpLocalDate.parse("2024-03-31").toClosedRange(MpLocalDate.parse("2024-10-31"))
        val timezone = MpTimezone.of("Europe/Berlin")

        val zoned = range.toZonedTimeRange(timezone).fromHourToHour(
            fromHour = 15,
            toHour = 11,
        )

        zoned.from shouldBe range.from.atStartOfDay(timezone)
            .atTime(MpLocalTime.of(15, 0))

        zoned.from shouldBe MpZonedDateTime.parse("2024-03-31T15:00:00.000[Europe/Berlin]")

        zoned.to shouldBe range.to.atStartOfDay(timezone)
            .atTime(MpLocalTime.of(11, 0))

        zoned.to shouldBe MpZonedDateTime.parse("2024-10-31T11:00:00.000[Europe/Berlin]")
    }

    "toZonedTimeRange().fromTimeToTime" {

        val range = MpLocalDate.parse("2020-01-01").toClosedRange(MpLocalDate.parse("2021-01-02"))
        val timezone = MpTimezone.of("Europe/Berlin")

        val zoned = range.toZonedTimeRange(timezone).fromTimeToTime(
            fromTime = MpLocalTime.of(hour = 1, minute = 2, second = 3, milliSecond = 4),
            toTime = MpLocalTime.of(hour = 21, minute = 22, second = 23, milliSecond = 24),
        )

        zoned.from shouldBe range.from.atStartOfDay(timezone)
            .plus(1.hours).plus(2.minutes).plus(3.seconds).plus(4.milliseconds)

        zoned.from shouldBe MpZonedDateTime.parse("2020-01-01T01:02:03.004[Europe/Berlin]")

        zoned.to shouldBe range.to.atStartOfDay(timezone)
            .plus(21.hours).plus(22.minutes).plus(23.seconds).plus(24.milliseconds)

        zoned.to shouldBe MpZonedDateTime.parse("2021-01-02T21:22:23.024[Europe/Berlin]")
    }

    "toZonedTimeRange().fromTimeToTime - DST shift" {

        val range = MpLocalDate.parse("2024-03-31").toClosedRange(MpLocalDate.parse("2024-10-27"))
        val timezone = MpTimezone.of("Europe/Berlin")

        val zoned = range.toZonedTimeRange(timezone).fromTimeToTime(
            fromTime = MpLocalTime.of(hour = 13, minute = 2, second = 3, milliSecond = 4),
            toTime = MpLocalTime.of(hour = 21, minute = 22, second = 23, milliSecond = 24),
        )

        zoned.from shouldBe range.from.atStartOfDay(timezone)
            // Notice we add 12 (13 - 1) hours to offset the DST
            .plus(12.hours).plus(2.minutes).plus(3.seconds).plus(4.milliseconds)

        zoned.from shouldBe MpZonedDateTime.parse("2024-03-31T13:02:03.004[Europe/Berlin]")

        zoned.to shouldBe range.to.atStartOfDay(timezone)
            // Notice we add 22 (21 + 1) hours to offset the DST
            .plus(22.hours).plus(22.minutes).plus(23.seconds).plus(24.milliseconds)

        zoned.to shouldBe MpZonedDateTime.parse("2024-10-27T21:22:23.024[Europe/Berlin]")
    }

    // contains / intersects ///////////////////////////////////////////////////////////////////////

    "contains(date) - open range semantics (from inclusive, to exclusive)" {
        val range = MpLocalDateRange(
            from = MpLocalDate.parse("2024-01-01"),
            to = MpLocalDate.parse("2024-01-31"),
        )

        range.contains(MpLocalDate.parse("2024-01-01")) shouldBe true
        range.contains(MpLocalDate.parse("2024-01-15")) shouldBe true
        range.contains(MpLocalDate.parse("2024-01-30")) shouldBe true
        range.contains(MpLocalDate.parse("2024-01-31")) shouldBe false // to is exclusive
        range.contains(MpLocalDate.parse("2023-12-31")) shouldBe false
    }

    // contains(range) ////////////////////////////////////////////////////////////////////////////

    "contains(other range) - open range semantics" {
        val outer = MpLocalDateRange(
            from = MpLocalDate.parse("2024-01-01"),
            to = MpLocalDate.parse("2024-12-31"),
        )
        val inner = MpLocalDateRange(
            from = MpLocalDate.parse("2024-03-01"),
            to = MpLocalDate.parse("2024-06-30"),
        )

        outer.contains(inner) shouldBe true
        inner.contains(outer) shouldBe false
        outer.contains(outer) shouldBe true
    }

    "contains(other range) - invalid ranges return false" {
        val valid = MpLocalDateRange(
            from = MpLocalDate.parse("2024-01-01"),
            to = MpLocalDate.parse("2024-12-31"),
        )
        val invalid = MpLocalDateRange(
            from = MpLocalDate.parse("2024-12-31"),
            to = MpLocalDate.parse("2024-01-01"),
        )

        valid.contains(invalid) shouldBe false
        invalid.contains(valid) shouldBe false
    }

    // intersects //////////////////////////////////////////////////////////////////////////////////

    "intersects with overlapping open range" {
        val a = MpLocalDateRange(
            from = MpLocalDate.parse("2024-01-01"),
            to = MpLocalDate.parse("2024-06-30"),
        )
        val b = MpLocalDateRange(
            from = MpLocalDate.parse("2024-03-01"),
            to = MpLocalDate.parse("2024-09-30"),
        )

        a.intersects(b) shouldBe true
        b.intersects(a) shouldBe true
    }

    "intersects with non-overlapping open range" {
        val a = MpLocalDateRange(
            from = MpLocalDate.parse("2024-01-01"),
            to = MpLocalDate.parse("2024-03-31"),
        )
        val b = MpLocalDateRange(
            from = MpLocalDate.parse("2024-06-01"),
            to = MpLocalDate.parse("2024-09-30"),
        )

        a.intersects(b) shouldBe false
        b.intersects(a) shouldBe false
    }

    "intersects with adjacent open ranges do NOT intersect" {
        val a = MpLocalDateRange(
            from = MpLocalDate.parse("2024-01-01"),
            to = MpLocalDate.parse("2024-03-01"),
        )
        val b = MpLocalDateRange(
            from = MpLocalDate.parse("2024-03-01"),
            to = MpLocalDate.parse("2024-06-01"),
        )

        a.intersects(b) shouldBe false
    }

    "intersects with overlapping closed range" {
        val openRange = MpLocalDateRange(
            from = MpLocalDate.parse("2024-01-01"),
            to = MpLocalDate.parse("2024-06-30"),
        )
        val closedRange = MpClosedLocalDateRange(
            from = MpLocalDate.parse("2024-03-01"),
            to = MpLocalDate.parse("2024-09-30"),
        )

        openRange.intersects(closedRange) shouldBe true
    }

    "intersects with non-overlapping closed range" {
        val openRange = MpLocalDateRange(
            from = MpLocalDate.parse("2024-01-01"),
            to = MpLocalDate.parse("2024-03-31"),
        )
        val closedRange = MpClosedLocalDateRange(
            from = MpLocalDate.parse("2024-06-01"),
            to = MpLocalDate.parse("2024-09-30"),
        )

        openRange.intersects(closedRange) shouldBe false
    }

    // touches /////////////////////////////////////////////////////////////////////////////////////

    "touches - overlapping ranges touch" {
        val a = MpLocalDateRange(
            from = MpLocalDate.parse("2024-01-01"),
            to = MpLocalDate.parse("2024-06-30"),
        )
        val b = MpLocalDateRange(
            from = MpLocalDate.parse("2024-03-01"),
            to = MpLocalDate.parse("2024-09-30"),
        )

        a.touches(b) shouldBe true
        b.touches(a) shouldBe true
    }

    "touches - adjacent ranges touch" {
        val a = MpLocalDateRange(
            from = MpLocalDate.parse("2024-01-01"),
            to = MpLocalDate.parse("2024-03-01"),
        )
        val b = MpLocalDateRange(
            from = MpLocalDate.parse("2024-03-01"),
            to = MpLocalDate.parse("2024-06-01"),
        )

        a.touches(b) shouldBe true
        b.touches(a) shouldBe true
    }

    "touches - separated ranges do not touch" {
        val a = MpLocalDateRange(
            from = MpLocalDate.parse("2024-01-01"),
            to = MpLocalDate.parse("2024-03-01"),
        )
        val b = MpLocalDateRange(
            from = MpLocalDate.parse("2024-06-01"),
            to = MpLocalDate.parse("2024-09-01"),
        )

        a.touches(b) shouldBe false
        b.touches(a) shouldBe false
    }

    // isAdjacentTo ////////////////////////////////////////////////////////////////////////////////

    "isAdjacentTo - adjacent ranges" {
        val a = MpLocalDateRange(
            from = MpLocalDate.parse("2024-01-01"),
            to = MpLocalDate.parse("2024-03-01"),
        )
        val b = MpLocalDateRange(
            from = MpLocalDate.parse("2024-03-01"),
            to = MpLocalDate.parse("2024-06-01"),
        )

        a.isAdjacentTo(b) shouldBe true
        b.isAdjacentTo(a) shouldBe true
    }

    "isAdjacentTo - overlapping ranges are not adjacent" {
        val a = MpLocalDateRange(
            from = MpLocalDate.parse("2024-01-01"),
            to = MpLocalDate.parse("2024-06-30"),
        )
        val b = MpLocalDateRange(
            from = MpLocalDate.parse("2024-03-01"),
            to = MpLocalDate.parse("2024-09-30"),
        )

        a.isAdjacentTo(b) shouldBe false
    }

    "isAdjacentTo - separated ranges are not adjacent" {
        val a = MpLocalDateRange(
            from = MpLocalDate.parse("2024-01-01"),
            to = MpLocalDate.parse("2024-03-01"),
        )
        val b = MpLocalDateRange(
            from = MpLocalDate.parse("2024-06-01"),
            to = MpLocalDate.parse("2024-09-01"),
        )

        a.isAdjacentTo(b) shouldBe false
    }

    // mergeWith ///////////////////////////////////////////////////////////////////////////////////

    "mergeWith - overlapping ranges merge into one" {
        val a = MpLocalDateRange(
            from = MpLocalDate.parse("2024-01-01"),
            to = MpLocalDate.parse("2024-06-30"),
        )
        val b = MpLocalDateRange(
            from = MpLocalDate.parse("2024-03-01"),
            to = MpLocalDate.parse("2024-09-30"),
        )

        a.mergeWith(b) shouldBe listOf(
            MpLocalDateRange(
                from = MpLocalDate.parse("2024-01-01"),
                to = MpLocalDate.parse("2024-09-30"),
            ),
        )
    }

    "mergeWith - adjacent ranges merge into one" {
        val a = MpLocalDateRange(
            from = MpLocalDate.parse("2024-01-01"),
            to = MpLocalDate.parse("2024-03-01"),
        )
        val b = MpLocalDateRange(
            from = MpLocalDate.parse("2024-03-01"),
            to = MpLocalDate.parse("2024-06-01"),
        )

        a.mergeWith(b) shouldBe listOf(
            MpLocalDateRange(
                from = MpLocalDate.parse("2024-01-01"),
                to = MpLocalDate.parse("2024-06-01"),
            ),
        )
    }

    "mergeWith - non-touching ranges stay separate and sorted" {
        val later = MpLocalDateRange(
            from = MpLocalDate.parse("2024-06-01"),
            to = MpLocalDate.parse("2024-09-01"),
        )
        val earlier = MpLocalDateRange(
            from = MpLocalDate.parse("2024-01-01"),
            to = MpLocalDate.parse("2024-03-01"),
        )

        later.mergeWith(earlier) shouldBe listOf(earlier, later)
    }

    // cutAway /////////////////////////////////////////////////////////////////////////////////////

    "cutAway - all eaten up exactly" {
        val range = MpLocalDateRange(
            from = MpLocalDate.parse("2024-03-01"),
            to = MpLocalDate.parse("2024-03-10"),
        )

        range.cutAway(range) shouldBe emptyList()
    }

    "cutAway - all eaten up surrounding" {
        val range = MpLocalDateRange(
            from = MpLocalDate.parse("2024-03-01"),
            to = MpLocalDate.parse("2024-03-10"),
        )
        val other = MpLocalDateRange(
            from = MpLocalDate.parse("2024-02-28"),
            to = MpLocalDate.parse("2024-03-12"),
        )

        range.cutAway(other) shouldBe emptyList()
    }

    "cutAway - in the middle" {
        val range = MpLocalDateRange(
            from = MpLocalDate.parse("2024-03-01"),
            to = MpLocalDate.parse("2024-03-10"),
        )
        val other = MpLocalDateRange(
            from = MpLocalDate.parse("2024-03-04"),
            to = MpLocalDate.parse("2024-03-07"),
        )

        range.cutAway(other) shouldBe listOf(
            MpLocalDateRange(
                from = MpLocalDate.parse("2024-03-01"),
                to = MpLocalDate.parse("2024-03-04"),
            ),
            MpLocalDateRange(
                from = MpLocalDate.parse("2024-03-07"),
                to = MpLocalDate.parse("2024-03-10"),
            ),
        )
    }

    "cutAway - on the left side" {
        val range = MpLocalDateRange(
            from = MpLocalDate.parse("2024-03-01"),
            to = MpLocalDate.parse("2024-03-10"),
        )
        val other = MpLocalDateRange(
            from = MpLocalDate.parse("2024-02-28"),
            to = MpLocalDate.parse("2024-03-05"),
        )

        range.cutAway(other) shouldBe listOf(
            MpLocalDateRange(
                from = MpLocalDate.parse("2024-03-05"),
                to = MpLocalDate.parse("2024-03-10"),
            ),
        )
    }

    "cutAway - on the right side" {
        val range = MpLocalDateRange(
            from = MpLocalDate.parse("2024-03-01"),
            to = MpLocalDate.parse("2024-03-10"),
        )
        val other = MpLocalDateRange(
            from = MpLocalDate.parse("2024-03-07"),
            to = MpLocalDate.parse("2024-03-15"),
        )

        range.cutAway(other) shouldBe listOf(
            MpLocalDateRange(
                from = MpLocalDate.parse("2024-03-01"),
                to = MpLocalDate.parse("2024-03-07"),
            ),
        )
    }

    "cutAway - no overlap" {
        val range = MpLocalDateRange(
            from = MpLocalDate.parse("2024-03-01"),
            to = MpLocalDate.parse("2024-03-10"),
        )
        val other = MpLocalDateRange(
            from = MpLocalDate.parse("2024-04-01"),
            to = MpLocalDate.parse("2024-04-10"),
        )

        range.cutAway(other) shouldBe listOf(range)
    }

    "cutAway - invalid other returns self" {
        val range = MpLocalDateRange(
            from = MpLocalDate.parse("2024-03-01"),
            to = MpLocalDate.parse("2024-03-10"),
        )
        val invalid = MpLocalDateRange(
            from = MpLocalDate.parse("2024-03-10"),
            to = MpLocalDate.parse("2024-03-01"),
        )

        range.cutAway(invalid) shouldBe listOf(range)
    }

    // asPartialRange //////////////////////////////////////////////////////////////////////////////

    "asPartialRange converts to Partial with same from and to" {
        val from = MpLocalDate.parse("2024-01-01")
        val to = MpLocalDate.parse("2024-12-31")
        val range = MpLocalDateRange(from, to)

        val partial = range.asPartialRange()

        partial.from shouldBe from
        partial.to shouldBe to
    }

    // endingAt / beginningAt /////////////////////////////////////////////////////////////////////

    "endingAt gives the Partial up to the given date, without a start" {
        val to = MpLocalDate.parse("2024-06-15")
        val range = MpLocalDateRange.endingAt(to)

        range shouldBe MpLocalDateRange.Partial(from = null, to = to)
    }

    "beginningAt gives the Partial from the given date on, without an end" {
        val from = MpLocalDate.parse("2024-06-15")
        val range = MpLocalDateRange.beginningAt(from)

        range shouldBe MpLocalDateRange.Partial(from = from, to = null)
    }

    // Partial.asValidRange ///////////////////////////////////////////////////////////////////////

    "Partial.asValidRange returns valid range" {
        val from = MpLocalDate.parse("2024-01-01")
        val to = MpLocalDate.parse("2024-01-10")

        MpLocalDateRange.Partial(from, to).asValidRange() shouldBe MpLocalDateRange(from, to)
    }

    "Partial.asValidRange returns null for invalid or incomplete ranges" {
        val from = MpLocalDate.parse("2024-01-10")
        val to = MpLocalDate.parse("2024-01-01")

        MpLocalDateRange.Partial(from, to).asValidRange() shouldBe null
        MpLocalDateRange.Partial(from, null).asValidRange() shouldBe null
        MpLocalDateRange.Partial(null, to).asValidRange() shouldBe null
        MpLocalDateRange.Partial.empty.asValidRange() shouldBe null
    }

    // isNotOpen //////////////////////////////////////////////////////////////////////////////////

    "isNotOpen is true on the Partial when both boundaries are set" {
        MpLocalDateRange(
            from = MpLocalDate.parse("2024-01-01"),
            to = MpLocalDate.parse("2024-12-31"),
        ).asPartialRange().isNotOpen.shouldBeTrue()

        MpLocalDateRange.forever.isNotOpen.shouldBeFalse()
    }
})
