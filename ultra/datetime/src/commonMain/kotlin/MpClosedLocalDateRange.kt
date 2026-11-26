package io.peekandpoke.ultra.datetime

import io.peekandpoke.ultra.common.ComparableTo
import io.peekandpoke.ultra.common.ComputedList
import kotlinx.serialization.Serializable
import kotlin.math.max

@Serializable
data class MpClosedLocalDateRange(
    val from: MpLocalDate,
    val to: MpLocalDate,
) : ComparableTo<MpDatePeriod> {
    companion object {
        /** The range without a start and without an end: the [Partial] without ends, equal to [Partial.empty]. */
        val forever: Partial = Partial()

        /**
         * Creates a range for the given [from] and [to].
         */
        fun of(from: MpLocalDate, to: MpLocalDate): MpClosedLocalDateRange =
            MpClosedLocalDateRange(from = from, to = to)

        /** The [Partial] up to [to] (included), without a start. */
        fun endingAt(to: MpLocalDate): Partial = Partial(to = to)

        /** The [Partial] from [from] on, without an end. */
        fun beginningAt(from: MpLocalDate): Partial = Partial(from = from)
    }

    /**
     * A range whose ends may be missing, `[from, to]`: a null [from] has no start, a null [to] no end.
     *
     * The queries read null as unbounded and include [to]; ends in the wrong order contain and intersect nothing. A
     * form that needs both ends uses [asValidRange].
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

        /** False when both ends are set and [from] is after [to]. */
        private val isInOrder: Boolean get() = from == null || to == null || from <= to

        /**
         * The same days as a half-open range, ending the day after [to]; a null end stays null. Throws a
         * `DateTimeArithmeticException` when [to] is the last date the platform has: there is no day after it.
         */
        val asOpenRange: MpLocalDateRange.Partial
            get() = MpLocalDateRange.Partial(from = from, to = to?.plusDays(1))

        fun asValidRange(): MpClosedLocalDateRange? = when (from != null && to != null) {
            true -> MpClosedLocalDateRange(from = from, to = to).takeIf { it.isValid }
            false -> null
        }

        /** True when [date] is between [from] and [to], both included. */
        fun contains(date: MpLocalDate): Boolean {
            return isInOrder && (from == null || from <= date) && (to == null || date <= to)
        }

        /** True when [other], in order, lies within this one. */
        fun contains(other: MpClosedLocalDateRange): Boolean {
            return isInOrder && other.from <= other.to &&
                    (from == null || from <= other.from) && (to == null || other.to <= to)
        }

        /** True when [other] lies within this one; a null end of [other] lies only within a null end. */
        fun contains(other: Partial): Boolean {
            return isInOrder && other.isInOrder &&
                    (from == null || (other.from != null && from <= other.from)) &&
                    (to == null || (other.to != null && other.to <= to))
        }

        /** True when both share a day, a shared boundary day included. */
        fun intersects(other: MpClosedLocalDateRange): Boolean {
            return isInOrder && other.from <= other.to &&
                    (from == null || from <= other.to) && (to == null || other.from <= to)
        }

        /** True when both share a day, a shared boundary day included. */
        fun intersects(other: Partial): Boolean {
            return isInOrder && other.isInOrder &&
                    (from == null || other.to == null || from <= other.to) &&
                    (other.from == null || to == null || other.from <= to)
        }
    }

    /**
     * The same days as a half-open range, ending the day after [to]. Throws a `DateTimeArithmeticException` when [to]
     * is the last date the platform has: there is no day after it.
     */
    val asOpenRange: MpLocalDateRange by lazy {
        MpLocalDateRange(from = from, to = to.plusDays(1))
    }

    /** The period from [from] to the day after [to]; built through [asOpenRange], so it throws on the last date. */
    val asDatePeriod: MpDatePeriod by lazy { asOpenRange.asDatePeriod }

    /**
     * The calendar days from [from] to [to], both included; 0 when the range is not valid. At most [Int.MAX_VALUE]: a
     * longer span (about 5.9 million years) counts as [Int.MAX_VALUE].
     */
    val numberOfDays: Int
        get() = if (isNotValid) 0 else (daysBetween(from, to) + 1).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

    /** One less than [numberOfDays], never below 0. */
    val numberOfNights: Int get() = max(0, numberOfDays - 1)

    /** The range is valid when [from] is not after [to]; `from == to` is one day. */
    val isValid: Boolean get() = from <= to

    val isNotValid: Boolean get() = !isValid

    fun asPartialRange(): Partial {
        return Partial(from = from, to = to)
    }

    /**
     * The dates of this range as a lazy view, see [MpLocalDateRange.asListOfDates]: [numberOfDays] dates, so at most
     * [Int.MAX_VALUE]; an invalid range gives an empty list. With user input, check `size` (or [numberOfDays]) before
     * `map` or `toList()`, which build every date.
     */
    fun asListOfDates(): List<MpLocalDate> {
        if (isNotValid) {
            return emptyList()
        }

        return ComputedList(numberOfDays) { index -> from.plusDays(index) }
    }

    /**
     * Compares the day after [to] with [from] plus the period, by calendar day: also where either lies past the dates
     * the platform has, so it never throws.
     */
    override fun compareTo(other: MpDatePeriod): Int {
        return (to.value.toEpochDays() + 1).compareTo(epochDayOfPlus(from, other))
    }

    fun toZonedTimeRange(timezone: MpTimezone) = DateTimeRangeConverter(
        timezone = timezone,
        from = from,
        to = to,
    )

    fun contains(date: MpLocalDate): Boolean {
        return date in from..to
    }

    fun contains(other: MpClosedLocalDateRange): Boolean {
        return (isValid && other.isValid) &&
                (from <= other.from && to >= other.to)
    }

    /** True when both are in order and share a day, a shared boundary day included (ULTRA-00343). */
    fun intersects(other: MpClosedLocalDateRange): Boolean {
        // on the inclusive ends directly: asOpenRange cannot add a day to the last date the platform has
        return from <= to && other.from <= other.to && other.from <= to && from <= other.to
    }

    /** True when both are in order and share a day; on the ends directly, the half-open [other] without its [to]. */
    fun intersects(other: MpLocalDateRange): Boolean {
        return from <= to && other.isValid && other.from <= to && from < other.to
    }

    /**
     * Returns `true` when this range touches or overlaps the [other] range.
     *
     * In other words, returns `true` when the union of both ranges is contiguous (has no gap): they share a day, or one
     * ends the day before the other begins. A range with [from] after [to] touches nothing.
     */
    fun touches(other: MpClosedLocalDateRange): Boolean {
        return from <= to && other.from <= other.to &&
                daysBetween(other.from, to) >= -1 && daysBetween(from, other.to) >= -1
    }

    /**
     * Returns `true` when this range is adjacent to the [other] range without overlapping.
     *
     * Two valid ranges are adjacent when one ends the day before the other begins; a reversed range never is.
     */
    fun isAdjacentTo(other: MpClosedLocalDateRange): Boolean {
        return from <= to && other.from <= other.to &&
                (daysBetween(to, other.from) == 1L || daysBetween(other.to, from) == 1L)
    }

    /**
     * Merges this range with the [other] one, by taking the minimal [from] and the maximal [to].
     *
     * If the ranges do not touch (see [touches]), returns both ranges sorted by [from].
     */
    fun mergeWith(other: MpClosedLocalDateRange): List<MpClosedLocalDateRange> = when {
        touches(other) -> listOf(
            MpClosedLocalDateRange(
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
     *
     * A reversed range on either side gives this range unchanged. A piece ends the day before [other] begins or begins
     * the day after it ends; such a day always lies inside this range, so no day past the platform's dates is built.
     */
    fun cutAway(other: MpClosedLocalDateRange): List<MpClosedLocalDateRange> {
        return when {
            from > to || other.from > other.to -> listOf(this)

            // all eaten up
            other.from <= from && to <= other.to -> emptyList()

            // the other one is inside and cuts the range into two pieces
            from < other.from && other.to < to -> listOf(
                MpClosedLocalDateRange(from = from, to = other.from.minusDays(1)),
                MpClosedLocalDateRange(from = other.to.plusDays(1), to = to),
            )

            // eating away on the right side
            other.from <= to && to <= other.to -> listOf(
                MpClosedLocalDateRange(from = from, to = other.from.minusDays(1)),
            )

            // eating away on the left side
            other.from <= from && from <= other.to -> listOf(
                MpClosedLocalDateRange(from = other.to.plusDays(1), to = to),
            )

            // Nothing happened
            else -> listOf(this)
        }
    }
}
