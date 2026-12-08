package io.peekandpoke.ultra.datetime

import io.peekandpoke.ultra.common.ComparableTo
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.TimeZone
import kotlinx.serialization.Serializable
import kotlin.time.Duration

@Suppress("Detekt:TooManyFunctions")
@Serializable
data class MpZonedDateTimeRange(
    val from: MpZonedDateTime,
    val to: MpZonedDateTime,
) : ComparableTo<MpTemporalPeriod> {
    companion object {
        /** The range without a start and without an end: the [Partial] without ends, equal to [Partial.empty]. */
        val forever: Partial = Partial()

        /**
         * Creates an [MpZonedDateTimeRange] starting at [from] with the given [duration].
         */
        fun of(from: MpZonedDateTime, duration: Duration): MpZonedDateTimeRange = MpZonedDateTimeRange(
            from = from,
            to = from.plus(duration),
        )

        /**
         * Creates an [MpZonedDateTimeRange] starting at [from] with the given [duration].
         */
        fun of(from: MpZonedDateTime, period: MpTemporalPeriod): MpZonedDateTimeRange = MpZonedDateTimeRange(
            from = from,
            to = from.plus(period),
        )

        /** The [Partial] from [from] on, without an end. */
        fun beginningAt(from: MpZonedDateTime): Partial = Partial(from = from)

        /** The [Partial] up to [to], without a start. */
        fun endingAt(to: MpZonedDateTime): Partial = Partial(to = to)
    }

    /**
     * A range whose ends may be missing, `[from, to)`: a null [from] has no start, a null [to] no end.
     *
     * The queries read null as unbounded and compare by instant; ends in the wrong order or at one instant contain and
     * intersect nothing. A form that needs both ends uses [asValidRange].
     */
    @Serializable
    data class Partial(
        val from: MpZonedDateTime? = null,
        val to: MpZonedDateTime? = null,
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

        private val fromInstant: MpInstant? get() = from?.toInstant()

        private val toInstant: MpInstant? get() = to?.toInstant()

        /** False when both ends are set and [from] is not before [to]. */
        private val isInOrder: Boolean
            get() {
                val start = fromInstant ?: return true
                val end = toInstant ?: return true

                return start < end
            }

        fun asValidRange(): MpZonedDateTimeRange? = when (from != null && to != null) {
            true -> MpZonedDateTimeRange(from = from, to = to).takeIf { it.isValid }
            false -> null
        }

        /**
         * The closed date range this half-open range touches, each end in its own zone: [to] is excluded, so the last
         * date is that of the last instant before [to] (an end at midnight ends on the day before). A null end stays
         * null. An empty or reversed range gives an invalid closed range, 0 days: it ends the day before [from]'s date,
         * so it throws `DateTimeArithmeticException` when [from] is on the platform's first date.
         */
        fun asDateRange(): MpClosedLocalDateRange.Partial {
            val fromDate = from?.toLocalDate()

            val toDate = when {
                to == null -> null
                fromDate != null && !isInOrder -> fromDate.minusDays(1)
                else -> to.lastDateBefore()
            }

            return MpClosedLocalDateRange.Partial(from = fromDate, to = toDate)
        }

        /** Converts to the given [timezone]; a null end stays null. */
        fun atZone(timezone: TimeZone): Partial = atZone(timezone.mp)

        /** Converts to the given [timezone]; a null end stays null. */
        fun atZone(timezone: MpTimezone): Partial = Partial(
            from = from?.atZone(timezone),
            to = to?.atZone(timezone),
        )

        /** Converts to an [MpInstantRange.Partial]; a null end stays null. */
        fun toInstantRange(): MpInstantRange.Partial = MpInstantRange.Partial(
            from = from?.toInstant(),
            to = to?.toInstant(),
        )

        /** True when [datetime] is at or after [from] and before [to]. */
        fun contains(datetime: MpAbsoluteDateTime): Boolean {
            val instant = datetime.toInstant()
            val start = fromInstant
            val end = toInstant

            return isInOrder && (start == null || start <= instant) && (end == null || instant < end)
        }

        /** True when [datetime] at the given [timezone] is in this range. */
        fun contains(datetime: MpLocalDateTime, timezone: TimeZone): Boolean = contains(datetime, timezone.mp)

        /** True when [datetime] at the given [timezone] is in this range. */
        fun contains(datetime: MpLocalDateTime, timezone: MpTimezone): Boolean =
            contains(datetime.toInstant(timezone))

        /** True when the valid [other] range lies within this one. */
        fun contains(other: MpZonedDateTimeRange): Boolean {
            val start = fromInstant
            val end = toInstant

            return isInOrder && other.isValid &&
                    (start == null || start <= other.from.toInstant()) &&
                    (end == null || other.to.toInstant() <= end)
        }

        /** True when [other] lies within this one; a null end of [other] lies only within a null end. */
        fun contains(other: Partial): Boolean {
            val start = fromInstant
            val end = toInstant
            val otherStart = other.fromInstant
            val otherEnd = other.toInstant

            return isInOrder && other.isInOrder &&
                    (start == null || (otherStart != null && start <= otherStart)) &&
                    (end == null || (otherEnd != null && otherEnd <= end))
        }

        /** True when both share a positive length; a shared boundary is not enough. */
        fun intersects(other: MpZonedDateTimeRange): Boolean {
            val start = fromInstant
            val end = toInstant

            return isInOrder && other.isValid &&
                    (start == null || start < other.to.toInstant()) &&
                    (end == null || other.from.toInstant() < end)
        }

        /** True when both share a positive length; a shared boundary is not enough. */
        fun intersects(other: Partial): Boolean {
            val start = fromInstant
            val end = toInstant
            val otherStart = other.fromInstant
            val otherEnd = other.toInstant

            return isInOrder && other.isInOrder &&
                    (start == null || otherEnd == null || start < otherEnd) &&
                    (otherStart == null || end == null || otherStart < end)
        }
    }

    fun asPartialRange(): Partial {
        return Partial(from = from, to = to)
    }

    /** The [Duration] of the range; [Duration.ZERO] when the range is not valid. */
    val duration: Duration get() = if (isValid) toInstant - fromInstant else Duration.ZERO

    // Endpoints compare by instant: MpZonedDateTime.compareTo also orders one instant in two zones by local time and
    // zone id, which would make these predicates depend on the zones of the endpoints (ULTRA-00211).
    private val fromInstant: MpInstant get() = from.toInstant()

    private val toInstant: MpInstant get() = to.toInstant()

    val isValid: Boolean get() = fromInstant < toInstant

    val isNotValid: Boolean get() = !isValid

    /**
     * Compares the duration to the given period. Throws a `DateTimeArithmeticException` when [from] plus the period
     * lies past the platform's dates.
     */
    override operator fun compareTo(other: MpTemporalPeriod): Int {
        return toInstant.compareTo(from.plus(other).toInstant())
    }

    /**
     * The closed date range this half-open range touches, each end in its own zone: [to] is excluded, so the last date
     * is that of the last instant before [to] (an end at midnight ends on the day before). An empty or reversed range
     * gives an invalid closed range, 0 days: it ends the day before [from]'s date, so it throws
     * `DateTimeArithmeticException` when [from] is on the platform's first date.
     */
    fun asDateRange(): MpClosedLocalDateRange {
        val fromDate = from.toLocalDate()

        return MpClosedLocalDateRange(
            from = fromDate,
            to = if (isNotValid) fromDate.minusDays(1) else to.lastDateBefore(),
        )
    }

    /**
     * Converts to the given [timezone].
     */
    fun atZone(timezone: TimeZone): MpZonedDateTimeRange {
        return atZone(timezone.mp)
    }

    fun atZone(timezone: MpTimezone): MpZonedDateTimeRange {
        return MpZonedDateTimeRange(
            from = from.atZone(timezone),
            to = to.atZone(timezone),
        )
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
        val instant = datetime.toInstant()
        return isValid && instant in fromInstant..<toInstant
    }

    /**
     * Checks if this range contains the given [datetime] at the given [timezone].
     */
    fun contains(datetime: MpLocalDateTime, timezone: TimeZone): Boolean {
        return contains(datetime, timezone.mp)
    }

    /**
     * Checks if this range contains the given [datetime] at the given [timezone].
     */
    fun contains(datetime: MpLocalDateTime, timezone: MpTimezone): Boolean {
        return contains(datetime.toInstant(timezone))
    }

    /**
     * Checks if this range fully contains the [other] range.
     */
    fun contains(other: MpZonedDateTimeRange): Boolean {
        return (isValid && other.isValid) &&
                (fromInstant <= other.fromInstant && toInstant >= other.toInstant)
    }

    fun intersects(other: MpZonedDateTimeRange): Boolean {
        return (isValid && other.isValid) && (
                (other.fromInstant in fromInstant..<toInstant) ||
                        (other.toInstant > fromInstant && other.toInstant <= toInstant) ||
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
    fun touches(other: MpZonedDateTimeRange): Boolean {
        return fromInstant <= toInstant && other.fromInstant <= other.toInstant &&
                toInstant >= other.fromInstant && fromInstant <= other.toInstant
    }

    /**
     * Returns `true` when this range is adjacent to the [other] range without overlapping.
     *
     * Two valid ranges are adjacent when one ends at the instant where the other begins, whatever the zones; an empty
     * or reversed range never is.
     */
    fun isAdjacentTo(other: MpZonedDateTimeRange): Boolean {
        return isValid && other.isValid && (toInstant == other.fromInstant || other.toInstant == fromInstant)
    }

    /**
     * Merges this range with the [other] one, by taking the minimal [from] and the maximal [to].
     *
     * If the ranges do not touch (see [touches]), returns both ranges sorted by [from].
     */
    fun mergeWith(other: MpZonedDateTimeRange): List<MpZonedDateTimeRange> = when {
        touches(other) -> listOf(
            MpZonedDateTimeRange(
                // on a tie this range's endpoint stays, as minOf / maxOf did
                from = if (other.fromInstant < fromInstant) other.from else from,
                to = if (other.toInstant > toInstant) other.to else to,
            )
        )

        else -> listOf(this, other).sortedBy { it.fromInstant }
    }

    /**
     * Converts to a [MpInstantRange].
     */
    fun toInstantRange(): MpInstantRange {
        return MpInstantRange(
            from = from.toInstant(),
            to = to.toInstant()
        )
    }

    /**
     * Cuts [other] from this range.
     *
     * Results in:
     * 1. An empty list, when other fully cover this range.
     * 2. A list with one entry, when other cuts at the left or the right side only.
     * 3. A list with two entries, when other lies in between this range.
     *
     * Nothing to cut gives this range unchanged, both zones kept. Otherwise the pieces are cut as instant ranges
     * ([toInstantRange]) and given the zone of [from].
     */
    fun cutAway(other: MpZonedDateTimeRange): List<MpZonedDateTimeRange> {
        val instants = toInstantRange()
        val pieces = instants.cutAway(other.toInstantRange())

        // a cut always changes an end, so the one piece equal to this range means nothing was cut
        if (pieces == listOf(instants)) return listOf(this)

        return pieces.map { it.atZone(from.timezone) }
    }

    /**
     * Adds the [duration] in absolute terms.
     */
    fun plus(duration: Duration): MpZonedDateTimeRange {
        return MpZonedDateTimeRange(
            from = from.plus(duration),
            to = to.plus(duration),
        )
    }

    /**
     * Adds once the [unit] by taking the timezones into account.
     *
     * This method is useful for timezones where there is a DST (Daylight Saving Transition).
     *
     * For example, adding 1 Day to 2022-03-27T00:00:00[Europe/Berlin]
     * Will result in               2022-03-28T00:00:00[Europe/Berlin]
     * while the difference between both instants is only 23 hours.
     */
    fun plus(unit: DateTimeUnit): MpZonedDateTimeRange {
        return plus(value = 1, unit = unit)
    }

    /**
     * Adds the [value] times [unit] by taking the timezones into account.
     *
     * This method is useful for timezones where there is a DST (Daylight Saving Transition).
     *
     * For example, adding 1 Day to 2022-03-27T00:00:00[Europe/Berlin]
     * Will result in               2022-03-28T00:00:00[Europe/Berlin]
     * while the difference between both instants is only 23 hours.
     */
    fun plus(value: Int, unit: DateTimeUnit): MpZonedDateTimeRange {
        return MpZonedDateTimeRange(
            from = from.plus(value = value, unit = unit),
            to = to.plus(value = value, unit = unit),
        )
    }

    /**
     * Subtracts the [duration] in absolute terms.
     */
    fun minus(duration: Duration): MpZonedDateTimeRange {
        return plus(duration.unaryMinus())
    }

    /**
     * Subtracts once the [unit] by taking the timezones into account.
     *
     * This method is useful for timezones where there is a DST (Daylight Saving Transition).
     *
     * For example, subtracting 1 Day to 2022-03-28T00:00:00[Europe/Berlin]
     * Will result in                    2022-03-27T00:00:00[Europe/Berlin]
     * while the difference between both instants is only 23 hours.
     */
    fun minus(unit: DateTimeUnit): MpZonedDateTimeRange {
        return minus(1, unit)
    }

    /**
     * Subtracts the [value] times [unit].
     *
     * This method is useful for timezones where there is a DST (Daylight Saving Transition).
     *
     * For example, subtracting 1 Day to 2022-03-28T00:00:00[Europe/Berlin]
     * Will result in                    2022-03-27T00:00:00[Europe/Berlin]
     * while the difference between both instants is only 23 hours.
     */
    fun minus(value: Int, unit: DateTimeUnit): MpZonedDateTimeRange {
        return plus(-value, unit)
    }
}

fun MpZonedDateTimeRange.formatDdMmmYyyyHhMm(): String {
    if (from.atStartOfDay() == to.atStartOfDay()) {
        return "${from.formatDdMmmYyyy()} ${from.formatHhMm()} - ${to.formatHhMm()}"
    }

    return "${from.formatDdMmmYyyyHhMm()} - ${to.formatDdMmmYyyyHhMm()}"
}
