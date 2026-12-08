package io.peekandpoke.ultra.datetime

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.TimeZone
import kotlinx.serialization.Serializable
import kotlin.time.Duration
import kotlin.time.Duration.Companion.nanoseconds

@Suppress("Detekt:TooManyFunctions")
@Serializable
data class MpInstantRange(
    val from: MpInstant,
    val to: MpInstant
) {
    companion object {
        /** The range without a start and without an end: the [Partial] without ends, equal to [Partial.empty]. */
        val forever: Partial = Partial()

        /**
         * Creates an [MpInstantRange] starting at [from] with the given [duration].
         */
        fun of(from: MpInstant, duration: Duration): MpInstantRange = MpInstantRange(
            from = from,
            to = from.plus(duration),
        )

        /** The [Partial] from [from] on, without an end. */
        fun beginningAt(from: MpInstant): Partial = Partial(from = from)

        /** The [Partial] up to [to], without a start. */
        fun endingAt(to: MpInstant): Partial = Partial(to = to)
    }

    /**
     * A range whose ends may be missing, `[from, to)`: a null [from] has no start, a null [to] no end.
     *
     * The queries read null as unbounded; ends in the wrong order or equal contain and intersect nothing. A form that
     * needs both ends uses [asValidRange].
     */
    @Serializable
    data class Partial(
        val from: MpInstant? = null,
        val to: MpInstant? = null,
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

        fun asValidRange(): MpInstantRange? = when (from != null && to != null) {
            true -> MpInstantRange(from = from, to = to).takeIf { it.isValid }
            false -> null
        }

        /**
         * The closed date range in [timezone] that this half-open range touches: [to] is excluded, so the last date is
         * that of the last instant before [to] (an end at midnight ends on the day before). A null end stays null.
         * An empty or reversed range gives an invalid closed range, 0 days: it ends the day before [from]'s date, so
         * it throws `DateTimeArithmeticException` when [from] is on the platform's first date.
         */
        fun asDateRange(timezone: MpTimezone): MpClosedLocalDateRange.Partial {
            val fromDate = from?.toLocalDate(timezone)

            val toDate = when {
                to == null -> null
                fromDate != null && !isInOrder -> fromDate.minusDays(1)
                else -> to.lastInstantBefore().toLocalDate(timezone)
            }

            return MpClosedLocalDateRange.Partial(from = fromDate, to = toDate)
        }

        /** Converts into an [MpZonedDateTimeRange.Partial] at the given [timezone]; a null end stays null. */
        fun atZone(timezone: TimeZone): MpZonedDateTimeRange.Partial = atZone(timezone.mp)

        /** Converts into an [MpZonedDateTimeRange.Partial] at the given [timezone]; a null end stays null. */
        fun atZone(timezone: MpTimezone): MpZonedDateTimeRange.Partial = MpZonedDateTimeRange.Partial(
            from = from?.atZone(timezone),
            to = to?.atZone(timezone),
        )

        /** True when [datetime] is at or after [from] and before [to]. */
        fun contains(datetime: MpAbsoluteDateTime): Boolean {
            val instant = datetime.toInstant()

            return isInOrder && (from == null || from <= instant) && (to == null || instant < to)
        }

        /** True when the valid [other] range lies within this one. */
        fun contains(other: MpInstantRange): Boolean {
            return isInOrder && other.isValid &&
                    (from == null || from <= other.from) && (to == null || other.to <= to)
        }

        /** True when [other] lies within this one; a null end of [other] lies only within a null end. */
        fun contains(other: Partial): Boolean {
            return isInOrder && other.isInOrder &&
                    (from == null || (other.from != null && from <= other.from)) &&
                    (to == null || (other.to != null && other.to <= to))
        }

        /** True when both share a positive length; a shared boundary is not enough. */
        fun intersects(other: MpInstantRange): Boolean {
            return isInOrder && other.isValid &&
                    (from == null || from < other.to) && (to == null || other.from < to)
        }

        /** True when both share a positive length; a shared boundary is not enough. */
        fun intersects(other: Partial): Boolean {
            return isInOrder && other.isInOrder &&
                    (from == null || other.to == null || from < other.to) &&
                    (other.from == null || to == null || other.from < to)
        }
    }

    fun asPartialRange(): Partial {
        return Partial(from = from, to = to)
    }

    /** The [Duration] of the range; [Duration.ZERO] when the range is not valid. */
    val duration: Duration get() = if (isValid) to - from else Duration.ZERO

    /**
     * The range is valid when [from] is before [to]
     */
    val isValid: Boolean get() = from < to

    /**
     * The range is not valid when [from] is not before [to]
     */
    val isNotValid: Boolean get() = !isValid

    /**
     * Converts into an [MpZonedDateTimeRange] at the given [timezone].
     */
    fun atZone(timezone: TimeZone): MpZonedDateTimeRange {
        return atZone(timezone.mp)
    }

    /**
     * Converts into an [MpZonedDateTimeRange] at the given [timezone].
     */
    fun atZone(timezone: MpTimezone): MpZonedDateTimeRange {
        return MpZonedDateTimeRange(
            from = from.atZone(timezone),
            to = to.atZone(timezone),
        )
    }

    /**
     * Converts into an [MpZonedDateTimeRange] at the systems default timezone.
     */
    fun atSystemDefaultZone(): MpZonedDateTimeRange {
        return atZone(MpTimezone.systemDefault)
    }

    /**
     * Checks if this range contains the given [datetime].
     *
     * Returns `true` when all conditions are true:
     * 1. the range is valid
     * 2. [datetime] >= [from]
     * 3. [datetime] < [to]
     */
    fun contains(datetime: MpAbsoluteDateTime): Boolean {
        return isValid && datetime.toInstant().let { it in from..<to }
    }

    /**
     * Checks if this range contains the given [other] range.
     *
     * Returns `true` when all conditions are true:
     * 1. this range is valid
     * 2. the other range is valid
     * 3. this [from] <= the others [from]
     * 4. this [to] >= the others [to]
     */
    fun contains(other: MpInstantRange): Boolean {
        return (isValid && other.isValid) &&
                (from <= other.from && to >= other.to)
    }

    fun intersects(other: MpInstantRange): Boolean {
        return (isValid && other.isValid) && (
                (other.from in from..<to) ||
                        (other.to > from && other.to <= to) ||
                        contains(other) ||
                        other.contains(this)
                )
    }

    /**
     * Returns `true` when this range touches or overlaps the [other] range.
     *
     * In other words, returns `true` when the union of both ranges is contiguous (has no gap). An empty range touches
     * as a point; a range with [from] after [to] touches nothing.
     */
    fun touches(other: MpInstantRange): Boolean {
        return from <= to && other.from <= other.to && to >= other.from && from <= other.to
    }

    /**
     * Returns `true` when this range is adjacent to the [other] range without overlapping.
     *
     * Two valid ranges are adjacent when one ends exactly where the other begins; an empty or reversed range never is.
     */
    fun isAdjacentTo(other: MpInstantRange): Boolean {
        return isValid && other.isValid && (to == other.from || other.to == from)
    }

    /**
     * Merges this range with the [other] one, by taking the minimal [from] and the maximal [to].
     *
     * If the ranges do not touch (see [touches]), returns both ranges sorted by [from].
     */
    fun mergeWith(other: MpInstantRange): List<MpInstantRange> = when {
        touches(other) -> listOf(
            MpInstantRange(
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
     * 1. An empty list, when other fully cover this range.
     * 2. A list with one entry, when other cuts at the left or the right side only.
     * 3. A list with two entries, when other lies in between this range.
     */
    fun cutAway(other: MpInstantRange): List<MpInstantRange> {
        return when {
            // other has invalid length
            this.isNotValid || other.isNotValid -> listOf(this)

            // all eaten up
            other.from <= from && to <= other.to -> emptyList()

            // the other one is inside and cuts the timeslot into two pieces
            from < other.from && other.to < to -> listOf(
                MpInstantRange(from = from, to = other.from),
                MpInstantRange(from = other.to, to = to)
            )

            // eating away on the right side
            other.from < to && to <= other.to -> listOf(
                MpInstantRange(from = from, to = other.from)
            )

            // eating away on the left side
            other.from <= from && from < other.to -> listOf(
                MpInstantRange(from = other.to, to = to)
            )

            // Nothing happened
            else -> listOf(this)
        }
    }

    /**
     * Adds the [duration] in absolute terms.
     */
    fun plus(duration: Duration): MpInstantRange {
        return MpInstantRange(
            from = from.plus(duration),
            to = to.plus(duration),
        )
    }

    /**
     * Adds once the [unit] by taking the [timezone] into account.
     *
     * This method is useful for timezones where there is a DST (Daylight Saving Transition).
     *
     * For example adding 1 Day to 2022-03-27T00:00:00[Europe/Berlin]
     * Will result in              2022-03-28T00:00:00[Europe/Berlin]
     * while the difference between both instants is only 23 hours.
     */
    fun plus(unit: DateTimeUnit, timezone: TimeZone): MpInstantRange {
        return plus(value = 1, unit = unit, timezone = timezone)
    }

    /**
     * Adds the [value] times [unit] by taking the [timezone] into account.
     *
     * This method is useful for timezones where there is a DST (Daylight Saving Transition).
     *
     * For example adding 1 Day to 2022-03-27T00:00:00[Europe/Berlin]
     * Will result in              2022-03-28T00:00:00[Europe/Berlin]
     * while the difference between both instants is only 23 hours.
     */
    fun plus(value: Int, unit: DateTimeUnit, timezone: TimeZone): MpInstantRange {
        return plus(value = value, unit = unit, timezone = timezone.mp)
    }

    /**
     * Adds once the [unit] by taking the [timezone] into account.
     */
    fun plus(unit: DateTimeUnit, timezone: MpTimezone): MpInstantRange {
        return plus(value = 1, unit = unit, timezone = timezone)
    }

    /**
     * Adds the [value] times [unit] by taking the [timezone] into account.
     */
    fun plus(value: Int, unit: DateTimeUnit, timezone: MpTimezone): MpInstantRange {
        return MpInstantRange(
            from = from.plus(value = value, unit = unit, timezone = timezone),
            to = to.plus(value = value, unit = unit, timezone = timezone),
        )
    }

    /**
     * Subtracts the [duration] in absolute terms.
     */
    fun minus(duration: Duration): MpInstantRange {
        return plus(duration.unaryMinus())
    }

    /**
     * Subtracts once the [unit] by taking the [timezone] into account.
     *
     * This method is useful for timezones where there is a DST (Daylight Saving Transition).
     *
     * For example subtracting 1 Day to 2022-03-28T00:00:00[Europe/Berlin]
     * Will result in                   2022-03-27T00:00:00[Europe/Berlin]
     * while the difference between both instants is only 23 hours.
     */
    fun minus(unit: DateTimeUnit, timezone: TimeZone): MpInstantRange {
        return minus(1, unit, timezone)
    }

    /**
     * Subtracts the [value] times [unit] by taking the [timezone] into account.
     *
     * This method is useful for timezones where there is a DST (Daylight Saving Transition).
     *
     * For example subtracting 1 Day to 2022-03-28T00:00:00[Europe/Berlin]
     * Will result in                   2022-03-27T00:00:00[Europe/Berlin]
     * while the difference between both instants is only 23 hours.
     */
    fun minus(value: Int, unit: DateTimeUnit, timezone: TimeZone): MpInstantRange {
        return minus(value = value, unit = unit, timezone = timezone.mp)
    }

    /**
     * Subtracts once the [unit] by taking the [timezone] into account.
     */
    fun minus(unit: DateTimeUnit, timezone: MpTimezone): MpInstantRange {
        return minus(1, unit, timezone)
    }

    /**
     * Subtracts the [value] times [unit] by taking the [timezone] into account.
     */
    fun minus(value: Int, unit: DateTimeUnit, timezone: MpTimezone): MpInstantRange {
        return plus(-value, unit, timezone)
    }
}

/** The last instant before this one, one nanosecond earlier: where a half-open range ending here last touches. */
internal fun MpInstant.lastInstantBefore(): MpInstant = minus(1.nanoseconds)

/** The date, in this value's zone, of the last instant before it: the last date a half-open range ending here has. */
internal fun MpZonedDateTime.lastDateBefore(): MpLocalDate = toInstant().lastInstantBefore().toLocalDate(timezone)
