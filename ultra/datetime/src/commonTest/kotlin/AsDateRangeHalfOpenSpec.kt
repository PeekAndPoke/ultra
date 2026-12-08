package io.peekandpoke.ultra.datetime

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

/**
 * ULTRA-00363: a half-open `[from, to)` range turned into a closed date range ends on the date of the last instant
 * before `to`, in the zone of the conversion.
 */
@Suppress("unused")
class AsDateRangeHalfOpenSpec : StringSpec({

    val utc = MpTimezone.UTC
    val berlin = MpTimezone.of("Europe/Berlin")

    fun instant(iso: String) = MpInstant.parse(iso)

    fun date(year: Int, month: Int, day: Int) = MpLocalDate.of(year, month, day)

    // MpInstantRange.Partial.asDateRange(timezone) //////////////////////////////////////////////////////////////////

    "MpInstantRange.Partial: an end at midnight excludes that day, two days not three" {
        val result = MpInstantRange.Partial(
            from = instant("2024-01-01T00:00:00Z"),
            to = instant("2024-01-03T00:00:00Z"),
        ).asDateRange(utc)

        result shouldBe MpClosedLocalDateRange.Partial(from = date(2024, 1, 1), to = date(2024, 1, 2))
        result.asValidRange()?.numberOfDays shouldBe 2
    }

    "MpInstantRange.Partial: an end after midnight includes that day" {
        MpInstantRange.Partial(
            from = instant("2024-01-01T00:00:00Z"),
            to = instant("2024-01-03T10:00:00Z"),
        ).asDateRange(utc) shouldBe MpClosedLocalDateRange.Partial(from = date(2024, 1, 1), to = date(2024, 1, 3))

        MpInstantRange.Partial(
            from = instant("2024-01-01T00:00:00Z"),
            to = instant("2024-01-03T00:00:00.001Z"),
        ).asDateRange(utc) shouldBe MpClosedLocalDateRange.Partial(from = date(2024, 1, 1), to = date(2024, 1, 3))
    }

    "MpInstantRange.Partial: one nanosecond after midnight is already on that day" {
        val midnight = instant("2024-01-03T00:00:00Z")

        MpInstantRange.Partial(
            from = instant("2024-01-01T00:00:00Z"),
            to = MpInstant.fromEpochSeconds(midnight.toEpochSeconds(), 1),
        ).asDateRange(utc).to shouldBe date(2024, 1, 3)
    }

    "MpInstantRange.Partial: the end date is taken in the zone of the conversion" {
        // 2024-01-03T00:00Z is 01:00 on 2024-01-03 in Berlin: that day holds an hour of the range there
        val partial = MpInstantRange.Partial(
            from = instant("2024-01-01T00:00:00Z"),
            to = instant("2024-01-03T00:00:00Z"),
        )

        partial.asDateRange(berlin).to shouldBe date(2024, 1, 3)
        partial.asDateRange(utc).to shouldBe date(2024, 1, 2)

        // 2024-01-02T23:00Z is midnight in Berlin
        MpInstantRange.Partial(
            from = instant("2024-01-01T00:00:00Z"),
            to = instant("2024-01-02T23:00:00Z"),
        ).asDateRange(berlin).to shouldBe date(2024, 1, 2)
    }

    "MpInstantRange.Partial: a null end stays null, a null start too" {
        MpInstantRange.Partial(from = instant("2024-01-01T00:00:00Z"), to = null).asDateRange(utc) shouldBe
                MpClosedLocalDateRange.Partial(from = date(2024, 1, 1), to = null)

        MpInstantRange.Partial(from = null, to = instant("2024-01-03T00:00:00Z")).asDateRange(utc) shouldBe
                MpClosedLocalDateRange.Partial(from = null, to = date(2024, 1, 2))
    }

    // MpZonedDateTimeRange.asDateRange() and its Partial ////////////////////////////////////////////////////////////

    "MpZonedDateTimeRange: an end at midnight excludes that day" {
        val range = MpZonedDateTimeRange(
            from = date(2024, 1, 1).atStartOfDay(berlin),
            to = date(2024, 1, 3).atStartOfDay(berlin),
        )

        range.asDateRange() shouldBe MpClosedLocalDateRange(from = date(2024, 1, 1), to = date(2024, 1, 2))
        range.asDateRange().numberOfDays shouldBe 2
        range.asPartialRange().asDateRange() shouldBe
                MpClosedLocalDateRange.Partial(from = date(2024, 1, 1), to = date(2024, 1, 2))
    }

    "MpZonedDateTimeRange: an end after midnight includes that day" {
        val range = MpZonedDateTimeRange(
            from = date(2024, 1, 1).atStartOfDay(berlin),
            to = instant("2024-01-03T09:00:00Z").atZone(berlin),
        )

        range.asDateRange() shouldBe MpClosedLocalDateRange(from = date(2024, 1, 1), to = date(2024, 1, 3))
        range.asPartialRange().asDateRange() shouldBe
                MpClosedLocalDateRange.Partial(from = date(2024, 1, 1), to = date(2024, 1, 3))
    }

    "MpZonedDateTimeRange: the end date is taken in the zone of the end" {
        // the same instant, 2024-01-03T00:00Z: midnight in UTC, 01:00 in Berlin
        val inUtc = MpZonedDateTimeRange(
            from = date(2024, 1, 1).atStartOfDay(berlin),
            to = instant("2024-01-03T00:00:00Z").atZone(utc),
        )
        val inBerlin = inUtc.copy(to = inUtc.to.atZone(berlin))

        inUtc.asDateRange().to shouldBe date(2024, 1, 2)
        inBerlin.asDateRange().to shouldBe date(2024, 1, 3)
    }

    "MpZonedDateTimeRange.Partial: a null end stays null, a null start too" {
        MpZonedDateTimeRange.Partial(from = date(2024, 1, 1).atStartOfDay(berlin), to = null).asDateRange() shouldBe
                MpClosedLocalDateRange.Partial(from = date(2024, 1, 1), to = null)

        MpZonedDateTimeRange.Partial(from = null, to = date(2024, 1, 3).atStartOfDay(berlin)).asDateRange() shouldBe
                MpClosedLocalDateRange.Partial(from = null, to = date(2024, 1, 2))
    }

    "a day whose midnight is in a DST gap: the end at that day's first instant excludes it" {
        // America/Santiago, 2022-09-11: 00:00 does not exist, the day starts at 01:00 (see ZoneParityTable)
        val santiago = MpTimezone.of("America/Santiago")

        MpZonedDateTimeRange(
            from = date(2022, 9, 9).atStartOfDay(santiago),
            to = date(2022, 9, 11).atStartOfDay(santiago),
        ).asDateRange() shouldBe MpClosedLocalDateRange(from = date(2022, 9, 9), to = date(2022, 9, 10))
    }

    "an empty range at midnight gives an invalid closed range: 0 days, no dates (ULTRA-00363, coordinator 2026-12-08)" {
        val midnight = instant("2024-01-03T00:00:00Z")

        val partial = MpInstantRange.Partial(from = midnight, to = midnight).asDateRange(utc)
        partial shouldBe MpClosedLocalDateRange.Partial(from = date(2024, 1, 3), to = date(2024, 1, 2))
        partial.asValidRange() shouldBe null

        val zoned = MpZonedDateTimeRange(from = midnight.atZone(utc), to = midnight.atZone(utc)).asDateRange()
        zoned shouldBe MpClosedLocalDateRange(from = date(2024, 1, 3), to = date(2024, 1, 2))
        zoned.isValid shouldBe false
        zoned.numberOfDays shouldBe 0
        zoned.asListOfDates() shouldBe emptyList()
        MpZonedDateTimeRange.Partial(from = midnight.atZone(utc), to = midnight.atZone(utc)).asDateRange()
            .asValidRange() shouldBe null
    }
})
