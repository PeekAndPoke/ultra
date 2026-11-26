package io.peekandpoke.ultra.datetime

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kotlinx.datetime.TimeZone
import kotlin.time.Duration.Companion.hours

/**
 * ULTRA-00343 batch B: the queries on the five `Partial`s, null read as unbounded (on the slot: the edge of the day).
 *
 * Every query family runs the same rows on every `Partial`, so the rule "the behaviour is equivalent across all types
 * for the same operations" is pinned. A row is written in whole numbers: hours on the instant and zoned axes, days on
 * the date axes, clock hours on the slot. Where a type's nature differs (the closed range includes its end, a slot with
 * `to` before `from` runs overnight), the row says so in its own column.
 */
@Suppress("unused")
class OpenRangeSpec : StringSpec({

    val berlin = MpTimezone.of("Europe/Berlin")
    val newYork = MpTimezone.of("America/New_York")
    val tokyo = MpTimezone.of("Asia/Tokyo")
    val london = MpTimezone.of("Europe/London")

    val baseInstant = MpInstant.parse("2024-01-01T00:00:00Z")
    val baseDate = MpLocalDate.of(2024, 1, 1)

    fun hour(n: Int): MpInstant = baseInstant.plus(n.hours)
    fun day(n: Int): MpLocalDate = baseDate.plusDays(n)
    fun clock(n: Int): MpLocalTime = MpLocalTime.of(n, 0)

    // The instant and zoned rows use a different zone for every role, so the zoned type is checked by instant.
    val instantOps = object : OpenRangeOps {
        override val name = "MpInstantRange.Partial"
        override val shape = OpenRangeShape.HalfOpen
        fun p(f: Int?, t: Int?) = MpInstantRange.Partial(f?.let(::hour), t?.let(::hour))
        override fun flags(f: Int?, t: Int?) = p(f, t).let { listOf(it.hasStart, it.hasEnd, it.isOpen, it.isNotOpen) }
        override fun contains(f: Int?, t: Int?, x: Int) = p(f, t).contains(hour(x).atZone(tokyo))
        override fun containsRange(f: Int?, t: Int?, a: Int, b: Int) =
            p(f, t).contains(MpInstantRange(hour(a), hour(b)))

        override fun containsPartial(f: Int?, t: Int?, of: Int?, ot: Int?) = p(f, t).contains(p(of, ot))
        override fun intersectsRange(f: Int?, t: Int?, a: Int, b: Int) =
            p(f, t).intersects(MpInstantRange(hour(a), hour(b)))

        override fun intersectsPartial(f: Int?, t: Int?, of: Int?, ot: Int?) = p(f, t).intersects(p(of, ot))
    }

    val zonedOps = object : OpenRangeOps {
        override val name = "MpZonedDateTimeRange.Partial"
        override val shape = OpenRangeShape.HalfOpen
        fun p(f: Int?, t: Int?) = MpZonedDateTimeRange.Partial(
            from = f?.let { hour(it).atZone(berlin) },
            to = t?.let { hour(it).atZone(newYork) },
        )

        fun other(f: Int?, t: Int?) = MpZonedDateTimeRange.Partial(
            from = f?.let { hour(it).atZone(london) },
            to = t?.let { hour(it).atZone(MpTimezone.UTC) },
        )

        fun r(a: Int, b: Int) = MpZonedDateTimeRange(hour(a).atZone(MpTimezone.UTC), hour(b).atZone(tokyo))
        override fun flags(f: Int?, t: Int?) = p(f, t).let { listOf(it.hasStart, it.hasEnd, it.isOpen, it.isNotOpen) }
        override fun contains(f: Int?, t: Int?, x: Int) = p(f, t).contains(hour(x).atZone(tokyo))
        override fun containsRange(f: Int?, t: Int?, a: Int, b: Int) = p(f, t).contains(r(a, b))
        override fun containsPartial(f: Int?, t: Int?, of: Int?, ot: Int?) = p(f, t).contains(other(of, ot))
        override fun intersectsRange(f: Int?, t: Int?, a: Int, b: Int) = p(f, t).intersects(r(a, b))
        override fun intersectsPartial(f: Int?, t: Int?, of: Int?, ot: Int?) = p(f, t).intersects(other(of, ot))
    }

    val dateOps = object : OpenRangeOps {
        override val name = "MpLocalDateRange.Partial"
        override val shape = OpenRangeShape.HalfOpen
        fun p(f: Int?, t: Int?) = MpLocalDateRange.Partial(f?.let(::day), t?.let(::day))
        override fun flags(f: Int?, t: Int?) = p(f, t).let { listOf(it.hasStart, it.hasEnd, it.isOpen, it.isNotOpen) }
        override fun contains(f: Int?, t: Int?, x: Int) = p(f, t).contains(day(x))
        override fun containsRange(f: Int?, t: Int?, a: Int, b: Int) =
            p(f, t).contains(MpLocalDateRange(day(a), day(b)))

        override fun containsPartial(f: Int?, t: Int?, of: Int?, ot: Int?) = p(f, t).contains(p(of, ot))
        override fun intersectsRange(f: Int?, t: Int?, a: Int, b: Int) =
            p(f, t).intersects(MpLocalDateRange(day(a), day(b)))

        override fun intersectsPartial(f: Int?, t: Int?, of: Int?, ot: Int?) = p(f, t).intersects(p(of, ot))
    }

    val closedOps = object : OpenRangeOps {
        override val name = "MpClosedLocalDateRange.Partial"
        override val shape = OpenRangeShape.Closed
        fun p(f: Int?, t: Int?) = MpClosedLocalDateRange.Partial(f?.let(::day), t?.let(::day))
        override fun flags(f: Int?, t: Int?) = p(f, t).let { listOf(it.hasStart, it.hasEnd, it.isOpen, it.isNotOpen) }
        override fun contains(f: Int?, t: Int?, x: Int) = p(f, t).contains(day(x))
        override fun containsRange(f: Int?, t: Int?, a: Int, b: Int) =
            p(f, t).contains(MpClosedLocalDateRange(day(a), day(b)))

        override fun containsPartial(f: Int?, t: Int?, of: Int?, ot: Int?) = p(f, t).contains(p(of, ot))
        override fun intersectsRange(f: Int?, t: Int?, a: Int, b: Int) =
            p(f, t).intersects(MpClosedLocalDateRange(day(a), day(b)))

        override fun intersectsPartial(f: Int?, t: Int?, of: Int?, ot: Int?) = p(f, t).intersects(p(of, ot))
    }

    val slotOps = object : OpenRangeOps {
        override val name = "MpLocalTimeSlot.Partial"
        override val shape = OpenRangeShape.Slot
        fun p(f: Int?, t: Int?) = MpLocalTimeSlot.Partial(f?.let(::clock), t?.let(::clock))
        fun s(a: Int, b: Int) = MpLocalTimeSlot.of(clock(a), clock(b))
        override fun flags(f: Int?, t: Int?) = p(f, t).let { listOf(it.hasStart, it.hasEnd, it.isOpen, it.isNotOpen) }
        override fun contains(f: Int?, t: Int?, x: Int) = p(f, t).contains(clock(x))
        override fun containsRange(f: Int?, t: Int?, a: Int, b: Int) = p(f, t).contains(s(a, b))
        override fun containsPartial(f: Int?, t: Int?, of: Int?, ot: Int?) = p(f, t).contains(p(of, ot))
        override fun intersectsRange(f: Int?, t: Int?, a: Int, b: Int) = p(f, t).intersects(s(a, b))
        override fun intersectsPartial(f: Int?, t: Int?, of: Int?, ot: Int?) = p(f, t).intersects(p(of, ot))
    }

    val allOps = listOf(instantOps, zonedOps, dateOps, closedOps, slotOps)

    // halfOpen / closed / slot: the expected answer per shape; closed and slot default to the half-open answer.
    // "rev" = from after to (a range contains nothing, a slot runs overnight); "empty" = from equal to to.

    val flagRows = listOf(
        OpenRangeRow("P() has neither end, open", listOf(false, false, true, false)) { it.flags(null, null) },
        OpenRangeRow("P(4, -) has a start only, open", listOf(true, false, true, false)) { it.flags(4, null) },
        OpenRangeRow("P(-, 8) has an end only, open", listOf(false, true, true, false)) { it.flags(null, 8) },
        OpenRangeRow("P(4, 8) has both, not open", listOf(true, true, false, true)) { it.flags(4, 8) },
        OpenRangeRow("P(8, 4) rev has both, not open", listOf(true, true, false, true)) { it.flags(8, 4) },
    )

    val containsPointRows = listOf(
        OpenRangeRow("P(4, 8) contains 2", false) { it.contains(4, 8, 2) },
        OpenRangeRow("P(4, 8) contains 4 (from)", true) { it.contains(4, 8, 4) },
        OpenRangeRow("P(4, 8) contains 6", true) { it.contains(4, 8, 6) },
        OpenRangeRow("P(4, 8) contains 8 (to)", false, closed = true) { it.contains(4, 8, 8) },
        OpenRangeRow("P(4, 8) contains 10", false) { it.contains(4, 8, 10) },
        OpenRangeRow("P(-, 8) contains 2", true) { it.contains(null, 8, 2) },
        OpenRangeRow("P(-, 8) contains 8 (to)", false, closed = true) { it.contains(null, 8, 8) },
        OpenRangeRow("P(-, 8) contains 10", false) { it.contains(null, 8, 10) },
        OpenRangeRow("P(4, -) contains 2", false) { it.contains(4, null, 2) },
        OpenRangeRow("P(4, -) contains 4 (from)", true) { it.contains(4, null, 4) },
        OpenRangeRow("P(4, -) contains 20", true) { it.contains(4, null, 20) },
        OpenRangeRow("P() contains 2", true) { it.contains(null, null, 2) },
        OpenRangeRow("P() contains 20", true) { it.contains(null, null, 20) },
        OpenRangeRow("P(8, 4) rev contains 6", false) { it.contains(8, 4, 6) },
        OpenRangeRow("P(8, 4) rev contains 10", false, slot = true) { it.contains(8, 4, 10) },
        OpenRangeRow("P(8, 4) rev contains 2", false, slot = true) { it.contains(8, 4, 2) },
        OpenRangeRow("P(4, 4) empty contains 4", false, closed = true) { it.contains(4, 4, 4) },
    )

    val containsRangeRows = listOf(
        OpenRangeRow("P(4, 8) contains R(5, 7)", true) { it.containsRange(4, 8, 5, 7) },
        OpenRangeRow("P(4, 8) contains R(4, 8)", true) { it.containsRange(4, 8, 4, 8) },
        OpenRangeRow("P(4, 8) contains R(3, 7)", false) { it.containsRange(4, 8, 3, 7) },
        OpenRangeRow("P(4, 8) contains R(5, 9)", false) { it.containsRange(4, 8, 5, 9) },
        OpenRangeRow("P(4, 8) contains R(7, 5) rev", false) { it.containsRange(4, 8, 7, 5) },
        OpenRangeRow("P(4, 8) contains R(6, 6) empty", false, closed = true) { it.containsRange(4, 8, 6, 6) },
        OpenRangeRow("P(-, 8) contains R(2, 6)", true) { it.containsRange(null, 8, 2, 6) },
        OpenRangeRow("P(-, 8) contains R(2, 9)", false) { it.containsRange(null, 8, 2, 9) },
        OpenRangeRow("P(4, -) contains R(5, 20)", true) { it.containsRange(4, null, 5, 20) },
        OpenRangeRow("P(4, -) contains R(2, 20)", false) { it.containsRange(4, null, 2, 20) },
        OpenRangeRow("P() contains R(2, 20)", true) { it.containsRange(null, null, 2, 20) },
        OpenRangeRow("P() contains R(7, 5) rev", false, slot = true) { it.containsRange(null, null, 7, 5) },
        OpenRangeRow("P(8, 4) rev contains R(5, 7)", false) { it.containsRange(8, 4, 5, 7) },
        OpenRangeRow("P(8, 4) rev contains R(9, 10)", false, slot = true) { it.containsRange(8, 4, 9, 10) },
        OpenRangeRow("P(4, 4) empty contains R(4, 4) empty", false, closed = true) { it.containsRange(4, 4, 4, 4) },
    )

    val containsPartialRows = listOf(
        OpenRangeRow("P(4, 8) contains P(5, 7)", true) { it.containsPartial(4, 8, 5, 7) },
        OpenRangeRow("P(4, 8) contains P(4, 8)", true) { it.containsPartial(4, 8, 4, 8) },
        OpenRangeRow("P(4, 8) contains P(5, -)", false) { it.containsPartial(4, 8, 5, null) },
        OpenRangeRow("P(4, 8) contains P(-, 7)", false) { it.containsPartial(4, 8, null, 7) },
        OpenRangeRow("P(4, 8) contains P()", false) { it.containsPartial(4, 8, null, null) },
        OpenRangeRow("P(4, -) contains P(5, -)", true) { it.containsPartial(4, null, 5, null) },
        OpenRangeRow("P(4, -) contains P(3, -)", false) { it.containsPartial(4, null, 3, null) },
        OpenRangeRow("P(4, -) contains P(5, 7)", true) { it.containsPartial(4, null, 5, 7) },
        OpenRangeRow("P(-, 8) contains P(-, 6)", true) { it.containsPartial(null, 8, null, 6) },
        OpenRangeRow("P(-, 8) contains P(-, 9)", false) { it.containsPartial(null, 8, null, 9) },
        OpenRangeRow("P() contains P()", true) { it.containsPartial(null, null, null, null) },
        OpenRangeRow("P() contains P(4, 8)", true) { it.containsPartial(null, null, 4, 8) },
        OpenRangeRow("P(4, 8) contains P(7, 5) rev", false) { it.containsPartial(4, 8, 7, 5) },
        OpenRangeRow("P(8, 4) rev contains P(5, 7)", false) { it.containsPartial(8, 4, 5, 7) },
        OpenRangeRow("P(8, 4) rev contains P(9, 10)", false, slot = true) { it.containsPartial(8, 4, 9, 10) },
        OpenRangeRow("P() contains P(7, 5) rev", false, slot = true) { it.containsPartial(null, null, 7, 5) },
        OpenRangeRow("P(4, 8) contains P(6, 6) empty", false, closed = true) { it.containsPartial(4, 8, 6, 6) },
    )

    val intersectsRangeRows = listOf(
        OpenRangeRow("P(4, 8) intersects R(6, 10)", true) { it.intersectsRange(4, 8, 6, 10) },
        OpenRangeRow("P(4, 8) intersects R(8, 10), shared boundary", false, closed = true) {
            it.intersectsRange(4, 8, 8, 10)
        },
        OpenRangeRow("P(4, 8) intersects R(2, 4), shared boundary", false, closed = true) {
            it.intersectsRange(4, 8, 2, 4)
        },
        OpenRangeRow("P(4, 8) intersects R(10, 12)", false) { it.intersectsRange(4, 8, 10, 12) },
        OpenRangeRow("P(4, 8) intersects R(2, 12)", true) { it.intersectsRange(4, 8, 2, 12) },
        OpenRangeRow("P(4, 8) intersects R(5, 7)", true) { it.intersectsRange(4, 8, 5, 7) },
        OpenRangeRow("P(-, 8) intersects R(2, 3)", true) { it.intersectsRange(null, 8, 2, 3) },
        OpenRangeRow("P(-, 8) intersects R(10, 12)", false) { it.intersectsRange(null, 8, 10, 12) },
        OpenRangeRow("P(4, -) intersects R(10, 12)", true) { it.intersectsRange(4, null, 10, 12) },
        OpenRangeRow("P(4, -) intersects R(2, 3)", false) { it.intersectsRange(4, null, 2, 3) },
        OpenRangeRow("P(4, -) intersects R(2, 4), shared boundary", false, closed = true) {
            it.intersectsRange(4, null, 2, 4)
        },
        OpenRangeRow("P(-, 4) intersects R(4, 6), shared boundary", false, closed = true) {
            it.intersectsRange(null, 4, 4, 6)
        },
        OpenRangeRow("P() intersects R(2, 3)", true) { it.intersectsRange(null, null, 2, 3) },
        OpenRangeRow("P(4, 8) intersects R(7, 5) rev", false, slot = true) { it.intersectsRange(4, 8, 7, 5) },
        OpenRangeRow("P(8, 4) rev intersects R(5, 7)", false) { it.intersectsRange(8, 4, 5, 7) },
        OpenRangeRow("P(8, 4) rev intersects R(2, 3)", false, slot = true) { it.intersectsRange(8, 4, 2, 3) },
        OpenRangeRow("P(8, 4) rev intersects R(2, 10)", false, slot = true) { it.intersectsRange(8, 4, 2, 10) },
        OpenRangeRow("P(4, 8) intersects R(6, 6) empty", false, closed = true) { it.intersectsRange(4, 8, 6, 6) },
        OpenRangeRow("P(6, 6) empty intersects R(4, 8)", false, closed = true) { it.intersectsRange(6, 6, 4, 8) },
    )

    val intersectsPartialRows = listOf(
        OpenRangeRow("P(4, 8) intersects P(6, 10)", true) { it.intersectsPartial(4, 8, 6, 10) },
        OpenRangeRow("P(4, 8) intersects P(8, -), shared boundary", false, closed = true) {
            it.intersectsPartial(4, 8, 8, null)
        },
        OpenRangeRow("P(4, 8) intersects P(-, 4), shared boundary", false, closed = true) {
            it.intersectsPartial(4, 8, null, 4)
        },
        OpenRangeRow("P(4, 8) intersects P(-, 5)", true) { it.intersectsPartial(4, 8, null, 5) },
        OpenRangeRow("P(4, 8) intersects P(9, -)", false) { it.intersectsPartial(4, 8, 9, null) },
        OpenRangeRow("P(-, 4) intersects P(4, -), shared boundary", false, closed = true) {
            it.intersectsPartial(null, 4, 4, null)
        },
        OpenRangeRow("P(-, 4) intersects P(6, -)", false) { it.intersectsPartial(null, 4, 6, null) },
        OpenRangeRow("P(-, 8) intersects P(-, 2)", true) { it.intersectsPartial(null, 8, null, 2) },
        OpenRangeRow("P(4, -) intersects P(10, -)", true) { it.intersectsPartial(4, null, 10, null) },
        OpenRangeRow("P() intersects P()", true) { it.intersectsPartial(null, null, null, null) },
        OpenRangeRow("P() intersects P(4, 4) empty", false, closed = true) { it.intersectsPartial(null, null, 4, 4) },
        OpenRangeRow("P(8, 4) rev intersects P()", false, slot = true) { it.intersectsPartial(8, 4, null, null) },
        OpenRangeRow("P() intersects P(8, 4) rev", false, slot = true) { it.intersectsPartial(null, null, 8, 4) },
        OpenRangeRow("P(4, 8) intersects P(8, 4) rev", false) { it.intersectsPartial(4, 8, 8, 4) },
    )

    listOf(
        "hasStart, hasEnd, isOpen, isNotOpen" to flagRows,
        "contains(point)" to containsPointRows,
        "contains(range)" to containsRangeRows,
        "contains(partial)" to containsPartialRows,
        "intersects(range)" to intersectsRangeRows,
        "intersects(partial)" to intersectsPartialRows,
    ).forEach { (family, rows) ->
        allOps.forEach { ops ->
            "${ops.name}: $family" {
                val wrong = rows.mapNotNull { row ->
                    val expected = row.expected(ops.shape)
                    val actual = row.run(ops)

                    if (actual == expected) null else "${row.text}: expected $expected, got $actual"
                }

                wrong shouldBe emptyList()
            }
        }
    }

    // //  Zoned: by instant  //////////////////////////////////////////////////////////////////////////////////////////

    "MpZonedDateTimeRange.Partial: one instant in two zones is one point" {
        val t = MpInstant.parse("2024-07-01T10:00:00Z")
        val tBerlin = t.atZone(berlin)
        val tUtc = t.atZone(MpTimezone.UTC)
        val tNewYork = t.atZone(newYork)
        val later = t.plus(1.hours).atZone(MpTimezone.UTC)

        MpZonedDateTimeRange.Partial(from = tBerlin).contains(tUtc) shouldBe true
        MpZonedDateTimeRange.Partial(to = tNewYork).contains(tUtc) shouldBe false
        MpZonedDateTimeRange.Partial(from = tBerlin).contains(MpZonedDateTimeRange(tUtc, later)) shouldBe true
        MpZonedDateTimeRange.Partial(from = tBerlin).contains(MpZonedDateTimeRange.Partial(from = tUtc)) shouldBe true
        MpZonedDateTimeRange.Partial(to = tUtc).contains(MpZonedDateTimeRange.Partial(to = tBerlin)) shouldBe true
        MpZonedDateTimeRange.Partial(to = tBerlin).intersects(MpZonedDateTimeRange(tUtc, later)) shouldBe false
        MpZonedDateTimeRange.Partial(to = tBerlin).intersects(MpZonedDateTimeRange.Partial(from = tUtc)) shouldBe false
        // from and to are one instant: empty, whatever the zones
        MpZonedDateTimeRange.Partial(from = tUtc, to = tBerlin).contains(tUtc) shouldBe false
        MpZonedDateTimeRange.Partial(from = tBerlin, to = tUtc).contains(tUtc) shouldBe false
        MpZonedDateTimeRange.Partial(from = tUtc, to = tBerlin)
            .intersects(MpZonedDateTimeRange.Partial()) shouldBe false
    }

    "MpZonedDateTimeRange.Partial: contains a local date-time at a zone" {
        val partial = MpZonedDateTimeRange.Partial(from = MpInstant.parse("2024-07-01T10:00:00Z").atZone(newYork))

        partial.contains(MpLocalDateTime.of(2024, 7, 1, 12, 0), berlin) shouldBe true
        partial.contains(MpLocalDateTime.of(2024, 7, 1, 11, 59), berlin) shouldBe false
        partial.contains(MpLocalDateTime.of(2024, 7, 1, 12, 0), TimeZone.of("+02:00")) shouldBe true
        partial.contains(MpLocalDateTime.of(2024, 7, 1, 11, 59), TimeZone.of("+02:00")) shouldBe false
    }

    // //  Closed: the last date  //////////////////////////////////////////////////////////////////////////////////////

    "MpClosedLocalDateRange.Partial: queries on the last date the platform has do not throw" {
        val last = MpLocalDate.of(999_999_999, 12, 31)
        val partial = MpClosedLocalDateRange.Partial(from = last.minusDays(10), to = last)

        partial.contains(last) shouldBe true
        partial.contains(MpClosedLocalDateRange(last, last)) shouldBe true
        partial.contains(MpClosedLocalDateRange.Partial(from = last, to = last)) shouldBe true
        partial.intersects(MpClosedLocalDateRange(last, last)) shouldBe true
        partial.intersects(MpClosedLocalDateRange.Partial(from = last)) shouldBe true
        MpClosedLocalDateRange.Partial(from = last).contains(last) shouldBe true
    }

    // //  Slot: a null end is the edge of the day (S1, S2)  /////////////////////////////////////////////////////////

    "MpLocalTimeSlot.Partial: no start is 00:00, no end is 24:00" {
        val whole = MpLocalTimeSlot.Partial()

        whole.contains(MpLocalTime.Min) shouldBe true
        whole.contains(clock(12)) shouldBe true
        whole.contains(MpLocalTime.of(23, 59)) shouldBe true
        whole.contains(MpLocalTime.EndOfDay) shouldBe true
        whole.contains(MpLocalTimeSlot.completeDay) shouldBe true
        MpLocalTimeSlot.Partial(from = MpLocalTime.Min).contains(clock(12)) shouldBe true
        MpLocalTimeSlot.Partial(to = MpLocalTime.EndOfDay).contains(clock(12)) shouldBe true

        val lateEvening = MpLocalTimeSlot.Partial(from = clock(22))

        lateEvening.contains(clock(23)) shouldBe true
        lateEvening.contains(clock(21)) shouldBe false
        lateEvening.contains(clock(1)) shouldBe false
        lateEvening.contains(MpLocalTime.EndOfDay) shouldBe false
        lateEvening.contains(MpLocalTimeSlot.of(clock(22), clock(2))) shouldBe false
        lateEvening.intersects(MpLocalTimeSlot.of(clock(0), clock(1))) shouldBe false

        val earlyMorning = MpLocalTimeSlot.Partial(to = clock(6))

        earlyMorning.contains(MpLocalTime.Min) shouldBe true
        earlyMorning.contains(MpLocalTime.of(5, 59)) shouldBe true
        earlyMorning.contains(clock(6)) shouldBe false
    }

    "MpLocalTimeSlot.Partial: equal ends are an empty slot, also with a null end" {
        MpLocalTimeSlot.Partial(to = MpLocalTime.Min).contains(MpLocalTime.Min) shouldBe false
        MpLocalTimeSlot.Partial(to = MpLocalTime.Min).contains(clock(12)) shouldBe false
        MpLocalTimeSlot.Partial(from = MpLocalTime.EndOfDay).contains(clock(12)) shouldBe false
        MpLocalTimeSlot.Partial(clock(10), clock(10)).intersects(MpLocalTimeSlot.Partial()) shouldBe false
    }

    "MpLocalTimeSlot.Partial: answers as the slot of(from, to) when both ends are set" {
        val night = MpLocalTimeSlot.Partial(clock(22), clock(2))
        val slot = MpLocalTimeSlot.of(clock(22), clock(2))

        listOf(21, 22, 23, 0, 1, 2, 3).map { night.contains(clock(it)) } shouldBe
                listOf(21, 22, 23, 0, 1, 2, 3).map { slot.contains(clock(it)) }

        night.contains(MpLocalTimeSlot.of(clock(23), clock(1))) shouldBe true
        night.intersects(MpLocalTimeSlot.of(clock(1), clock(3))) shouldBe true
        night.intersects(MpLocalTimeSlot.of(clock(2), clock(3))) shouldBe false
    }

    "MpLocalTimeSlot: beginningAt and endingAt give the Partial; completeDay stays the whole day" {
        MpLocalTimeSlot.beginningAt(clock(22)) shouldBe MpLocalTimeSlot.Partial(from = clock(22), to = null)
        MpLocalTimeSlot.endingAt(clock(6)) shouldBe MpLocalTimeSlot.Partial(from = null, to = clock(6))
        MpLocalTimeSlot.Partial(from = clock(10)).asValidRange() shouldBe null
        MpLocalTimeSlot.completeDay shouldBe MpLocalTimeSlot.of(MpLocalTime.Min, MpLocalTime.EndOfDay)
    }

    // //  Defaults and the form check  ////////////////////////////////////////////////////////////////////////////////

    "every Partial: the ends default to null; empty is the Partial without ends; asValidRange needs both" {
        MpInstantRange.Partial() shouldBe MpInstantRange.Partial.empty
        MpZonedDateTimeRange.Partial() shouldBe MpZonedDateTimeRange.Partial.empty
        MpLocalDateRange.Partial() shouldBe MpLocalDateRange.Partial.empty
        MpClosedLocalDateRange.Partial() shouldBe MpClosedLocalDateRange.Partial.empty
        MpLocalTimeSlot.Partial() shouldBe MpLocalTimeSlot.Partial.empty

        MpInstantRange.Partial(from = hour(1)).asValidRange() shouldBe null
        MpLocalDateRange.Partial(to = day(1)).asValidRange() shouldBe null
    }

    // //  Conversions keep a null end null  //////////////////////////////////////////////////////////////////////////

    "MpInstantRange.Partial.atZone keeps a null end null" {
        val x = hour(1)
        val y = hour(5)

        MpInstantRange.Partial(from = x).atZone(berlin) shouldBe
                MpZonedDateTimeRange.Partial(from = x.atZone(berlin), to = null)
        // kotlinx TimeZone by offset: the JS tests run without a zone database for kotlinx
        MpInstantRange.Partial(to = y).atZone(TimeZone.of("-05:00")) shouldBe
                MpZonedDateTimeRange.Partial(from = null, to = y.atZone(MpTimezone.of("-05:00")))
        MpInstantRange.Partial().atZone(berlin) shouldBe MpZonedDateTimeRange.Partial()
        MpInstantRange.Partial(x, y).atZone(berlin).asValidRange() shouldBe MpInstantRange(x, y).atZone(berlin)
    }

    "MpZonedDateTimeRange.Partial.atZone and toInstantRange keep a null end null" {
        val x = hour(1).atZone(berlin)
        val y = hour(5).atZone(newYork)

        MpZonedDateTimeRange.Partial(from = x).atZone(tokyo) shouldBe
                MpZonedDateTimeRange.Partial(from = x.atZone(tokyo), to = null)
        MpZonedDateTimeRange.Partial(to = y).atZone(TimeZone.of("+09:00")) shouldBe
                MpZonedDateTimeRange.Partial(from = null, to = y.atZone(MpTimezone.of("+09:00")))
        MpZonedDateTimeRange.Partial().atZone(tokyo) shouldBe MpZonedDateTimeRange.Partial()
        MpZonedDateTimeRange.Partial(x, y).atZone(tokyo).asValidRange() shouldBe
                MpZonedDateTimeRange(x, y).atZone(tokyo)

        MpZonedDateTimeRange.Partial(from = x).toInstantRange() shouldBe
                MpInstantRange.Partial(from = hour(1), to = null)
        MpZonedDateTimeRange.Partial(to = y).toInstantRange() shouldBe
                MpInstantRange.Partial(from = null, to = hour(5))
        MpZonedDateTimeRange.Partial().toInstantRange() shouldBe MpInstantRange.Partial()
        MpZonedDateTimeRange.Partial(x, y).toInstantRange().asValidRange() shouldBe
                MpZonedDateTimeRange(x, y).toInstantRange()
    }

    "MpLocalDateRange.Partial.asClosedRange and MpClosedLocalDateRange.Partial.asOpenRange keep a null end null" {
        MpLocalDateRange.Partial(day(1), day(5)).asClosedRange shouldBe MpClosedLocalDateRange.Partial(day(1), day(4))
        MpLocalDateRange.Partial(from = day(1)).asClosedRange shouldBe
                MpClosedLocalDateRange.Partial(from = day(1), to = null)
        MpLocalDateRange.Partial(to = day(5)).asClosedRange shouldBe
                MpClosedLocalDateRange.Partial(from = null, to = day(4))
        MpLocalDateRange.Partial().asClosedRange shouldBe MpClosedLocalDateRange.Partial()

        MpClosedLocalDateRange.Partial(day(1), day(4)).asOpenRange shouldBe MpLocalDateRange.Partial(day(1), day(5))
        MpClosedLocalDateRange.Partial(from = day(1)).asOpenRange shouldBe
                MpLocalDateRange.Partial(from = day(1), to = null)
        MpClosedLocalDateRange.Partial(to = day(4)).asOpenRange shouldBe
                MpLocalDateRange.Partial(from = null, to = day(5))
        MpClosedLocalDateRange.Partial().asOpenRange shouldBe MpLocalDateRange.Partial()

        // the same days as the two-ended conversions
        MpLocalDateRange.Partial(day(1), day(5)).asClosedRange.asValidRange() shouldBe
                MpLocalDateRange(day(1), day(5)).asClosedRange
        MpClosedLocalDateRange.Partial(day(1), day(4)).asOpenRange.asValidRange() shouldBe
                MpClosedLocalDateRange(day(1), day(4)).asOpenRange
    }
})

/** How a `Partial` treats its ends: half-open `[from, to)`, closed `[from, to]`, or a slot on the clock face. */
private enum class OpenRangeShape { HalfOpen, Closed, Slot }

/** One `Partial` type, driven by whole numbers; a null is a missing end. */
private interface OpenRangeOps {
    val name: String
    val shape: OpenRangeShape

    fun flags(f: Int?, t: Int?): List<Boolean>
    fun contains(f: Int?, t: Int?, x: Int): Boolean
    fun containsRange(f: Int?, t: Int?, a: Int, b: Int): Boolean
    fun containsPartial(f: Int?, t: Int?, of: Int?, ot: Int?): Boolean
    fun intersectsRange(f: Int?, t: Int?, a: Int, b: Int): Boolean
    fun intersectsPartial(f: Int?, t: Int?, of: Int?, ot: Int?): Boolean
}

/** One row of a query family, with the answer per [OpenRangeShape]. */
private class OpenRangeRow(
    val text: String,
    val halfOpen: Any,
    val closed: Any = halfOpen,
    val slot: Any = halfOpen,
    val run: (OpenRangeOps) -> Any,
) {
    fun expected(shape: OpenRangeShape): Any = when (shape) {
        OpenRangeShape.HalfOpen -> halfOpen
        OpenRangeShape.Closed -> closed
        OpenRangeShape.Slot -> slot
    }
}
