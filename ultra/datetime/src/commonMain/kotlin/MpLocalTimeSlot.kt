package io.peekandpoke.ultra.datetime

import io.peekandpoke.ultra.common.ComputedList
import io.peekandpoke.ultra.common.slumber.Slumber
import kotlinx.datetime.DateTimeArithmeticException
import kotlinx.serialization.Serializable
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

/**
 * A slot of the day: a start ([from]) and a [duration], e.g. 22:00 for 4 hours (ULTRA-00341).
 *
 * - [to] is derived: the clock time of the end ([MpLocalTime.EndOfDay] when it ends exactly at midnight), and
 *   [endDayOffset] says how many days later. A slot may cross midnight and may be longer than a day.
 * - Without a date a slot is a daily pattern on the 24-hour clock: [contains], [intersects], [touches],
 *   [isAdjacentTo], [mergeWith] and [cutAway] work on the clock face, and a slot of 24 hours or more covers it all.
 * - On a date ([MpLocalDate.toRange]) the slot ends by the clock, so a night slot is 7 or 9 real hours on DST nights.
 * - Created only by the factories, which normalise: the start wraps into the day (24:00 is 00:00), the duration is cut
 *   to whole milliseconds, below zero is zero (an empty slot), and every length from [MAX_DURATION_MILLIS] on,
 *   [Duration.INFINITE] included, is cut to it: a slot is always finite (ULTRA-00343).
 */
@Serializable(with = MpLocalTimeSlotSerializer::class)
@Slumber.As(MpLocalTimeSlotRawData::class)
@ConsistentCopyVisibility
data class MpLocalTimeSlot private constructor(
    val from: MpLocalTime,
    val duration: Duration,
) {
    companion object {
        /**
         * The longest slot, 2^53 - 1 ms (about 285,000 years): the largest whole number a JS client reads and writes
         * exactly, so a stored length round-trips. Every longer length, [Duration.INFINITE] included, is cut to it.
         */
        const val MAX_DURATION_MILLIS: Long = 9_007_199_254_740_991L

        private const val DAY: Long = MpLocalTime.MILLIS_PER_DAY.toLong()

        /** The whole day, 00:00 for 24 hours; its [to] is [MpLocalTime.EndOfDay]. */
        val completeDay: MpLocalTimeSlot = of(MpLocalTime.Min, DAY.milliseconds)

        /** The slot from [from] for [duration]; see the class for how both are normalised. */
        fun of(from: MpLocalTime, duration: Duration): MpLocalTimeSlot {
            val millis = duration.inWholeMilliseconds

            return MpLocalTimeSlot(
                from = timeAt(from.inWholeMilliSeconds().toLong()),
                duration = when {
                    millis <= 0L -> Duration.ZERO
                    millis >= MAX_DURATION_MILLIS -> MAX_DURATION_MILLIS.milliseconds
                    else -> millis.milliseconds
                },
            )
        }

        /**
         * The slot from [from] to [to] on the clock: [to] after [from] is the difference, [to] before [from] runs
         * overnight, and equal times give an empty slot (also 24:00 to 24:00). A [to] of [MpLocalTime.EndOfDay] is
         * 24:00, so 00:00 to 24:00 is the whole day.
         */
        fun of(from: MpLocalTime, to: MpLocalTime): MpLocalTimeSlot {
            if (from == to) return of(from = from, duration = Duration.ZERO)

            val start = from.inWholeMilliSeconds().toLong().mod(DAY)
            val end = if (to.isEndOfDay) DAY else to.inWholeMilliSeconds().toLong().mod(DAY)

            val length = when {
                end == start -> 0L
                end > start -> end - start
                else -> end + DAY - start
            }

            return of(from = from, duration = length.milliseconds)
        }

        /** The slot between two seconds of the day, by the rules of `of(from, to)`; a [to] of 86 400 is 24:00. */
        fun ofSecondsOfDay(from: Int, to: Int): MpLocalTimeSlot {
            val start = MpLocalTime.ofSecondOfDay(from)

            if (from == to) return of(from = start, duration = Duration.ZERO)

            return of(
                from = start,
                to = if (to == MpLocalTime.SECONDS_PER_DAY) MpLocalTime.EndOfDay else MpLocalTime.ofSecondOfDay(to),
            )
        }

        /** The [Partial] from [from] to the end of the day (24:00). */
        fun beginningAt(from: MpLocalTime): Partial = Partial(from = from)

        /** The [Partial] from the start of the day (00:00) to [to]. */
        fun endingAt(to: MpLocalTime): Partial = Partial(to = to)

        private fun timeAt(millis: Long): MpLocalTime = MpLocalTime.ofMilliSeconds(millis.mod(DAY).toInt())
    }

    /**
     * Two time pickers in a form: both ends as clock times, either one not filled in yet.
     *
     * The queries read a null [from] as 00:00 and a null [to] as 24:00 ([MpLocalTime.EndOfDay]), then follow the slot
     * `of(from, to)`: `Partial()` is the whole day, `Partial(from = 22:00)` is 22:00 to 24:00, and [to] before [from]
     * runs overnight. A form that needs both ends uses [asValidRange].
     */
    @Serializable
    data class Partial(
        val from: MpLocalTime? = null,
        val to: MpLocalTime? = null,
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

        /** The slot the queries answer for: a null [from] is 00:00, a null [to] is 24:00. */
        private val resolved: MpLocalTimeSlot
            get() = of(from = from ?: MpLocalTime.Min, to = to ?: MpLocalTime.EndOfDay)

        /** The slot `of(from, to)`, or null when an end is missing or the slot is empty. */
        fun asValidRange(): MpLocalTimeSlot? = when (from != null && to != null) {
            true -> of(from = from, to = to).takeIf { it.isValid }
            false -> null
        }

        /** True when [time] lies in this slot on the clock face, see [MpLocalTimeSlot.contains]. */
        fun contains(time: MpLocalTime): Boolean = resolved.contains(time)

        /** True when every part of [other] lies in this slot, see [MpLocalTimeSlot.contains]. */
        fun contains(other: MpLocalTimeSlot): Boolean = resolved.contains(other)

        /** True when every part of [other] lies in this slot, see [MpLocalTimeSlot.contains]. */
        fun contains(other: Partial): Boolean = resolved.contains(other.resolved)

        /** True when both share a positive length, see [MpLocalTimeSlot.intersects]. */
        fun intersects(other: MpLocalTimeSlot): Boolean = resolved.intersects(other)

        /** True when both share a positive length, see [MpLocalTimeSlot.intersects]. */
        fun intersects(other: Partial): Boolean = resolved.intersects(other.resolved)
    }

    /** A half-open arc `[start, end)` on the clock face, in milliseconds of the day. */
    private data class Arc(val start: Long, val end: Long)

    private val fromMillis: Long get() = from.inWholeMilliSeconds().toLong()

    private val durationMillis: Long get() = duration.inWholeMilliseconds

    private val coversClock: Boolean get() = durationMillis >= DAY

    /** True for a duration of zero. */
    val isEmpty: Boolean get() = duration == Duration.ZERO

    /** True when the slot is not empty. */
    val isValid: Boolean get() = !isEmpty

    val isNotValid: Boolean get() = !isValid

    /** The clock time of the end; [MpLocalTime.EndOfDay] for an end exactly at midnight. An empty slot gives [from]. */
    val to: MpLocalTime
        get() {
            if (isEmpty) return from

            val end = fromMillis + durationMillis

            return if (end % DAY == 0L) MpLocalTime.EndOfDay else timeAt(end)
        }

    /**
     * On how many days after the start's date the end lies: 0 for a slot ending by 24:00, 1 for 22:00 to 02:00. At most
     * 104 249 992 (the longest slot from 22:00 on), so `toInt()` is always safe.
     */
    val endDayOffset: Long
        get() {
            if (isEmpty) return 0L

            val end = fromMillis + durationMillis

            return if (end % DAY == 0L) end / DAY - 1 else end / DAY
        }

    /** True when the slot runs past midnight; one ending exactly at 24:00 does not. */
    val crossesMidnight: Boolean get() = endDayOffset > 0L

    /** The two clock pickers of a form; lossy for a slot of 24 hours or more. */
    fun asPartialRange(): Partial {
        return Partial(from = from, to = to)
    }

    private fun arcs(): List<Arc> = when {
        isEmpty -> emptyList()
        coversClock -> listOf(Arc(0L, DAY))
        fromMillis + durationMillis <= DAY -> listOf(Arc(fromMillis, fromMillis + durationMillis))
        else -> listOf(Arc(fromMillis, DAY), Arc(0L, fromMillis + durationMillis - DAY))
    }

    /** The arcs as closed intervals; an empty slot is the point at its start. */
    private fun closedArcs(): List<Arc> = if (isEmpty) listOf(Arc(fromMillis, fromMillis)) else arcs()

    /** The end on the clock face, `[0, DAY)`. */
    private val endOnClock: Long get() = (fromMillis + durationMillis).mod(DAY)

    /** True when [time] lies in the slot on the clock face; 24:00 counts as 00:00. An empty slot contains nothing. */
    fun contains(time: MpLocalTime): Boolean {
        val point = time.inWholeMilliSeconds().toLong().mod(DAY)

        return arcs().any { point >= it.start && point < it.end }
    }

    /** True when every part of [other] lies in this slot on the clock face; never for an empty slot on either side. */
    fun contains(other: MpLocalTimeSlot): Boolean {
        if (isEmpty || other.isEmpty) return false

        val mine = arcs()

        return other.arcs().all { o -> mine.any { it.start <= o.start && o.end <= it.end } }
    }

    /** True when both share a positive length on the clock face; adjacent slots do NOT intersect. */
    fun intersects(other: MpLocalTimeSlot): Boolean {
        val theirs = other.arcs()

        return arcs().any { a -> theirs.any { b -> maxOf(a.start, b.start) < minOf(a.end, b.end) } }
    }

    /**
     * True when the union of both slots is contiguous on the clock face: they overlap or share an end, also across
     * midnight. An empty slot touches a slot whose closed arc holds its point.
     */
    fun touches(other: MpLocalTimeSlot): Boolean {
        val mine = closedArcs()
        val theirs = other.closedArcs()

        val overlapOrMeet = mine.any { a -> theirs.any { b -> a.start <= b.end && b.start <= a.end } }
        val meetAtMidnight = (mine.any { it.end == DAY } && theirs.any { it.start == 0L }) ||
                (theirs.any { it.end == DAY } && mine.any { it.start == 0L })

        return overlapOrMeet || meetAtMidnight
    }

    /**
     * True when one ends where the other begins, without overlap. Empty slots and slots of 24 hours or more never are.
     */
    fun isAdjacentTo(other: MpLocalTimeSlot): Boolean {
        // a slot of 24 hours or more intersects every non-empty slot, so it never gets past the intersects check
        if (isEmpty || other.isEmpty) return false

        return !intersects(other) && (endOnClock == other.fromMillis || other.endOnClock == fromMillis)
    }

    /**
     * Touching slots give one slot for their union on the clock face, starting where the union starts; a union that
     * covers the whole clock is this slot's start for 24 hours, and a slot of 24 hours or more absorbs the other.
     * Slots that do not touch stay two, sorted by start.
     */
    fun mergeWith(other: MpLocalTimeSlot): List<MpLocalTimeSlot> {
        if (!touches(other)) return listOf(this, other).sortedBy { it.fromMillis }

        if (coversClock || other.coversClock) return listOf(if (other.durationMillis > durationMillis) other else this)

        // the other's start, seen from this start
        val offset = (other.fromMillis - fromMillis).mod(DAY)

        val (start, length) = when {
            offset <= durationMillis -> fromMillis to maxOf(durationMillis, offset + other.durationMillis)
            else -> other.fromMillis to maxOf(other.durationMillis, DAY - offset + durationMillis)
        }

        return when {
            length >= DAY -> listOf(MpLocalTimeSlot(from = from, duration = DAY.milliseconds))
            else -> listOf(MpLocalTimeSlot(from = timeAt(start), duration = length.milliseconds))
        }
    }

    /**
     * Removes the time of [other] from this slot, on the clock face and in this slot's own frame: the result is 0, 1 or
     * 2 slots in the order they follow from [from]. A slot of 24 hours or more is cut as the whole clock from [from];
     * its length beyond 24 hours is dropped from the pieces. Nothing to cut gives this slot unchanged.
     */
    fun cutAway(other: MpLocalTimeSlot): List<MpLocalTimeSlot> {
        if (!intersects(other)) return listOf(this)

        val cuts = when {
            other.coversClock -> listOf(Arc(0L, DAY))
            else -> {
                val start = (other.fromMillis - fromMillis).mod(DAY)
                val end = start + other.durationMillis

                listOfNotNull(Arc(start, minOf(end, DAY)), if (end > DAY) Arc(0L, end - DAY) else null)
            }
        }

        val pieces = cuts.fold(listOf(Arc(0L, minOf(durationMillis, DAY)))) { remaining, cut ->
            remaining.flatMap { piece ->
                when {
                    cut.end <= piece.start || piece.end <= cut.start -> listOf(piece)
                    else -> listOfNotNull(
                        Arc(piece.start, cut.start).takeIf { cut.start > piece.start },
                        Arc(cut.end, piece.end).takeIf { cut.end < piece.end },
                    )
                }
            }
        }

        return pieces.sortedBy { it.start }.map {
            MpLocalTimeSlot(from = timeAt(fromMillis + it.start), duration = (it.end - it.start).milliseconds)
        }
    }

    /**
     * Splits the slot into parts of [duration], with [gap] between them, walking the slot's own length from [from]
     * (overnight and longer than a day work).
     *
     * - Returns a lazy view ([ComputedList], read-only, not a `MutableList`): each part is computed when read.
     * - At most [Int.MAX_VALUE] parts, for any slot (a list cannot be larger): beyond that the parts do not cover the
     *   whole slot (`of(00:00, 30.days).splitWithGaps(1.milliseconds)` would need 2 592 000 000).
     * - With user input, check `size` before `map` or `toList()`: they build every part, and nothing else bounds the
     *   count.
     * - Parts never reach past the end; a remainder shorter than [duration] is dropped.
     * - An empty slot, or a [duration] under one millisecond, gives no parts; a negative [gap] counts as zero.
     * - A [duration] or [gap] beyond [MAX_DURATION_MILLIS], [Duration.INFINITE] included, counts as that length.
     * - The parts carry no day: `date.toRange(part, zone)` puts a part after midnight on the morning of `date`, not of
     *   the next day. Part `i` starts `(from + i * (duration + gap)) / 24 h` days after the slot's own date.
     */
    fun splitWithGaps(duration: Duration, gap: Duration = Duration.ZERO): List<MpLocalTimeSlot> {
        val part = of(MpLocalTime.Min, duration)

        if (isEmpty || part.isEmpty) return emptyList()

        val partMillis = part.durationMillis
        val gapMillis = gap.inWholeMilliseconds.coerceIn(0L, MAX_DURATION_MILLIS)
        val step = partMillis + gapMillis

        val count = when {
            partMillis > durationMillis -> 0L
            else -> (durationMillis - partMillis) / step + 1
        }.coerceAtMost(Int.MAX_VALUE.toLong())

        // the start of part i on the clock: (from + i * step) mod day; i * step is at most the slot's own length
        // (2^53 - 1 ms), so it never overflows
        return ComputedList(count.toInt()) { index ->
            MpLocalTimeSlot(from = timeAt(fromMillis + index * step), duration = part.duration)
        }
    }
}

/**
 * This slot on [date] in [timezone], by the clock: from [MpLocalTimeSlot.from] on [date] to [MpLocalTimeSlot.to] on
 * the day [MpLocalTimeSlot.endDayOffset] later. Always a two-ended range.
 *
 * - A start or end that falls into a skipped hour moves to the first existing time, the transition: 02:30 in a 02:00
 *   to 03:00 gap is 03:00. (`MpZonedDateTime.of` and `MpLocalDate.atTime` move it by the length of the gap, to 03:30.)
 * - A time in a repeated hour takes its first occurrence. So the end never lies before the start, and an empty slot
 *   gives an empty range at its start.
 * - The platform's limits: throw when no correct answer exists, fall back when the answer is still right for
 *   everything the platform can express. In a region zone on JS and on native, only local times the zone engine can
 *   fully work with are used: two days inside its limit (its one-day probe window plus a zone offset).
 *   - JS (`Date`'s range): -271821-04-22T00:00 to +275760-09-11T00:00 local.
 *   - native (kotlinx-native's date range): -999999999-01-04T00:00 to +999999999-12-29T00:00 local.
 *   - JVM, and fixed offsets (UTC included) everywhere: no such limit.
 *   - The zone id is checked first: an invalid id is an `IllegalTimeZoneException`, whatever the date.
 *   - A START outside the interval throws [IllegalArgumentException], naming the date, the zone and the interval.
 *   - An END past the interval stops at its last local time in the zone. Where nothing limits the engine, an END
 *     whose date runs past the last date stops at the last instant of 999 999 999-12-31 in the zone.
 *   - These fallback values format and take day operations (`atStartOfDay`, `atTime`, `atStartOfHour`), except that
 *     the last instant of 999 999 999-12-31 has no next day: `atTime(MpLocalTime.EndOfDay)` throws there.
 *   - So the same call can give a different end on JS (past the year 275760) and on native (past
 *     999 999 999-12-29) than on the JVM.
 */
internal fun MpLocalTimeSlot.onDate(date: MpLocalDate, timezone: MpTimezone): MpZonedDateTimeRange {
    val usable = usableLocalTimes(timezone)

    return MpZonedDateTimeRange(from = startOnDate(date, timezone, usable), to = endOnDate(date, timezone, usable))
}

/** The engine's one-day probe window plus the largest zone offset (under a day). */
private const val ENGINE_MARGIN_SECONDS: Long = 2 * 86_400L

/** The local times (read as UTC) the zone engine fully works with for [timezone], or null where nothing limits it. */
private fun usableLocalTimes(timezone: MpTimezone): ClosedRange<MpInstant>? {
    val resolvable = platformResolvableSeconds(timezone.id) ?: return null

    return utcInstant(resolvable.first + ENGINE_MARGIN_SECONDS)..utcInstant(resolvable.last - ENGINE_MARGIN_SECONDS)
}

private fun utcInstant(epochSeconds: Long): MpInstant = MpInstant(Instant.fromEpochSeconds(epochSeconds))

/** [time] on [date] read as UTC: the local time as an instant, for comparing with [usableLocalTimes]. */
private fun localTimeAsUtc(date: MpLocalDate, time: MpLocalTime): MpInstant {
    return MpLocalDateTime.of(date, time).toInstant(MpTimezone.UTC)
}

/** The start of this slot on [date]; throws when the platform cannot work with it (see [onDate]). */
private fun MpLocalTimeSlot.startOnDate(
    date: MpLocalDate,
    timezone: MpTimezone,
    usable: ClosedRange<MpInstant>?,
): MpZonedDateTime {
    if (usable != null && localTimeAsUtc(date, from) !in usable) {
        // an invalid id is a zone error, not a range error: check it before refusing the date
        TimezoneEngine.offsetSecondsAt(timezone, Instant.fromEpochSeconds(0))

        throw IllegalArgumentException(
            "The start of a time slot, ${date.toIsoString().substringBefore('T')} ${from.formatHhMmSs()} in " +
                    "${timezone.id}, lies outside what this platform can represent in that zone: a local date and " +
                    "time from ${usable.start.toIsoString().removeSuffix(":00.000Z")} to " +
                    usable.endInclusive.toIsoString().removeSuffix(":00.000Z"),
        )
    }

    return firstExistingTime(date, from, timezone)
}

/**
 * The end of this slot on [date]; past what the platform can work with, its last usable time (see [onDate]). The
 * only place that decides it. A `DateTimeArithmeticException` is the date types' own limit (the end's date, or 24:00
 * on it, lies past 999 999 999-12-31); every other exception is a real error and passes through. The zone id was
 * checked by the start, which [onDate] evaluates first.
 */
private fun MpLocalTimeSlot.endOnDate(
    date: MpLocalDate,
    timezone: MpTimezone,
    usable: ClosedRange<MpInstant>?,
): MpZonedDateTime {
    val endDate: MpLocalDate
    val endAsUtc: MpInstant

    try {
        // the longest slot ends 104 249 992 days later at most: an Int
        endDate = date.plusDays(endDayOffset.toInt())
        endAsUtc = localTimeAsUtc(endDate, to)
    } catch (_: DateTimeArithmeticException) {
        return lastRepresentableTime(timezone, usable)
    }

    if (usable != null && endAsUtc > usable.endInclusive) return lastRepresentableTime(timezone, usable)

    return firstExistingTime(endDate, to, timezone)
}

/**
 * The last time this platform represents in [timezone]: the last usable local time where the zone engine has a limit,
 * else the last instant of 999 999 999-12-31.
 */
private fun lastRepresentableTime(timezone: MpTimezone, usable: ClosedRange<MpInstant>?): MpZonedDateTime {
    if (usable == null) return MpLocalDate.of(999_999_999, 12, 31).atTime(MpLocalTime.Max, timezone)

    val last = usable.endInclusive.atZone(MpTimezone.UTC).toLocalDateTime()

    return firstExistingTime(last.toDate(), last.toTime(), timezone)
}

/**
 * [time] on [date] in [timezone]; a time that does not exist is the first existing time after it, 24:00 the next day.
 */
private fun firstExistingTime(date: MpLocalDate, time: MpLocalTime, timezone: MpTimezone): MpZonedDateTime {
    // 24:00 needs no branch: MpLocalDateTime.of(date, EndOfDay) is 00:00 of the next day
    val instant = TimezoneEngine.toInstantOrTransition(timezone, MpLocalDateTime.of(date, time).value)

    return MpZonedDateTime.of(instant = MpInstant(instant), timezone = timezone)
}

/**
 * The slot as clock times, e.g. `22:00 - 02:00`. It drops the days: an empty slot, 24 hours and 48 hours from one start
 * print the same text.
 */
fun MpLocalTimeSlot.formatHhMm(): String {
    return "${from.formatHhMm()} - ${to.formatHhMm()}"
}

/** As [formatHhMm], with seconds; the same caveat about the days. */
fun MpLocalTimeSlot.formatHhMmSs(): String {
    return "${from.formatHhMmSs()} - ${to.formatHhMmSs()}"
}
