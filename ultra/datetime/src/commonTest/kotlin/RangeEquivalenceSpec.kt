package io.peekandpoke.ultra.datetime

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.hours

/**
 * ULTRA-00343 batch C: the predicates and operations of the two-ended ranges and the slot, the same rows on every type.
 *
 * The guiding rule: "the behaviour must be equivalent across all types for the same operations / predicates". A row
 * is written in whole numbers: hours on the instant and zoned axes, days on the date axes, clock hours on the slot.
 * Where a type's nature differs (the closed range includes its end, so `R(4, 4)` is one day; a slot with `to` before
 * `from` runs overnight), the row says so in its own column. Every row runs three times: at 2024, at the far end of the
 * platform's dates, where `10` is the last date (999999999-12-31) or 00:00Z on it, and at the first date, where `0` is
 * -999999999-01-01 (the instants a day later). A row that throws fails.
 *
 * "empty" = `from == to`, "rev" = `from > to`. Results of `mergeWith` and `cutAway` are `(from, to)`; for the slot
 * `(from, from + length)`, so an overnight slot reads past 24.
 */
@Suppress("unused")
class RangeEquivalenceSpec : StringSpec({

    val lastDate = MpLocalDate.of(999_999_999, 12, 31)
    val lastInstant = lastDate.atStartOfDay(MpTimezone.UTC).toInstant()
    val firstDate = MpLocalDate.of(-999_999_999, 1, 1)
    val firstInstant = firstDate.atStartOfDay(MpTimezone.UTC).toInstant()

    // fixed offsets: no zone engine limit at the far end on any platform; a different zone for every role
    val east = MpTimezone.of("+02:00")
    val west = MpTimezone.of("-05:00")
    val farEast = MpTimezone.of("+09:00")

    fun opsAt(baseText: String, baseInstant: MpInstant, baseDate: MpLocalDate): List<EquivalenceOps> {
        fun hour(n: Int): MpInstant = baseInstant.plus(n.hours)
        fun hourOf(i: MpInstant): Int = (i - baseInstant).inWholeHours.toInt()
        fun day(n: Int): MpLocalDate = baseDate.plusDays(n)
        fun dayOf(d: MpLocalDate): Int = (d.value.toEpochDays() - baseDate.value.toEpochDays()).toInt()

        val instantOps = object : EquivalenceOps {
            override val name = "MpInstantRange ($baseText)"
            override val shape = EquivalenceShape.HalfOpen
            fun r(f: Int, t: Int) = MpInstantRange(hour(f), hour(t))
            fun back(r: MpInstantRange) = hourOf(r.from) to hourOf(r.to)
            override fun isValid(f: Int, t: Int) = r(f, t).isValid
            override fun contains(f: Int, t: Int, x: Int) = r(f, t).contains(hour(x).atZone(farEast))
            override fun containsRange(f: Int, t: Int, a: Int, b: Int) = r(f, t).contains(r(a, b))
            override fun intersects(f: Int, t: Int, a: Int, b: Int) = r(f, t).intersects(r(a, b))
            override fun touches(f: Int, t: Int, a: Int, b: Int) = r(f, t).touches(r(a, b))
            override fun isAdjacentTo(f: Int, t: Int, a: Int, b: Int) = r(f, t).isAdjacentTo(r(a, b))
            override fun mergeWith(f: Int, t: Int, a: Int, b: Int) = r(f, t).mergeWith(r(a, b)).map(::back)
            override fun cutAway(f: Int, t: Int, a: Int, b: Int) = r(f, t).cutAway(r(a, b)).map(::back)
            override fun length(f: Int, t: Int) = r(f, t).duration.inWholeHours
        }

        val zonedOps = object : EquivalenceOps {
            override val name = "MpZonedDateTimeRange ($baseText)"
            override val shape = EquivalenceShape.HalfOpen
            fun r(f: Int, t: Int) = MpZonedDateTimeRange(hour(f).atZone(east), hour(t).atZone(west))
            fun o(f: Int, t: Int) = MpZonedDateTimeRange(hour(f).atZone(farEast), hour(t).atZone(MpTimezone.UTC))
            fun back(r: MpZonedDateTimeRange) = hourOf(r.from.toInstant()) to hourOf(r.to.toInstant())
            override fun isValid(f: Int, t: Int) = r(f, t).isValid
            override fun contains(f: Int, t: Int, x: Int) = r(f, t).contains(hour(x).atZone(farEast))
            override fun containsRange(f: Int, t: Int, a: Int, b: Int) = r(f, t).contains(o(a, b))
            override fun intersects(f: Int, t: Int, a: Int, b: Int) = r(f, t).intersects(o(a, b))
            override fun touches(f: Int, t: Int, a: Int, b: Int) = r(f, t).touches(o(a, b))
            override fun isAdjacentTo(f: Int, t: Int, a: Int, b: Int) = r(f, t).isAdjacentTo(o(a, b))
            override fun mergeWith(f: Int, t: Int, a: Int, b: Int) = r(f, t).mergeWith(o(a, b)).map(::back)
            override fun cutAway(f: Int, t: Int, a: Int, b: Int) = r(f, t).cutAway(o(a, b)).map(::back)
            override fun length(f: Int, t: Int) = r(f, t).duration.inWholeHours
        }

        val dateOps = object : EquivalenceOps {
            override val name = "MpLocalDateRange ($baseText)"
            override val shape = EquivalenceShape.HalfOpen
            fun r(f: Int, t: Int) = MpLocalDateRange(day(f), day(t))
            fun back(r: MpLocalDateRange) = dayOf(r.from) to dayOf(r.to)
            override fun isValid(f: Int, t: Int) = r(f, t).isValid
            override fun contains(f: Int, t: Int, x: Int) = r(f, t).contains(day(x))
            override fun containsRange(f: Int, t: Int, a: Int, b: Int) = r(f, t).contains(r(a, b))
            override fun intersects(f: Int, t: Int, a: Int, b: Int) = r(f, t).intersects(r(a, b))
            override fun touches(f: Int, t: Int, a: Int, b: Int) = r(f, t).touches(r(a, b))
            override fun isAdjacentTo(f: Int, t: Int, a: Int, b: Int) = r(f, t).isAdjacentTo(r(a, b))
            override fun mergeWith(f: Int, t: Int, a: Int, b: Int) = r(f, t).mergeWith(r(a, b)).map(::back)
            override fun cutAway(f: Int, t: Int, a: Int, b: Int) = r(f, t).cutAway(r(a, b)).map(::back)
            override fun length(f: Int, t: Int) = r(f, t).numberOfDays.toLong()
        }

        val closedOps = object : EquivalenceOps {
            override val name = "MpClosedLocalDateRange ($baseText)"
            override val shape = EquivalenceShape.Closed
            fun r(f: Int, t: Int) = MpClosedLocalDateRange(day(f), day(t))
            fun back(r: MpClosedLocalDateRange) = dayOf(r.from) to dayOf(r.to)
            override fun isValid(f: Int, t: Int) = r(f, t).isValid
            override fun contains(f: Int, t: Int, x: Int) = r(f, t).contains(day(x))
            override fun containsRange(f: Int, t: Int, a: Int, b: Int) = r(f, t).contains(r(a, b))
            override fun intersects(f: Int, t: Int, a: Int, b: Int) = r(f, t).intersects(r(a, b))
            override fun touches(f: Int, t: Int, a: Int, b: Int) = r(f, t).touches(r(a, b))
            override fun isAdjacentTo(f: Int, t: Int, a: Int, b: Int) = r(f, t).isAdjacentTo(r(a, b))
            override fun mergeWith(f: Int, t: Int, a: Int, b: Int) = r(f, t).mergeWith(r(a, b)).map(::back)
            override fun cutAway(f: Int, t: Int, a: Int, b: Int) = r(f, t).cutAway(r(a, b)).map(::back)
            override fun length(f: Int, t: Int) = r(f, t).numberOfDays.toLong()
        }

        val slotOps = object : EquivalenceOps {
            override val name = "MpLocalTimeSlot ($baseText)"
            override val shape = EquivalenceShape.Slot
            fun s(f: Int, t: Int) = MpLocalTimeSlot.of(MpLocalTime.of(f, 0), MpLocalTime.of(t, 0))
            fun back(s: MpLocalTimeSlot) = s.from.hour.let { it to it + s.duration.inWholeHours.toInt() }
            override fun isValid(f: Int, t: Int) = s(f, t).isValid
            override fun contains(f: Int, t: Int, x: Int) = s(f, t).contains(MpLocalTime.of(x, 0))
            override fun containsRange(f: Int, t: Int, a: Int, b: Int) = s(f, t).contains(s(a, b))
            override fun intersects(f: Int, t: Int, a: Int, b: Int) = s(f, t).intersects(s(a, b))
            override fun touches(f: Int, t: Int, a: Int, b: Int) = s(f, t).touches(s(a, b))
            override fun isAdjacentTo(f: Int, t: Int, a: Int, b: Int) = s(f, t).isAdjacentTo(s(a, b))
            override fun mergeWith(f: Int, t: Int, a: Int, b: Int) = s(f, t).mergeWith(s(a, b)).map(::back)
            override fun cutAway(f: Int, t: Int, a: Int, b: Int) = s(f, t).cutAway(s(a, b)).map(::back)
            override fun length(f: Int, t: Int) = s(f, t).duration.inWholeHours
        }

        return listOf(instantOps, zonedOps, dateOps, closedOps, slotOps)
    }

    val allOps = opsAt("2024", MpInstant.parse("2024-01-01T00:00:00Z"), MpLocalDate.of(2024, 1, 1)) +
            opsAt("the last date is 10", lastInstant.minus(10.hours), lastDate.minusDays(10)) +
            // the first date is 0; the instants a day later, so the -05:00 role stays inside the dates
            opsAt("the first date is 0", firstInstant.plus(24.hours), firstDate)

    val isValidRows = listOf(
        EquivalenceRow("R(4, 8)", true) { it.isValid(4, 8) },
        EquivalenceRow("R(4, 4) empty", false, closed = true) { it.isValid(4, 4) },
        EquivalenceRow("R(8, 4) rev", false, slot = true) { it.isValid(8, 4) },
        EquivalenceRow("R(6, 10)", true) { it.isValid(6, 10) },
        EquivalenceRow("R(10, 10) empty", false, closed = true) { it.isValid(10, 10) },
    )

    val containsPointRows = listOf(
        EquivalenceRow("R(4, 8) contains 4", true) { it.contains(4, 8, 4) },
        EquivalenceRow("R(4, 8) contains 8", false, closed = true) { it.contains(4, 8, 8) },
        EquivalenceRow("R(4, 8) contains 10", false) { it.contains(4, 8, 10) },
        EquivalenceRow("R(4, 4) empty contains 4", false, closed = true) { it.contains(4, 4, 4) },
        EquivalenceRow("R(8, 4) rev contains 6", false) { it.contains(8, 4, 6) },
        EquivalenceRow("R(8, 4) rev contains 9", false, slot = true) { it.contains(8, 4, 9) },
        EquivalenceRow("R(6, 10) contains 10", false, closed = true) { it.contains(6, 10, 10) },
    )

    val containsRangeRows = listOf(
        EquivalenceRow("R(2, 10) contains R(4, 8)", true) { it.containsRange(2, 10, 4, 8) },
        EquivalenceRow("R(4, 8) contains R(4, 8)", true) { it.containsRange(4, 8, 4, 8) },
        EquivalenceRow("R(4, 8) contains R(6, 6) empty", false, closed = true) { it.containsRange(4, 8, 6, 6) },
        EquivalenceRow("R(4, 8) contains R(7, 5) rev", false) { it.containsRange(4, 8, 7, 5) },
        EquivalenceRow("R(8, 4) rev contains R(5, 7)", false) { it.containsRange(8, 4, 5, 7) },
        EquivalenceRow("R(8, 4) rev contains R(9, 10)", false, slot = true) { it.containsRange(8, 4, 9, 10) },
        EquivalenceRow("R(2, 10) contains R(6, 10)", true) { it.containsRange(2, 10, 6, 10) },
    )

    val intersectsRows = listOf(
        EquivalenceRow("R(4, 8) intersects R(6, 10)", true) { it.intersects(4, 8, 6, 10) },
        EquivalenceRow("R(4, 8) intersects R(8, 10), shared boundary", false, closed = true) {
            it.intersects(4, 8, 8, 10)
        },
        EquivalenceRow("R(4, 8) intersects R(9, 10)", false) { it.intersects(4, 8, 9, 10) },
        EquivalenceRow("R(4, 8) intersects R(6, 6) empty", false, closed = true) { it.intersects(4, 8, 6, 6) },
        EquivalenceRow("R(8, 4) rev intersects R(2, 10)", false, slot = true) { it.intersects(8, 4, 2, 10) },
        EquivalenceRow("R(2, 10) intersects R(8, 4) rev", false, slot = true) { it.intersects(2, 10, 8, 4) },
        EquivalenceRow("R(6, 10) intersects R(10, 10)", false, closed = true) { it.intersects(6, 10, 10, 10) },
    )

    val touchesRows = listOf(
        EquivalenceRow("R(4, 8) touches R(6, 10)", true) { it.touches(4, 8, 6, 10) },
        EquivalenceRow("R(4, 8) touches R(8, 10), shared boundary", true) { it.touches(4, 8, 8, 10) },
        EquivalenceRow("R(4, 7) touches R(8, 10), the next day", false, closed = true) { it.touches(4, 7, 8, 10) },
        EquivalenceRow("R(4, 8) touches R(9, 10), the next day", false, closed = true) { it.touches(4, 8, 9, 10) },
        EquivalenceRow("R(4, 8) touches R(6, 6) empty", true) { it.touches(4, 8, 6, 6) },
        EquivalenceRow("R(4, 8) touches R(8, 8) empty, at the end", true) { it.touches(4, 8, 8, 8) },
        EquivalenceRow("R(8, 4) rev touches R(2, 10)", false, slot = true) { it.touches(8, 4, 2, 10) },
        EquivalenceRow("R(4, 8) touches R(7, 5) rev", false, slot = true) { it.touches(4, 8, 7, 5) },
        EquivalenceRow("R(8, 4) rev touches R(5, 7)", false) { it.touches(8, 4, 5, 7) },
        EquivalenceRow("R(6, 10) touches R(10, 10)", true) { it.touches(6, 10, 10, 10) },
        EquivalenceRow("R(0, 4) touches R(2, 10)", true) { it.touches(0, 4, 2, 10) },
        EquivalenceRow("R(0, 4) touches R(5, 10), the next day", false, closed = true) { it.touches(0, 4, 5, 10) },
    )

    val isAdjacentToRows = listOf(
        EquivalenceRow("R(4, 8) isAdjacentTo R(8, 10)", true, closed = false) { it.isAdjacentTo(4, 8, 8, 10) },
        EquivalenceRow("R(8, 10) isAdjacentTo R(4, 8)", true, closed = false) { it.isAdjacentTo(8, 10, 4, 8) },
        EquivalenceRow("R(4, 7) isAdjacentTo R(8, 10)", false, closed = true) { it.isAdjacentTo(4, 7, 8, 10) },
        EquivalenceRow("R(4, 8) isAdjacentTo R(6, 10)", false) { it.isAdjacentTo(4, 8, 6, 10) },
        EquivalenceRow("R(4, 8) isAdjacentTo R(8, 8) empty", false) { it.isAdjacentTo(4, 8, 8, 8) },
        EquivalenceRow("R(8, 8) empty isAdjacentTo R(4, 8)", false) { it.isAdjacentTo(8, 8, 4, 8) },
        EquivalenceRow("R(4, 8) isAdjacentTo R(9, 8) rev", false) { it.isAdjacentTo(4, 8, 9, 8) },
        EquivalenceRow("R(8, 4) rev isAdjacentTo R(4, 6)", false, slot = true) { it.isAdjacentTo(8, 4, 4, 6) },
        EquivalenceRow("R(6, 9) isAdjacentTo R(10, 10)", false, closed = true) { it.isAdjacentTo(6, 9, 10, 10) },
        EquivalenceRow("R(0, 4) isAdjacentTo R(6, 10)", false) { it.isAdjacentTo(0, 4, 6, 10) },
        EquivalenceRow("R(5, 10) isAdjacentTo R(0, 4)", false, closed = true) { it.isAdjacentTo(5, 10, 0, 4) },
    )

    val mergeWithRows = listOf(
        EquivalenceRow("R(4, 8) mergeWith R(6, 10)", listOf(4 to 10)) { it.mergeWith(4, 8, 6, 10) },
        EquivalenceRow("R(4, 8) mergeWith R(8, 10)", listOf(4 to 10)) { it.mergeWith(4, 8, 8, 10) },
        EquivalenceRow("R(4, 7) mergeWith R(8, 10)", listOf(4 to 7, 8 to 10), closed = listOf(4 to 10)) {
            it.mergeWith(4, 7, 8, 10)
        },
        EquivalenceRow("R(8, 10) mergeWith R(2, 4)", listOf(2 to 4, 8 to 10)) { it.mergeWith(8, 10, 2, 4) },
        EquivalenceRow("R(4, 4) empty mergeWith R(2, 6)", listOf(2 to 6)) { it.mergeWith(4, 4, 2, 6) },
        EquivalenceRow("R(4, 8) mergeWith R(7, 5) rev", listOf(4 to 8, 7 to 5), slot = listOf(4 to 28)) {
            it.mergeWith(4, 8, 7, 5)
        },
        EquivalenceRow("R(6, 8) mergeWith R(9, 10)", listOf(6 to 8, 9 to 10), closed = listOf(6 to 10)) {
            it.mergeWith(6, 8, 9, 10)
        },
    )

    val cutAwayRows = listOf(
        EquivalenceRow("R(2, 10) cutAway R(4, 8)", listOf(2 to 4, 8 to 10), closed = listOf(2 to 3, 9 to 10)) {
            it.cutAway(2, 10, 4, 8)
        },
        EquivalenceRow("R(4, 8) cutAway R(6, 10)", listOf(4 to 6), closed = listOf(4 to 5)) {
            it.cutAway(4, 8, 6, 10)
        },
        EquivalenceRow("R(4, 8) cutAway R(2, 6)", listOf(6 to 8), closed = listOf(7 to 8)) { it.cutAway(4, 8, 2, 6) },
        EquivalenceRow("R(4, 8) cutAway R(2, 4), shared boundary", listOf(4 to 8), closed = listOf(5 to 8)) {
            it.cutAway(4, 8, 2, 4)
        },
        EquivalenceRow("R(4, 8) cutAway R(2, 10)", emptyList<Pair<Int, Int>>()) { it.cutAway(4, 8, 2, 10) },
        EquivalenceRow("R(4, 8) cutAway R(9, 10)", listOf(4 to 8)) { it.cutAway(4, 8, 9, 10) },
        EquivalenceRow("R(4, 8) cutAway R(7, 5) rev", listOf(4 to 8), slot = listOf(5 to 7)) {
            it.cutAway(4, 8, 7, 5)
        },
        EquivalenceRow("R(6, 10) cutAway R(8, 8)", listOf(6 to 10), closed = listOf(6 to 7, 9 to 10)) {
            it.cutAway(6, 10, 8, 8)
        },
        EquivalenceRow("R(6, 10) cutAway R(10, 10)", listOf(6 to 10), closed = listOf(6 to 9)) {
            it.cutAway(6, 10, 10, 10)
        },
    )

    // duration in hours, numberOfDays in days
    val lengthRows = listOf(
        EquivalenceRow("R(4, 8)", 4L, closed = 5L) { it.length(4, 8) },
        EquivalenceRow("R(4, 4) empty", 0L, closed = 1L) { it.length(4, 4) },
        EquivalenceRow("R(8, 4) rev", 0L, slot = 20L) { it.length(8, 4) },
        EquivalenceRow("R(0, 10)", 10L, closed = 11L) { it.length(0, 10) },
    )

    listOf(
        "isValid" to isValidRows,
        "contains(point)" to containsPointRows,
        "contains(range)" to containsRangeRows,
        "intersects" to intersectsRows,
        "touches" to touchesRows,
        "isAdjacentTo" to isAdjacentToRows,
        "mergeWith" to mergeWithRows,
        "cutAway" to cutAwayRows,
        "duration / numberOfDays" to lengthRows,
    ).forEach { (family, rows) ->
        allOps.forEach { ops ->
            "${ops.name}: $family" {
                val wrong = rows.mapNotNull { row ->
                    val expected = row.expected(ops.shape)
                    val actual = try {
                        row.run(ops)
                    } catch (e: Exception) {
                        "threw ${e::class.simpleName}"
                    }

                    if (actual == expected) null else "${row.text}: expected $expected, got $actual"
                }

                wrong shouldBe emptyList()
            }
        }
    }
})

/** How a range treats its ends: half-open `[from, to)`, closed `[from, to]`, or a slot on the clock face. */
private enum class EquivalenceShape { HalfOpen, Closed, Slot }

/** One range type, driven by whole numbers. */
private interface EquivalenceOps {
    val name: String
    val shape: EquivalenceShape

    fun isValid(f: Int, t: Int): Boolean
    fun contains(f: Int, t: Int, x: Int): Boolean
    fun containsRange(f: Int, t: Int, a: Int, b: Int): Boolean
    fun intersects(f: Int, t: Int, a: Int, b: Int): Boolean
    fun touches(f: Int, t: Int, a: Int, b: Int): Boolean
    fun isAdjacentTo(f: Int, t: Int, a: Int, b: Int): Boolean
    fun mergeWith(f: Int, t: Int, a: Int, b: Int): List<Pair<Int, Int>>
    fun cutAway(f: Int, t: Int, a: Int, b: Int): List<Pair<Int, Int>>
    fun length(f: Int, t: Int): Long
}

/** One row of a family, with the answer per [EquivalenceShape]. */
private class EquivalenceRow(
    val text: String,
    val halfOpen: Any,
    val closed: Any = halfOpen,
    val slot: Any = halfOpen,
    val run: (EquivalenceOps) -> Any,
) {
    fun expected(shape: EquivalenceShape): Any = when (shape) {
        EquivalenceShape.HalfOpen -> halfOpen
        EquivalenceShape.Closed -> closed
        EquivalenceShape.Slot -> slot
    }
}
