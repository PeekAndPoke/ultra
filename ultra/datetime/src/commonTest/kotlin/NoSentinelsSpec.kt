package io.peekandpoke.ultra.datetime

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json

/**
 * ULTRA-00343 batch C: no Genesis and no Doomsday. An open range is a `Partial` with a null end, the lengths count
 * calendar days, and nothing clamps or translates the old sentinel values.
 */
@Suppress("unused")
class NoSentinelsSpec : StringSpec({

    val instant = MpInstant.parse("2024-07-01T10:00:00Z")
    val date = MpLocalDate.of(2024, 7, 1)
    val zoned = instant.atZone(MpTimezone.of("Europe/Berlin"))

    // //  The factories  /////////////////////////////////////////////////////////////////////////////////////////////

    "forever, beginningAt and endingAt give the Partial of their range type" {
        MpInstantRange.beginningAt(instant) shouldBe MpInstantRange.Partial(from = instant, to = null)
        MpInstantRange.endingAt(instant) shouldBe MpInstantRange.Partial(from = null, to = instant)

        MpZonedDateTimeRange.beginningAt(zoned) shouldBe MpZonedDateTimeRange.Partial(from = zoned, to = null)
        MpZonedDateTimeRange.endingAt(zoned) shouldBe MpZonedDateTimeRange.Partial(from = null, to = zoned)

        MpLocalDateRange.beginningAt(date) shouldBe MpLocalDateRange.Partial(from = date, to = null)
        MpLocalDateRange.endingAt(date) shouldBe MpLocalDateRange.Partial(from = null, to = date)

        MpClosedLocalDateRange.beginningAt(date) shouldBe MpClosedLocalDateRange.Partial(from = date, to = null)
        MpClosedLocalDateRange.endingAt(date) shouldBe MpClosedLocalDateRange.Partial(from = null, to = date)
    }

    "forever equals Partial.empty on every range type" {
        MpInstantRange.forever shouldBe MpInstantRange.Partial.empty
        MpZonedDateTimeRange.forever shouldBe MpZonedDateTimeRange.Partial.empty
        MpLocalDateRange.forever shouldBe MpLocalDateRange.Partial.empty
        MpClosedLocalDateRange.forever shouldBe MpClosedLocalDateRange.Partial.empty
    }

    // //  numberOfDays: calendar days  ///////////////////////////////////////////////////////////////////////////////

    "2024-01-01 to 12000-01-01: 3 643 659 days; from 2024-01-02: 3 643 658" {
        val range = MpLocalDateRange(MpLocalDate.of(2024, 1, 1), MpLocalDate.of(12000, 1, 1))

        range.numberOfDays shouldBe 3_643_659
        range.numberOfNights shouldBe 3_643_658
        range.asListOfDates().last() shouldBe MpLocalDate.of(11999, 12, 31)
        MpLocalDateRange(MpLocalDate.of(2024, 1, 2), MpLocalDate.of(12000, 1, 1)).numberOfDays shouldBe 3_643_658

        MpClosedLocalDateRange(MpLocalDate.of(2024, 1, 1), MpLocalDate.of(12000, 1, 1)).numberOfDays shouldBe
                3_643_660
    }

    "-12000-01-01 to 2024-01-01: 5 122 161 days, the list from -12000-01-01 to 2023-12-31" {
        val range = MpLocalDateRange(MpLocalDate.of(-12000, 1, 1), MpLocalDate.of(2024, 1, 1))

        range.numberOfDays shouldBe 5_122_161
        range.asListOfDates().first() shouldBe MpLocalDate.of(-12000, 1, 1)
        range.asListOfDates().last() shouldBe MpLocalDate.of(2023, 12, 31)
    }

    "-12000-03-15 to -12000-03-20: 5 days and five dates; closed 6" {
        val from = MpLocalDate.of(-12000, 3, 15)
        val to = MpLocalDate.of(-12000, 3, 20)

        MpLocalDateRange(from, to).numberOfDays shouldBe 5
        MpLocalDateRange(from, to).numberOfNights shouldBe 4
        MpLocalDateRange(from, to).asListOfDates() shouldBe (15..19).map { MpLocalDate.of(-12000, 3, it) }
        MpClosedLocalDateRange(from, to).numberOfDays shouldBe 6
        MpClosedLocalDateRange(from, to).asListOfDates() shouldBe (15..20).map { MpLocalDate.of(-12000, 3, it) }
    }

    "-10001-12-30 to -10000-01-01: 2 days, two dates" {
        val range = MpLocalDateRange(MpLocalDate.of(-10001, 12, 30), MpLocalDate.of(-10000, 1, 1))

        range.numberOfDays shouldBe 2
        range.asListOfDates() shouldBe listOf(MpLocalDate.of(-10001, 12, 30), MpLocalDate.of(-10001, 12, 31))
    }

    "an invalid range counts 0 days and 0 nights and lists nothing" {
        val a = MpLocalDate.of(2024, 1, 5)
        val b = MpLocalDate.of(2024, 1, 1)

        MpLocalDateRange(a, b).numberOfDays shouldBe 0
        MpLocalDateRange(a, a).numberOfDays shouldBe 0
        MpLocalDateRange(a, b).numberOfNights shouldBe 0
        MpLocalDateRange(a, b).asListOfDates() shouldBe emptyList()
        MpClosedLocalDateRange(a, b).numberOfDays shouldBe 0
        MpClosedLocalDateRange(a, b).numberOfNights shouldBe 0
        MpClosedLocalDateRange(a, b).asListOfDates() shouldBe emptyList()
        MpClosedLocalDateRange(a, a).numberOfDays shouldBe 1
    }

    "a span of Int.MAX_VALUE days or more counts Int.MAX_VALUE; the list is cut there" {
        val from = MpLocalDate.of(2024, 1, 1)

        MpLocalDateRange(from, from.plusDays(Int.MAX_VALUE)).numberOfDays shouldBe Int.MAX_VALUE
        MpLocalDateRange(from, from.plusDays(Int.MAX_VALUE).plusDays(1)).numberOfDays shouldBe Int.MAX_VALUE
        MpClosedLocalDateRange(from, from.plusDays(Int.MAX_VALUE - 1)).numberOfDays shouldBe Int.MAX_VALUE
        MpClosedLocalDateRange(from, from.plusDays(Int.MAX_VALUE)).numberOfDays shouldBe Int.MAX_VALUE

        val wide = MpLocalDateRange(MpLocalDate.of(-3_000_000, 1, 1), MpLocalDate.of(3_000_000, 1, 1))

        wide.numberOfDays shouldBe Int.MAX_VALUE
        wide.numberOfNights shouldBe Int.MAX_VALUE - 1
        wide.asListOfDates().size shouldBe Int.MAX_VALUE
        // -3000000-01-01 plus 2 147 483 646 days, counted by hand (days from civil)
        wide.asListOfDates().last() shouldBe MpLocalDate.of(2_879_610, 7, 10)

        val wideClosed = MpClosedLocalDateRange(MpLocalDate.of(-3_000_000, 1, 1), MpLocalDate.of(3_000_000, 1, 1))

        wideClosed.numberOfDays shouldBe Int.MAX_VALUE
        wideClosed.asListOfDates().size shouldBe Int.MAX_VALUE
    }

    // //  No clamp, no translation  //////////////////////////////////////////////////////////////////////////////////

    "DateTimeRangeConverter keeps both ends, also far outside the years -10000 to 10000" {
        val plusOne = MpTimezone.of("+01:00")
        val range = DateTimeRangeConverter(plusOne, MpLocalDate.of(-12000, 1, 1), MpLocalDate.of(12000, 1, 1))
            .fromHourToHour(fromHour = 1, toHour = 1)

        range.from shouldBe MpLocalDate.of(-12000, 1, 1).atTime(MpLocalTime.of(1, 0), plusOne)
        range.to shouldBe MpLocalDate.of(12000, 1, 1).atTime(MpLocalTime.of(1, 0), plusOne)

        // the old Doomsday tie (+10000-01-01T00:00Z) is an ordinary end now
        DateTimeRangeConverter(MpTimezone.of("-01:00"), MpLocalDate.of(2020, 1, 1), MpLocalDate.of(9999, 12, 31))
            .fromHourToHour(fromHour = 0, toHour = 23).to.toInstant() shouldBe
                MpInstant.fromEpochMillis(253_402_300_800_000)
    }

    "a range stored with the old sentinel values reads as a two-ended range of those instants (no translation)" {
        val stored = "{" +
                "\"from\":{\"ts\":-377736739200000,\"timezone\":\"UTC\",\"human\":\"-10000-01-01T00:00:00.000Z\"}," +
                "\"to\":{\"ts\":253402300800000,\"timezone\":\"UTC\",\"human\":\"+10000-01-01T00:00:00.000Z\"}" +
                "}"
        val from = MpInstant.fromEpochMillis(-377_736_739_200_000)
        val to = MpInstant.fromEpochMillis(253_402_300_800_000)

        Json.decodeFromString(MpInstantRange.serializer(), stored) shouldBe MpInstantRange(from, to)
        Json.decodeFromString(MpInstantRange.Partial.serializer(), stored) shouldBe MpInstantRange.Partial(from, to)
        Json.decodeFromString(MpInstantRange.Partial.serializer(), stored).isOpen shouldBe false
    }
})
