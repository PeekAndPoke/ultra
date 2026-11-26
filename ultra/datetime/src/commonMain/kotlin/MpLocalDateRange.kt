package io.peekandpoke.ultra.datetime

import io.peekandpoke.ultra.common.ComparableTo
import io.peekandpoke.ultra.common.ComputedList
import kotlinx.datetime.DateTimeUnit
import kotlinx.serialization.Serializable
import kotlin.math.max

@Serializable
data class MpLocalDateRange(
    val from: MpLocalDate,
    val to: MpLocalDate,
) : ComparableTo<MpDatePeriod> {
    companion object {
        /** The range without a start and without an end: the [Partial] without ends, equal to [Partial.empty]. */
        val forever: Partial = Partial()

        /**
         * Creates a range for the given [from] and [to].
         */
        fun of(from: MpLocalDate, to: MpLocalDate): MpLocalDateRange = MpLocalDateRange(from = from, to = to)

        /** The [Partial] up to [to] (excluded), without a start. */
        fun endingAt(to: MpLocalDate): Partial = Partial(to = to)

        /** The [Partial] from [from] on, without an end. */
        fun beginningAt(from: MpLocalDate): Partial = Partial(from = from)
    }

    /**
     * A range whose ends may be missing, `[from, to)`: a null [from] has no start, a null [to] no end.
     *
     * The queries read null as unbounded; ends in the wrong order or equal contain and intersect nothing. A form that
     * needs both ends uses [asValidRange].
     */
    @Serializable
    data class Partial(
        val from: MpLocalDate? = null,
        val to: MpLocalDate? = null,
    ) {
        companion object {
            val empty = Partial(from = null, to = null)
        }

        /** True when [from] is set. */
        val hasStart: Boolean get() = from != null

        /** True when [to] is set. */
        val hasEnd: Boolean get() = to != null

        /** True when an end is missing. */
        val isOpen: Boolean get() = from == null || to == null

        /** True when both ends are set. */
        val isNotOpen: Boolean get() = !isOpen

        /** False when both ends are set and [from] is not before [to]. */
        private val isInOrder: Boolean get() = from == null || to == null || from < to

        /**
         * The same days as a closed range, ending the day before [to]; a null end stays null. Throws a
         * `DateTimeArithmeticException` when [to] is the first date the platform has: no closed range can end before
         * it.
         */
        val asClosedRange: MpClosedLocalDateRange.Partial
            get() = MpClosedLocalDateRange.Partial(from = from, to = to?.minusDays(1))

        fun asValidRange(): MpLocalDateRange? = when (from != null && to != null) {
            true -> MpLocalDateRange(from = from, to = to).takeIf { it.isValid }
            false -> null
        }

        /** True when [date] is at or after [from] and before [to]. */
        fun contains(date: MpLocalDate): Boolean {
            return isInOrder && (from == null || from <= date) && (to == null || date < to)
        }

        /** True when the valid [other] range lies within this one. */
        fun contains(other: MpLocalDateRange): Boolean {
            return isInOrder && other.isValid &&
                    (from == null || from <= other.from) && (to == null || other.to <= to)
        }

        /** True when [other] lies within this one; a null end of [other] lies only within a null end. */
        fun contains(other: Partial): Boolean {
            return isInOrder && other.isInOrder &&
                    (from == null || (other.from != null && from <= other.from)) &&
                    (to == null || (other.to != null && other.to <= to))
        }

        /** True when both share a day; a shared boundary is not enough. */
        fun intersects(other: MpLocalDateRange): Boolean {
            return isInOrder && other.isValid &&
                    (from == null || from < other.to) && (to == null || other.from < to)
        }

        /** True when both share a day; a shared boundary is not enough. */
        fun intersects(other: Partial): Boolean {
            return isInOrder && other.isInOrder &&
                    (from == null || other.to == null || from < other.to) &&
                    (other.from == null || to == null || other.from < to)
        }
    }

    /**
     * The same days as a closed range, ending the day before [to]. Throws a `DateTimeArithmeticException` when [to] is
     * the first date the platform has: no closed range can end before it.
     */
    val asClosedRange: MpClosedLocalDateRange by lazy {
        MpClosedLocalDateRange(from = from, to = to.minusDays(1))
    }

    val asDatePeriod: MpDatePeriod by lazy {
        if (isNotValid) {
            return@lazy MpDatePeriod.Zero
        }

        var years = 0
        var months = 0
        var days = 0

        var current = from

        val items = listOf(
            DateTimeUnit.YEAR to { ++years },
            DateTimeUnit.MONTH to { ++months },
            DateTimeUnit.DAY to { ++days },
        )

        items.forEach { (unit, action) ->
            while (true) {
                val next = current.plus(unit)

                if (next <= to) {
                    action()
                    current = next
                } else {
                    break
                }
            }
        }

        MpDatePeriod(years = years, months = months, days = days)
    }

    /**
     * The calendar days from [from] up to [to] (excluded); 0 when the range is not valid. At most [Int.MAX_VALUE]: a
     * longer span (about 5.9 million years) counts as [Int.MAX_VALUE].
     */
    val numberOfDays: Int
        get() = if (isNotValid) 0 else daysBetween(from, to).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

    /** One less than [numberOfDays], never below 0. */
    val numberOfNights: Int get() = max(0, numberOfDays - 1)

    val isValid: Boolean get() = from < to

    val isNotValid: Boolean get() = !isValid

    fun asPartialRange(): Partial {
        return Partial(from = from, to = to)
    }

    /**
     * The dates of this range as a lazy view ([ComputedList]): each date is computed when read, nothing is stored.
     *
     * - Cheap whatever the length (even for millions of years): `size`, `get`, `first`, `last` and iteration.
     * - `toList()`, `map`, `filter` and the like build a real list of every date. With user input, check `size` (or
     *   [numberOfDays]) before them: a range can ask for up to [Int.MAX_VALUE] dates.
     * - Reads compute again: equal dates, not the same instances. Read-only.
     * - Its length is [numberOfDays], so at most [Int.MAX_VALUE] dates; an invalid range gives an empty list.
     */
    fun asListOfDates(): List<MpLocalDate> {
        if (isNotValid) {
            return emptyList()
        }

        return ComputedList(numberOfDays) { index -> from.plusDays(index) }
    }

    /**
     * Compares [to] with [from] plus the period, by calendar day: also where that day lies past the dates the platform
     * has, so it never throws.
     */
    override fun compareTo(other: MpDatePeriod): Int {
        return to.value.toEpochDays().compareTo(epochDayOfPlus(from, other))
    }

    fun toZonedTimeRange(timezone: MpTimezone) = DateTimeRangeConverter(
        timezone = timezone,
        from = from,
        to = to.minusDays(1),
    )

    fun contains(date: MpLocalDate): Boolean {
        return date in from..<to
    }

    /**
     * Checks if this range fully contains the [other] range.
     */
    fun contains(other: MpLocalDateRange): Boolean {
        return (isValid && other.isValid) &&
                (from <= other.from && to >= other.to)
    }

    fun intersects(other: MpLocalDateRange): Boolean {
        return (isValid && other.isValid) && (
                (other.from in from..<to) ||
                        (other.to > from && other.to <= to) ||
                        contains(other) ||
                        other.contains(this)
                )
    }

    /** True when both are in order and share a day; on the ends directly, the closed [other] including its [to]. */
    fun intersects(other: MpClosedLocalDateRange): Boolean {
        return isValid && other.from <= other.to && other.from < to && from <= other.to
    }

    /**
     * Returns `true` when this range touches or overlaps the [other] range.
     *
     * In other words, returns `true` when the union of both ranges is contiguous (has no gap). An empty range touches
     * as a point; a range with [from] after [to] touches nothing.
     */
    fun touches(other: MpLocalDateRange): Boolean {
        return from <= to && other.from <= other.to && to >= other.from && from <= other.to
    }

    /**
     * Returns `true` when this range is adjacent to the [other] range without overlapping.
     *
     * Two valid ranges are adjacent when one ends exactly where the other begins; an empty or reversed range never is.
     */
    fun isAdjacentTo(other: MpLocalDateRange): Boolean {
        return isValid && other.isValid && (to == other.from || other.to == from)
    }

    /**
     * Merges this range with the [other] one, by taking the minimal [from] and the maximal [to].
     *
     * If the ranges do not touch (see [touches]), returns both ranges sorted by [from].
     */
    fun mergeWith(other: MpLocalDateRange): List<MpLocalDateRange> = when {
        touches(other) -> listOf(
            MpLocalDateRange(
                from = minOf(from, other.from),
                to = maxOf(to, other.to),
            )
        )

        else -> listOf(this, other).sortedBy { it.from }
    }

    /**
     * Cuts [other] from this range.
     *
     * Results in:
     * 1. An empty list, when other fully covers this range.
     * 2. A list with one entry, when other cuts at the left or the right side only.
     * 3. A list with two entries, when other lies in between this range.
     */
    fun cutAway(other: MpLocalDateRange): List<MpLocalDateRange> {
        return when {
            this.isNotValid || other.isNotValid -> listOf(this)

            // all eaten up
            other.from <= from && to <= other.to -> emptyList()

            // the other one is inside and cuts the range into two pieces
            from < other.from && other.to < to -> listOf(
                MpLocalDateRange(from = from, to = other.from),
                MpLocalDateRange(from = other.to, to = to),
            )

            // eating away on the right side
            other.from < to && to <= other.to -> listOf(
                MpLocalDateRange(from = from, to = other.from),
            )

            // eating away on the left side
            other.from <= from && from < other.to -> listOf(
                MpLocalDateRange(from = other.to, to = to),
            )

            // Nothing happened
            else -> listOf(this)
        }
    }
}

/** The calendar days from [from] to [to]: negative when [to] lies before [from]. */
internal fun daysBetween(from: MpLocalDate, to: MpLocalDate): Long {
    return to.value.toEpochDays() - from.value.toEpochDays()
}

/**
 * The epoch day of [from] plus [period] as [MpLocalDate.plus] counts it (the years, then the months, each keeping the
 * day within its month, then the days), also where that day lies past the dates the platform has.
 */
internal fun epochDayOfPlus(from: MpLocalDate, period: MpTemporalPeriod): Long {
    var year = from.year.toLong()
    var month = from.monthNumber
    var day = from.day

    for (months in longArrayOf(period.years * 12L, period.months.toLong())) {
        val index = year * 12 + (month - 1) + months

        year = index.floorDiv(12L)
        month = index.mod(12L).toInt() + 1
        day = minOf(day, daysInMonth(year, month))
    }

    return epochDayOf(year, month, day) + period.days
}

/** The days from 1970-01-01 to the given date of the proleptic Gregorian calendar, for any year (days from civil). */
private fun epochDayOf(year: Long, month: Int, day: Int): Long {
    val y = if (month <= 2) year - 1 else year
    val era = y.floorDiv(400L)
    val yearOfEra = y - era * 400
    val dayOfYear = (153 * ((month + 9) % 12) + 2) / 5 + day - 1
    val dayOfEra = yearOfEra * 365 + yearOfEra / 4 - yearOfEra / 100 + dayOfYear

    return era * 146_097 + dayOfEra - 719_468
}
