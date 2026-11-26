package io.peekandpoke.ultra.datetime

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.equals.shouldBeEqual
import io.kotest.matchers.shouldBe
import kotlinx.datetime.DateTimeArithmeticException
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class MpClosedLocalDateRangeSpec : StringSpec({

    "asOpenRange" {
        val subject: MpClosedLocalDateRange =
            MpLocalDate.parse("2022-06-15").toClosedRange(MpDatePeriod(days = 10))

        subject.asOpenRange.from shouldBe subject.from
        subject.asOpenRange.to shouldBe subject.to.plusDays(1)
    }

    "compareTo(period: MpTemporalPeriod) - 1 day" {

        val subject: MpClosedLocalDateRange =
            MpLocalDate.parse("2022-06-15").toClosedRange(MpDatePeriod(days = 2))

        withClue("The number of whole days must be correct") {
            subject.numberOfDays shouldBe 2
        }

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

            (subject isGreaterThan period).shouldBeTrue()
            (subject isGreaterThanOrEqualTo period).shouldBeTrue()
            (subject isEqualTo period).shouldBeFalse()
            (subject isLessThanOrEqualTo period).shouldBeFalse()
            (subject isLessThan period).shouldBeFalse()
        }

        withClue("Compared with 2 days") {
            val period = MpDatePeriod(days = 2)

            (subject isGreaterThan period).shouldBeFalse()
            (subject isGreaterThanOrEqualTo period).shouldBeTrue()
            (subject isEqualTo period).shouldBeTrue()
            (subject isLessThanOrEqualTo period).shouldBeTrue()
            (subject isLessThan period).shouldBeFalse()
        }
    }

    "Comparing must work with direct comparison operators" {

        fun range(days: Int) = MpLocalDate.parse("2022-06-15").toClosedRange(MpDatePeriod(days = days))

        val twoDaysPeriod = MpDatePeriod(days = 1)

        (range(0) < twoDaysPeriod) shouldBe true
        (range(1) < twoDaysPeriod) shouldBe false
        (range(2) < twoDaysPeriod) shouldBe false

        (range(0) <= twoDaysPeriod) shouldBe true
        (range(1) <= twoDaysPeriod) shouldBe true
        (range(2) <= twoDaysPeriod) shouldBe false

        (range(0).compareTo(twoDaysPeriod) == 0) shouldBe false
        (range(1).compareTo(twoDaysPeriod) == 0) shouldBe true
        (range(2).compareTo(twoDaysPeriod) == 0) shouldBe false

        (range(0) >= twoDaysPeriod) shouldBe false
        (range(1) >= twoDaysPeriod) shouldBe true
        (range(2) >= twoDaysPeriod) shouldBe true

        (range(0) > twoDaysPeriod) shouldBe false
        (range(1) > twoDaysPeriod) shouldBe false
        (range(2) > twoDaysPeriod) shouldBe true
    }

    "toClosedRange(period: MpDatePeriod)" {
        MpLocalDate.parse("2022-03-04").let { from ->
            val period = MpDatePeriod(years = 1, months = 2, days = 3)

            from.toClosedRange(period) shouldBe MpClosedLocalDateRange(from, from.plus(period).minusDays(1))
        }
    }

    "toEnclosingMonthRange()" {

        withClue("Date within the month of February in a non-leap year") {
            val date = MpLocalDate.parse("2023-02-15")
            val range = date.toEnclosingMonthRange()

            range shouldBeEqual MpClosedLocalDateRange(
                from = MpLocalDate.parse("2023-02-01"),
                to = MpLocalDate.parse("2023-02-28")
            )
        }

        withClue("Date within the month of February in a leap year") {
            val date = MpLocalDate.parse("2020-02-15")
            val range = date.toEnclosingMonthRange()

            range shouldBeEqual MpClosedLocalDateRange(
                from = MpLocalDate.parse("2020-02-01"),
                to = MpLocalDate.parse("2020-02-29")
            )
        }

        withClue("Date within the month of December") {
            val date = MpLocalDate.parse("2023-12-25")
            val range = date.toEnclosingMonthRange()

            range shouldBeEqual MpClosedLocalDateRange(
                from = MpLocalDate.parse("2023-12-01"),
                to = MpLocalDate.parse("2023-12-31")
            )
        }

        withClue("Date within the month of January") {
            val date = MpLocalDate.parse("2023-01-01")
            val range = date.toEnclosingMonthRange()

            range shouldBeEqual MpClosedLocalDateRange(
                from = MpLocalDate.parse("2023-01-01"),
                to = MpLocalDate.parse("2023-01-31")
            )
        }
    }

    "asDatePeriod for invalid range" {

        val invalid = MpClosedLocalDateRange(
            from = MpLocalDate.parse("2021-01-02"),
            to = MpLocalDate.parse("2020-01-01"),
        )

        invalid.numberOfDays shouldBe 0
        invalid.asDatePeriod shouldBe MpDatePeriod(days = 0)
    }

    "asDatePeriod for single day" {

        val singleDay = MpClosedLocalDateRange(
            from = MpLocalDate.parse("2021-01-01"),
            to = MpLocalDate.parse("2021-01-01"),
        )

        singleDay.numberOfDays shouldBe 1
        singleDay.asDatePeriod shouldBe MpDatePeriod(days = 1)
    }

    "asDatePeriod for valid ranges" {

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
            val range = start.toClosedRange(input)

            withClue("${range.from.formatDdMmmYyyy()}-${range.to.formatDdMmmYyyy()} must have period $input") {
                range.asDatePeriod shouldBe input
            }
        }
    }

    "numberOfDays" {

        val closedRangeExtraDay = 1

        withClue("for invalid range") {
            MpLocalDate.parse("2022-01-02")
                .toClosedRange(MpLocalDate.parse("2022-01-01"))
                .numberOfDays shouldBe 0
        }

        withClue("for same day") {
            MpLocalDate.parse("2022-03-27")
                .toClosedRange(MpLocalDate.parse("2022-03-27"))
                .numberOfDays shouldBe closedRangeExtraDay
        }

        withClue("for DST switch - one day") {
            MpLocalDate.parse("2022-03-27")
                .toClosedRange(MpLocalDate.parse("2022-03-28"))
                .numberOfDays shouldBe 1 + closedRangeExtraDay
        }

        withClue("for DST switch - one year") {
            MpLocalDate.parse("2022-03-27")
                .toClosedRange(MpLocalDate.parse("2023-03-27"))
                .numberOfDays shouldBe 365 + closedRangeExtraDay
        }

        withClue("with leap year") {
            MpLocalDate.parse("2020-01-01")
                .toClosedRange(MpLocalDate.parse("2021-01-01"))
                .numberOfDays shouldBe (365 + 1 + closedRangeExtraDay)
        }

        withClue("no leap year - two years, three months, four days") {
            MpLocalDate.parse("2021-01-01")
                .toClosedRange(MpLocalDate.parse("2023-04-05"))
                .numberOfDays shouldBe (365 + 365 + 31 + 28 + 31 + 4 + closedRangeExtraDay)
        }
    }

    "numberOfNights" {

        val closedRangeExtraDay = 1

        withClue("for invalid range") {
            MpLocalDate.parse("2022-01-02")
                .toClosedRange(MpLocalDate.parse("2022-01-01"))
                .numberOfNights shouldBe 0
        }

        withClue("for same day") {
            MpLocalDate.parse("2022-03-27")
                .toClosedRange(MpLocalDate.parse("2022-03-27"))
                .numberOfNights shouldBe 0
        }

        withClue("for DST switch - one day") {
            MpLocalDate.parse("2022-03-27")
                .toClosedRange(MpLocalDate.parse("2022-03-28"))
                .numberOfNights shouldBe closedRangeExtraDay
        }

        withClue("for DST switch - one year") {
            MpLocalDate.parse("2022-03-27")
                .toClosedRange(MpLocalDate.parse("2023-03-27"))
                .numberOfNights shouldBe (365 - 1) + closedRangeExtraDay
        }

        withClue("with leap year") {
            MpLocalDate.parse("2020-01-01")
                .toClosedRange(MpLocalDate.parse("2021-01-01"))
                .numberOfNights shouldBe (365 + closedRangeExtraDay)
        }

        withClue("no leap year - two years, three months, four days") {
            MpLocalDate.parse("2021-01-01")
                .toClosedRange(MpLocalDate.parse("2023-04-05"))
                .numberOfNights shouldBe (365 + 365 + 31 + 28 + 31 + 3 + closedRangeExtraDay)
        }
    }

    "toZonedTimeRange().fromMorningToEvening" {

        val range = MpLocalDate.parse("2020-01-01").toClosedRange(MpLocalDate.parse("2021-01-02"))
        val timezone = MpTimezone.of("Europe/Berlin")

        val zoned = range.toZonedTimeRange(timezone).fromMorningToEvening

        zoned.from shouldBe range.from.atStartOfDay(timezone)
        zoned.to shouldBe range.to.atStartOfDay(timezone).plus(1.days)
    }

    "toZonedTimeRange().fromHourToHour" {

        val range = MpLocalDate.parse("2020-01-01").toClosedRange(MpLocalDate.parse("2021-01-02"))
        val timezone = MpTimezone.of("Europe/Berlin")

        val zoned = range.toZonedTimeRange(timezone).fromHourToHour(
            fromHour = 15,
            toHour = 11,
        )

        zoned.from shouldBe range.from.atStartOfDay(timezone).plus(15.hours)
        zoned.to shouldBe range.to.atStartOfDay(timezone).plus(11.hours)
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

        zoned.to shouldBe range.to.atStartOfDay(timezone)
            .plus(21.hours).plus(22.minutes).plus(23.seconds).plus(24.milliseconds)
    }

    // Partial ////////////////////////////////////////////////////////////////////////////////////

    "Partial.empty" {
        val partial = MpClosedLocalDateRange.Partial.empty

        partial.from shouldBe null
        partial.to shouldBe null
    }

    "Partial.asValidRange returns valid range" {
        val from = MpLocalDate.parse("2024-01-01")
        val to = MpLocalDate.parse("2024-01-10")

        MpClosedLocalDateRange.Partial(from, to).asValidRange() shouldBe MpClosedLocalDateRange(from, to)
    }

    "Partial.asValidRange returns null for invalid or incomplete ranges" {
        val from = MpLocalDate.parse("2024-01-10")
        val to = MpLocalDate.parse("2024-01-01")

        MpClosedLocalDateRange.Partial(from, to).asValidRange() shouldBe null
        MpClosedLocalDateRange.Partial(from, null).asValidRange() shouldBe null
        MpClosedLocalDateRange.Partial(null, to).asValidRange() shouldBe null
        MpClosedLocalDateRange.Partial.empty.asValidRange() shouldBe null
    }

    // contains / intersects ///////////////////////////////////////////////////////////////////////

    "contains(date) within range" {
        val range = MpClosedLocalDateRange(
            from = MpLocalDate.parse("2024-01-01"),
            to = MpLocalDate.parse("2024-01-31"),
        )

        range.contains(MpLocalDate.parse("2024-01-01")) shouldBe true
        range.contains(MpLocalDate.parse("2024-01-15")) shouldBe true
        range.contains(MpLocalDate.parse("2024-01-31")) shouldBe true
        range.contains(MpLocalDate.parse("2023-12-31")) shouldBe false
        range.contains(MpLocalDate.parse("2024-02-01")) shouldBe false
    }

    "contains(other range)" {
        val outer = MpClosedLocalDateRange(
            from = MpLocalDate.parse("2024-01-01"),
            to = MpLocalDate.parse("2024-12-31"),
        )
        val inner = MpClosedLocalDateRange(
            from = MpLocalDate.parse("2024-03-01"),
            to = MpLocalDate.parse("2024-06-30"),
        )

        outer.contains(inner) shouldBe true
        inner.contains(outer) shouldBe false
        outer.contains(outer) shouldBe true
    }

    "intersects overlapping ranges" {
        val a = MpClosedLocalDateRange(
            from = MpLocalDate.parse("2024-01-01"),
            to = MpLocalDate.parse("2024-06-30"),
        )
        val b = MpClosedLocalDateRange(
            from = MpLocalDate.parse("2024-03-01"),
            to = MpLocalDate.parse("2024-09-30"),
        )

        a.intersects(b) shouldBe true
        b.intersects(a) shouldBe true
    }

    "intersects non-overlapping ranges" {
        val a = MpClosedLocalDateRange(
            from = MpLocalDate.parse("2024-01-01"),
            to = MpLocalDate.parse("2024-03-31"),
        )
        val b = MpClosedLocalDateRange(
            from = MpLocalDate.parse("2024-06-01"),
            to = MpLocalDate.parse("2024-09-30"),
        )

        a.intersects(b) shouldBe false
        b.intersects(a) shouldBe false
    }

    "intersects: a shared boundary day is a shared day; the next day is not (ULTRA-00343)" {
        val a = MpClosedLocalDateRange(MpLocalDate.of(2024, 1, 1), MpLocalDate.of(2024, 1, 5))
        val sharesDay = MpClosedLocalDateRange(MpLocalDate.of(2024, 1, 5), MpLocalDate.of(2024, 1, 9))
        val nextDay = MpClosedLocalDateRange(MpLocalDate.of(2024, 1, 6), MpLocalDate.of(2024, 1, 9))
        val oneDay = MpClosedLocalDateRange(MpLocalDate.of(2024, 1, 5), MpLocalDate.of(2024, 1, 5))
        val reversed = MpClosedLocalDateRange(MpLocalDate.of(2024, 1, 4), MpLocalDate.of(2024, 1, 2))

        a.intersects(sharesDay) shouldBe true
        sharesDay.intersects(a) shouldBe true
        a.intersects(nextDay) shouldBe false
        nextDay.intersects(a) shouldBe false
        a.intersects(oneDay) shouldBe true
        oneDay.intersects(a) shouldBe true
        a.intersects(reversed) shouldBe false
        reversed.intersects(a) shouldBe false
        // the same days through the half-open overload agreed already
        a.intersects(sharesDay.asOpenRange) shouldBe true
    }

    "intersects on the last date the platform has does not throw (ULTRA-00343)" {
        val last = MpLocalDate.of(999_999_999, 12, 31)
        val a = MpClosedLocalDateRange(last.minusDays(10), last)
        val b = MpClosedLocalDateRange(last, last)

        a.intersects(b) shouldBe true
        b.intersects(a) shouldBe true
        a.intersects(MpClosedLocalDateRange(last.minusDays(20), last.minusDays(11))) shouldBe false
    }

    "a range ending on the last date: predicates, lengths, the list and compareTo answer without converting (D7)" {
        val last = MpLocalDate.of(999_999_999, 12, 31)
        val range = MpClosedLocalDateRange(last.minusDays(9), last)

        range.isValid shouldBe true
        range.isNotValid shouldBe false
        range.contains(MpClosedLocalDateRange(last, last)) shouldBe true
        MpClosedLocalDateRange(last, last).contains(range) shouldBe false
        range.touches(MpClosedLocalDateRange(last, last)) shouldBe true
        MpClosedLocalDateRange(last.minusDays(20), last.minusDays(10)).isAdjacentTo(range) shouldBe true
        range.isAdjacentTo(MpClosedLocalDateRange(last.minusDays(20), last.minusDays(10))) shouldBe true
        range.numberOfDays shouldBe 10
        range.numberOfNights shouldBe 9
        range.asListOfDates().size shouldBe 10
        range.asListOfDates().last() shouldBe last
        (range.compareTo(MpDatePeriod(days = 9)) > 0) shouldBe true
        MpClosedLocalDateRange(last.minusDays(9), last.minusDays(1)).compareTo(MpDatePeriod(days = 9)) shouldBe 0
        (MpClosedLocalDateRange(last.minusDays(9), last.minusDays(2)).compareTo(MpDatePeriod(days = 9)) < 0) shouldBe
                true
        // from plus the period past the last date: the answer exists, so no throw (batch C review)
        range.compareTo(MpDatePeriod(days = 10)) shouldBe 0

        // the half-open range up to the last date, and the closed one through it: both directions
        val open = MpLocalDateRange(last.minusDays(5), last)
        open.intersects(range) shouldBe true
        range.intersects(open) shouldBe true
        open.intersects(MpClosedLocalDateRange(last, last)) shouldBe false
        MpClosedLocalDateRange(last, last).intersects(open) shouldBe false
    }

    "intersects across the two date types: the closed range includes its to, the half-open one does not" {
        fun day(n: Int) = MpLocalDate.of(2024, 1, 1).plusDays(n)
        fun open(a: Int, b: Int) = MpLocalDateRange(day(a), day(b))
        fun closed(a: Int, b: Int) = MpClosedLocalDateRange(day(a), day(b))

        open(4, 8).intersects(closed(2, 4)) shouldBe true
        open(4, 8).intersects(closed(7, 10)) shouldBe true
        open(4, 8).intersects(closed(8, 10)) shouldBe false
        open(4, 8).intersects(closed(1, 3)) shouldBe false
        open(4, 8).intersects(closed(6, 5)) shouldBe false
        open(4, 4).intersects(closed(2, 6)) shouldBe false

        closed(2, 4).intersects(open(4, 8)) shouldBe true
        closed(4, 8).intersects(open(8, 10)) shouldBe true
        closed(4, 8).intersects(open(9, 10)) shouldBe false
        closed(8, 10).intersects(open(4, 8)) shouldBe false
        closed(6, 5).intersects(open(4, 8)) shouldBe false
        closed(2, 6).intersects(open(4, 4)) shouldBe false
    }

    "compareTo(period) past the edges of the platform's dates answers instead of throwing (batch C review)" {
        val last = MpLocalDate.of(999_999_999, 12, 31)
        val first = MpLocalDate.of(-999_999_999, 1, 1)
        val december = MpLocalDate.of(999_999_999, 12, 1)

        fun sign(x: Int) = x.coerceIn(-1, 1)

        // days: from + 10 days is the day after the last date
        sign(MpClosedLocalDateRange(last.minusDays(9), last).compareTo(MpDatePeriod(days = 10))) shouldBe 0
        sign(MpClosedLocalDateRange(last.minusDays(9), last).compareTo(MpDatePeriod(days = 11))) shouldBe -1
        sign(MpLocalDateRange(last.minusDays(9), last).compareTo(MpDatePeriod(days = 10))) shouldBe -1
        sign(MpLocalDateRange(last.minusDays(9), last).compareTo(MpDatePeriod(days = 9))) shouldBe 0

        // months: 999999999-12-01 plus one month is the day after the last date
        sign(MpClosedLocalDateRange(december, last).compareTo(MpDatePeriod(months = 1))) shouldBe 0
        sign(MpLocalDateRange(december, last).compareTo(MpDatePeriod(months = 1))) shouldBe -1
        sign(MpLocalDateRange(december, last).compareTo(MpDatePeriod(months = 1, days = -1))) shouldBe 0
        sign(MpClosedLocalDateRange(december, last).compareTo(MpDatePeriod(months = 1, days = -1))) shouldBe 1

        // years far past every date
        sign(MpClosedLocalDateRange(december, last).compareTo(MpDatePeriod(years = 1))) shouldBe -1
        sign(MpLocalDateRange(first, last).compareTo(MpDatePeriod(years = Int.MAX_VALUE))) shouldBe -1
        val farButBack = MpDatePeriod(years = Int.MAX_VALUE, days = Int.MIN_VALUE)
        sign(MpLocalDateRange(first, last).compareTo(farButBack)) shouldBe -1

        // negative periods before the first date
        sign(MpLocalDateRange(first, first.plusDays(5)).compareTo(MpDatePeriod(months = -1))) shouldBe 1
        sign(MpClosedLocalDateRange(first, first).compareTo(MpDatePeriod(days = -5))) shouldBe 1
        sign(MpLocalDateRange(first, last).compareTo(MpDatePeriod(years = Int.MIN_VALUE))) shouldBe 1
    }

    "compareTo(period) gives the sign of comparing to with from.plus(period), month ends clamped as plus does" {
        val froms = listOf(
            MpLocalDate.of(2024, 1, 31), MpLocalDate.of(2024, 2, 29), MpLocalDate.of(2023, 3, 31),
            MpLocalDate.of(2000, 12, 31), MpLocalDate.of(-1, 2, 28), MpLocalDate.of(1900, 2, 28),
        )
        val periods = listOf(
            MpDatePeriod(months = 1), MpDatePeriod(years = 1), MpDatePeriod(years = 1, months = 1),
            MpDatePeriod(months = -1), MpDatePeriod(years = -1, months = 13, days = -3), MpDatePeriod(days = 40),
            MpDatePeriod(years = 4, months = -12, days = 1), MpDatePeriod(years = -100),
        )

        val wrong = froms.flatMap { from ->
            periods.flatMap { period ->
                val target = from.plus(period)

                (-2..2).mapNotNull { offset ->
                    val to = target.plusDays(offset)
                    val open = MpLocalDateRange(from, to).compareTo(period).coerceIn(-1, 1)
                    val closed = MpClosedLocalDateRange(from, to.minusDays(1)).compareTo(period).coerceIn(-1, 1)
                    val expected = to.compareTo(target).coerceIn(-1, 1)

                    if (open == expected && closed == expected) null else "$from + $period vs $to: $open / $closed"
                }
            }
        }

        wrong shouldBe emptyList()

        // the epoch day arithmetic agrees with kotlinx at both edges and in between
        listOf(
            MpLocalDate.of(-999_999_999, 1, 1), MpLocalDate.of(-1, 3, 1), MpLocalDate.of(0, 2, 29),
            MpLocalDate.of(1970, 1, 1), MpLocalDate.of(2024, 2, 29), MpLocalDate.of(999_999_999, 12, 31),
        ).forEach { date ->
            epochDayOfPlus(date, MpDatePeriod.Zero) shouldBe date.value.toEpochDays()
        }
        epochDayOfPlus(MpLocalDate.of(999_999_999, 12, 31), MpDatePeriod(days = 1)) shouldBe 365_241_780_472L
        epochDayOfPlus(MpLocalDate.of(-999_999_999, 1, 1), MpDatePeriod(days = -1)) shouldBe -365_243_219_163L
    }

    "a closed range ending on the last date merges and cuts without converting" {
        val last = MpLocalDate.of(999_999_999, 12, 31)
        val range = MpClosedLocalDateRange(last.minusDays(9), last)

        range.mergeWith(MpClosedLocalDateRange(last.minusDays(20), last.minusDays(10))) shouldBe
                listOf(MpClosedLocalDateRange(last.minusDays(20), last))
        range.cutAway(MpClosedLocalDateRange(last, last)) shouldBe
                listOf(MpClosedLocalDateRange(last.minusDays(9), last.minusDays(1)))
        range.cutAway(MpClosedLocalDateRange(last.minusDays(5), last.minusDays(5))) shouldBe listOf(
            MpClosedLocalDateRange(last.minusDays(9), last.minusDays(6)),
            MpClosedLocalDateRange(last.minusDays(4), last),
        )
    }

    "Partial.asValidRange on the last date gives the range (D7)" {
        val last = MpLocalDate.of(999_999_999, 12, 31)

        MpClosedLocalDateRange.Partial(last.minusDays(1), last).asValidRange() shouldBe
                MpClosedLocalDateRange(last.minusDays(1), last)
        MpClosedLocalDateRange.Partial(last, last).asValidRange() shouldBe MpClosedLocalDateRange(last, last)
    }

    "conversions that need a date the platform does not have throw: no correct answer exists" {
        val last = MpLocalDate.of(999_999_999, 12, 31)
        val first = MpLocalDate.of(-999_999_999, 1, 1)

        shouldThrow<DateTimeArithmeticException> { MpClosedLocalDateRange(last.minusDays(1), last).asOpenRange }
        shouldThrow<DateTimeArithmeticException> { MpClosedLocalDateRange.Partial(to = last).asOpenRange }
        shouldThrow<DateTimeArithmeticException> { MpLocalDateRange(first, first).asClosedRange }
        shouldThrow<DateTimeArithmeticException> { MpLocalDateRange.Partial(to = first).asClosedRange }

        // a day inside the edge still converts
        MpClosedLocalDateRange.Partial(to = last.minusDays(1)).asOpenRange shouldBe MpLocalDateRange.Partial(to = last)
        MpLocalDateRange.Partial(to = first.plusDays(1)).asClosedRange shouldBe
                MpClosedLocalDateRange.Partial(to = first)
    }

    "asListOfDates()" {

        withClue("Invalid range must return an empty list") {
            val start = MpLocalDate.parse("2020-01-02")
            val range = start.toClosedRange(start.minusDays(1))
            val list = range.asListOfDates()
            list.shouldBeEmpty()
            list shouldHaveSize range.numberOfDays
        }

        withClue("Range of a single day must return 1 date") {
            val start = MpLocalDate.parse("2020-01-02")
            val range = start.toClosedRange(start)
            val list = range.asListOfDates()
            list shouldHaveSize 1
            list shouldHaveSize range.numberOfDays
            list shouldBeEqual listOf(
                start,
            )
        }

        withClue("Range of more days must return the correct dates") {
            val start = MpLocalDate.parse("2020-01-02")
            val range = start.toClosedRange(start.plusDays(2))
            val list = range.asListOfDates()
            list shouldHaveSize 3
            list shouldHaveSize range.numberOfDays
            list shouldBeEqual listOf(
                start,
                start.plusDays(1),
                start.plusDays(2),
            )
        }
    }

    // cutAway /////////////////////////////////////////////////////////////////////////////////////

    "cutAway - all eaten up exactly" {
        val range = MpClosedLocalDateRange(
            from = MpLocalDate.parse("2024-03-01"),
            to = MpLocalDate.parse("2024-03-10"),
        )

        range.cutAway(range) shouldBe emptyList()
    }

    "cutAway - all eaten up surrounding" {
        val range = MpClosedLocalDateRange(
            from = MpLocalDate.parse("2024-03-01"),
            to = MpLocalDate.parse("2024-03-10"),
        )
        val other = MpClosedLocalDateRange(
            from = MpLocalDate.parse("2024-02-28"),
            to = MpLocalDate.parse("2024-03-12"),
        )

        range.cutAway(other) shouldBe emptyList()
    }

    "cutAway - in the middle" {
        val range = MpClosedLocalDateRange(
            from = MpLocalDate.parse("2024-03-01"),
            to = MpLocalDate.parse("2024-03-10"),
        )
        val other = MpClosedLocalDateRange(
            from = MpLocalDate.parse("2024-03-04"),
            to = MpLocalDate.parse("2024-03-06"),
        )

        val result = range.cutAway(other)

        result shouldHaveSize 2
        result[0].from shouldBe MpLocalDate.parse("2024-03-01")
        result[0].to shouldBe MpLocalDate.parse("2024-03-03")
        result[1].from shouldBe MpLocalDate.parse("2024-03-07")
        result[1].to shouldBe MpLocalDate.parse("2024-03-10")
    }

    "cutAway - on the left side" {
        val range = MpClosedLocalDateRange(
            from = MpLocalDate.parse("2024-03-01"),
            to = MpLocalDate.parse("2024-03-10"),
        )
        val other = MpClosedLocalDateRange(
            from = MpLocalDate.parse("2024-02-28"),
            to = MpLocalDate.parse("2024-03-04"),
        )

        val result = range.cutAway(other)

        result shouldHaveSize 1
        result[0].from shouldBe MpLocalDate.parse("2024-03-05")
        result[0].to shouldBe MpLocalDate.parse("2024-03-10")
    }

    "cutAway - on the right side" {
        val range = MpClosedLocalDateRange(
            from = MpLocalDate.parse("2024-03-01"),
            to = MpLocalDate.parse("2024-03-10"),
        )
        val other = MpClosedLocalDateRange(
            from = MpLocalDate.parse("2024-03-07"),
            to = MpLocalDate.parse("2024-03-15"),
        )

        val result = range.cutAway(other)

        result shouldHaveSize 1
        result[0].from shouldBe MpLocalDate.parse("2024-03-01")
        result[0].to shouldBe MpLocalDate.parse("2024-03-06")
    }

    "cutAway - no overlap" {
        val range = MpClosedLocalDateRange(
            from = MpLocalDate.parse("2024-03-01"),
            to = MpLocalDate.parse("2024-03-10"),
        )
        val other = MpClosedLocalDateRange(
            from = MpLocalDate.parse("2024-04-01"),
            to = MpLocalDate.parse("2024-04-10"),
        )

        range.cutAway(other) shouldBe listOf(range)
    }

    // intersects with open range //////////////////////////////////////////////////////////////////

    "intersects(MpLocalDateRange) - overlapping" {
        val closed = MpClosedLocalDateRange(
            from = MpLocalDate.parse("2024-01-01"),
            to = MpLocalDate.parse("2024-06-30"),
        )
        val open = MpLocalDateRange(
            from = MpLocalDate.parse("2024-03-01"),
            to = MpLocalDate.parse("2024-09-30"),
        )

        closed.intersects(open) shouldBe true
    }

    "intersects(MpLocalDateRange) - non-overlapping" {
        val closed = MpClosedLocalDateRange(
            from = MpLocalDate.parse("2024-01-01"),
            to = MpLocalDate.parse("2024-03-31"),
        )
        val open = MpLocalDateRange(
            from = MpLocalDate.parse("2024-06-01"),
            to = MpLocalDate.parse("2024-09-30"),
        )

        closed.intersects(open) shouldBe false
    }

    // asPartialRange //////////////////////////////////////////////////////////////////////////////

    "asPartialRange converts to Partial with same from and to" {
        val from = MpLocalDate.parse("2024-01-01")
        val to = MpLocalDate.parse("2024-12-31")
        val range = MpClosedLocalDateRange(from, to)

        val partial = range.asPartialRange()

        partial.from shouldBe from
        partial.to shouldBe to
    }

    // endingAt / beginningAt /////////////////////////////////////////////////////////////////////

    "endingAt gives the Partial up to the given date, without a start" {
        val to = MpLocalDate.parse("2024-06-15")
        val range = MpClosedLocalDateRange.endingAt(to)

        range shouldBe MpClosedLocalDateRange.Partial(from = null, to = to)
    }

    "beginningAt gives the Partial from the given date on, without an end" {
        val from = MpLocalDate.parse("2024-06-15")
        val range = MpClosedLocalDateRange.beginningAt(from)

        range shouldBe MpClosedLocalDateRange.Partial(from = from, to = null)
    }

    // hasStart / hasEnd / isNotOpen (on the Partial) / isNotValid /////////////////////////////////

    "hasStart is false for forever, true when from is set" {
        MpClosedLocalDateRange.forever.hasStart.shouldBeFalse()

        MpClosedLocalDateRange(
            from = MpLocalDate.parse("2024-01-01"),
            to = MpLocalDate.parse("2024-12-31"),
        ).asPartialRange().hasStart.shouldBeTrue()
    }

    "hasEnd is false for forever, true when to is set" {
        MpClosedLocalDateRange.forever.hasEnd.shouldBeFalse()

        MpClosedLocalDateRange(
            from = MpLocalDate.parse("2024-01-01"),
            to = MpLocalDate.parse("2024-12-31"),
        ).asPartialRange().hasEnd.shouldBeTrue()
    }

    "isNotOpen is true when both boundaries are set" {
        MpClosedLocalDateRange(
            from = MpLocalDate.parse("2024-01-01"),
            to = MpLocalDate.parse("2024-12-31"),
        ).asPartialRange().isNotOpen.shouldBeTrue()

        MpClosedLocalDateRange.forever.isNotOpen.shouldBeFalse()
    }

    "isNotValid is true when from is after to" {
        MpClosedLocalDateRange(
            from = MpLocalDate.parse("2024-12-31"),
            to = MpLocalDate.parse("2024-01-01"),
        ).isNotValid.shouldBeTrue()

        MpClosedLocalDateRange(
            from = MpLocalDate.parse("2024-01-01"),
            to = MpLocalDate.parse("2024-12-31"),
        ).isNotValid.shouldBeFalse()
    }

    // isAdjacentTo ////////////////////////////////////////////////////////////////////////////////

    "isAdjacentTo - adjacent ranges" {
        val a = MpClosedLocalDateRange(
            from = MpLocalDate.parse("2024-01-01"),
            to = MpLocalDate.parse("2024-01-10"),
        )
        val b = MpClosedLocalDateRange(
            from = MpLocalDate.parse("2024-01-11"),
            to = MpLocalDate.parse("2024-01-20"),
        )

        a.touches(b).shouldBeTrue()
    }

    "isAdjacentTo - non-adjacent ranges" {
        val a = MpClosedLocalDateRange(
            from = MpLocalDate.parse("2024-01-01"),
            to = MpLocalDate.parse("2024-01-10"),
        )
        val b = MpClosedLocalDateRange(
            from = MpLocalDate.parse("2024-01-15"),
            to = MpLocalDate.parse("2024-01-20"),
        )

        a.isAdjacentTo(b).shouldBeFalse()
    }

    // mergeWith ///////////////////////////////////////////////////////////////////////////////////

    "mergeWith - overlapping ranges" {
        val a = MpClosedLocalDateRange(
            from = MpLocalDate.parse("2024-01-01"),
            to = MpLocalDate.parse("2024-01-15"),
        )
        val b = MpClosedLocalDateRange(
            from = MpLocalDate.parse("2024-01-10"),
            to = MpLocalDate.parse("2024-01-25"),
        )

        val result = a.mergeWith(b)
        result shouldHaveSize 1
        result[0].from shouldBe MpLocalDate.parse("2024-01-01")
        result[0].to shouldBe MpLocalDate.parse("2024-01-25")
    }

    "mergeWith - non-touching ranges returns both sorted" {
        val a = MpClosedLocalDateRange(
            from = MpLocalDate.parse("2024-03-01"),
            to = MpLocalDate.parse("2024-03-10"),
        )
        val b = MpClosedLocalDateRange(
            from = MpLocalDate.parse("2024-01-01"),
            to = MpLocalDate.parse("2024-01-10"),
        )

        val result = a.mergeWith(b)
        result shouldHaveSize 2
        result[0].from shouldBe MpLocalDate.parse("2024-01-01")
        result[1].from shouldBe MpLocalDate.parse("2024-03-01")
    }
})
