package io.peekandpoke.ultra.datetime

import io.peekandpoke.ultra.common.ComparableTo
import kotlinx.serialization.Serializable

@Serializable
data class MpClosedLocalDateRange(
    val from: MpLocalDate,
    val to: MpLocalDate,
) : ComparableTo<MpDatePeriod> {
    companion object {
        /**
         * A range from [MpLocalDate.Genesis] until [MpLocalDate.Doomsday]
         */
        val forever: MpClosedLocalDateRange =
            MpClosedLocalDateRange(MpLocalDate.Genesis, MpLocalDate.Doomsday)

        /**
         * Creates a range for the given [from] and [to].
         */
        fun of(from: MpLocalDate, to: MpLocalDate): MpClosedLocalDateRange =
            MpClosedLocalDateRange(from = from, to = to)

        /**
         * Creates a range from [MpLocalDate.Genesis] until including [to]
         */
        fun endingAt(to: MpLocalDate): MpClosedLocalDateRange =
            MpClosedLocalDateRange(from = forever.from, to = to)

        /**
         * Creates a DateRange from including [from] until [MpLocalDate.Doomsday]
         */
        fun beginningAt(from: MpLocalDate): MpClosedLocalDateRange =
            MpClosedLocalDateRange(from = from, to = forever.to)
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

        /** The same days as a half-open range, ending the day after [to]; a null end stays null. */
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

    val asOpenRange: MpLocalDateRange by lazy {
        MpLocalDateRange(from = from, to = to.plusDays(1))
    }

    val asDatePeriod: MpDatePeriod by lazy { asOpenRange.asDatePeriod }

    /** The number of days, counted up to Doomsday, see [MpLocalDateRange.numberOfDays]. */
    val numberOfDays: Int by lazy { asOpenRange.numberOfDays }

    val numberOfNights: Int by lazy { asOpenRange.numberOfNights }

    val hasStart: Boolean get() = asOpenRange.hasStart

    val hasEnd: Boolean get() = asOpenRange.hasEnd

    val isOpen: Boolean get() = asOpenRange.isOpen

    val isNotOpen: Boolean get() = !isOpen

    val isValid: Boolean get() = asOpenRange.isValid

    val isNotValid: Boolean get() = !isValid

    fun asPartialRange(): Partial {
        return Partial(from = from, to = to)
    }

    /** The dates of this range as a lazy view, see [MpLocalDateRange.asListOfDates]. */
    fun asListOfDates(): List<MpLocalDate> = asOpenRange.asListOfDates()

    override fun compareTo(other: MpDatePeriod): Int {
        return asOpenRange.compareTo(other)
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

    fun intersects(other: MpLocalDateRange): Boolean {
        return asOpenRange.intersects(other)
    }

    /**
     * Returns `true` when this range touches or overlaps the [other] range.
     *
     * In other words, returns `true` when the union of both ranges is contiguous (has no gap).
     */
    fun touches(other: MpClosedLocalDateRange): Boolean {
        return asOpenRange.touches(other.asOpenRange)
    }

    /**
     * Returns `true` when this range is adjacent to the [other] range without overlapping.
     *
     * Two ranges are adjacent when one ends exactly where the other begins (the day after the last).
     */
    fun isAdjacentTo(other: MpClosedLocalDateRange): Boolean {
        return asOpenRange.isAdjacentTo(other.asOpenRange)
    }

    /**
     * Merges this range with the [other] one, by taking the minimal [from] and the maximal [to].
     *
     * If the ranges do not touch, returns both ranges sorted by [from].
     */
    fun mergeWith(other: MpClosedLocalDateRange): List<MpClosedLocalDateRange> {
        return asOpenRange.mergeWith(other.asOpenRange).map { it.asClosedRange }
    }

    /**
     * Cuts [other] from this range.
     *
     * Results in:
     * 1. An empty list, when other fully covers this range.
     * 2. A list with one entry, when other cuts at the left or the right side only.
     * 3. A list with two entries, when other lies in between this range.
     */
    fun cutAway(other: MpClosedLocalDateRange): List<MpClosedLocalDateRange> {
        return asOpenRange.cutAway(other.asOpenRange).map { it.asClosedRange }
    }
}
