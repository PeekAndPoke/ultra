package io.peekandpoke.ultra.datetime

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import kotlin.time.Duration.Companion.hours

/**
 * ULTRA-00211, delta round 3: an [MpZonedDateTimeRange] compares its endpoints by instant in every ordering predicate,
 * so none depends on the zone of an endpoint (the `compareTo` tie-break orders one instant in two zones by local time
 * and zone id). `isAdjacentTo` compares by instant too (ULTRA-00343 D2); `equals` goes by equality, so there the zones
 * must match.
 */
@Suppress("unused")
class MpZonedDateTimeRangeZoneSpec : StringSpec({

    val utc = MpTimezone.UTC
    val berlin = MpTimezone.of("Europe/Berlin")
    val newYork = MpTimezone.of("America/New_York")
    val london = MpTimezone.of("Europe/London")

    fun at(iso: String, zone: MpTimezone) = MpInstant.parse(iso).atZone(zone)

    listOf(newYork, berlin, london).forEach { zone ->
        "beginningAt(x).atZone(${zone.id}): no end, open" {
            val range = MpZonedDateTimeRange.beginningAt(at("2022-07-01T10:00:00Z", berlin)).atZone(zone)

            range.to shouldBe null
            range.hasEnd shouldBe false
            range.isOpen shouldBe true
        }

        "forever.atZone(${zone.id}): no start, no end" {
            val range = MpZonedDateTimeRange.forever.atZone(zone)

            range.hasStart shouldBe false
            range.hasEnd shouldBe false
        }
    }

    listOf(berlin to utc, utc to berlin).forEach { (zoneA, zoneB) ->
        "[10:00Z, 12:00Z] in ${zoneA.id} and [12:00Z, 14:00Z] in ${zoneB.id}: touch, do not intersect" {
            val a = MpZonedDateTimeRange(at("2022-07-01T10:00:00Z", zoneA), at("2022-07-01T12:00:00Z", zoneA))
            val b = MpZonedDateTimeRange(at("2022-07-01T12:00:00Z", zoneB), at("2022-07-01T14:00:00Z", zoneB))

            a.intersects(b) shouldBe false
            b.intersects(a) shouldBe false
            a.touches(b) shouldBe true
            b.touches(a) shouldBe true
        }
    }

    "[10:00Z, 12:00Z] in Berlin contains [10:00Z, 11:00Z] in UTC" {
        val outer = MpZonedDateTimeRange(at("2022-07-01T10:00:00Z", berlin), at("2022-07-01T12:00:00Z", berlin))
        val inner = MpZonedDateTimeRange(at("2022-07-01T10:00:00Z", utc), at("2022-07-01T11:00:00Z", utc))

        outer.contains(inner) shouldBe true
    }

    "from and to one instant in two zones: never valid, in both orders" {
        val inUtc = at("2022-07-01T10:00:00Z", utc)
        val inBerlin = at("2022-07-01T10:00:00Z", berlin)

        MpZonedDateTimeRange(inUtc, inBerlin).isValid shouldBe false
        MpZonedDateTimeRange(inBerlin, inUtc).isValid shouldBe false
        MpZonedDateTimeRange.Partial(inUtc, inBerlin).asValidRange() shouldBe null
        MpZonedDateTimeRange.Partial(inBerlin, inUtc).asValidRange() shouldBe null
    }

    "compareTo(period): one hour from UTC to Berlin equals one hour" {
        val range = MpZonedDateTimeRange(at("2022-07-01T10:00:00Z", utc), at("2022-07-01T11:00:00Z", berlin))

        range.compareTo(MpDateTimePeriod.of(1.hours)) shouldBe 0
    }

    "mergeWith keeps this range's endpoints on a tie" {
        val a = MpZonedDateTimeRange(at("2022-07-01T10:00:00Z", utc), at("2022-07-01T12:00:00Z", utc))
        val b = MpZonedDateTimeRange(at("2022-07-01T10:00:00Z", berlin), at("2022-07-01T12:00:00Z", berlin))

        a.mergeWith(b) shouldBe listOf(a)
        b.mergeWith(a) shouldBe listOf(b)
    }

    "a range stored after atZone(New York) decodes without an end (kotlinx Json)" {
        val range = MpZonedDateTimeRange.beginningAt(at("2022-07-01T10:00:00Z", berlin)).atZone(newYork)

        val decoded = Json.decodeFromString(
            MpZonedDateTimeRange.Partial.serializer(),
            Json.encodeToString(MpZonedDateTimeRange.Partial.serializer(), range),
        )

        decoded.hasEnd shouldBe false
        decoded shouldBe range
    }

    "DateTimeRangeConverter keeps its ends in the zone, also at the old sentinel instants (no clamp)" {
        val plusOne = MpTimezone.of("+01:00")
        // -10000-01-01T01:00+01:00 is the instant of the old Genesis, +10000-01-01T01:00+01:00 that of the old Doomsday
        val converter = DateTimeRangeConverter(plusOne, MpLocalDate.of(-10000, 1, 1), MpLocalDate.of(10000, 1, 1))

        val range = converter.fromHourToHour(fromHour = 1, toHour = 1)

        range.from shouldBe MpLocalDate.of(-10000, 1, 1).atTime(MpLocalTime.of(1, 0), plusOne)
        range.to shouldBe MpLocalDate.of(10000, 1, 1).atTime(MpLocalTime.of(1, 0), plusOne)

        val past = DateTimeRangeConverter(plusOne, MpLocalDate.of(-10000, 1, 1), MpLocalDate.of(-10000, 1, 1))
            .fromHourToHour(fromHour = 0, toHour = 1)

        past.from shouldBe MpLocalDate.of(-10000, 1, 1).atStartOfDay(plusOne)
    }

    // delta round 4: tests that kill the remaining zoned-comparison mutants

    "[10:00Z, 12:00Z] in UTC contains [11:00Z, 12:00Z] in Berlin (the to half)" {
        val outer = MpZonedDateTimeRange(at("2022-07-01T10:00:00Z", utc), at("2022-07-01T12:00:00Z", utc))
        val inner = MpZonedDateTimeRange(at("2022-07-01T11:00:00Z", berlin), at("2022-07-01T12:00:00Z", berlin))

        outer.contains(inner) shouldBe true
    }

    "DateTimeRangeConverter: an end at the old Doomsday's instant (23:00-01:00 on 9999-12-31) stays in its zone" {
        val minusOne = MpTimezone.of("-01:00")
        val converter = DateTimeRangeConverter(minusOne, MpLocalDate.of(2020, 1, 1), MpLocalDate.of(9999, 12, 31))

        converter.fromHourToHour(fromHour = 0, toHour = 23).to shouldBe
                MpLocalDate.of(9999, 12, 31).atTime(MpLocalTime.of(23, 0), minusOne)
    }

    "mergeWith of ranges that do not touch sorts by the instant of from, stable on a tie" {
        val first = MpZonedDateTimeRange(at("2022-07-01T10:00:00Z", berlin), at("2022-07-01T05:00:00Z", berlin))
        val second = MpZonedDateTimeRange(at("2022-07-01T10:00:00Z", utc), at("2022-07-01T20:00:00Z", utc))

        first.touches(second) shouldBe false
        first.mergeWith(second) shouldBe listOf(first, second)
    }

    "isAdjacentTo compares by instant: one instant in two zones is adjacent, in both directions (ULTRA-00343 D2)" {
        val a = MpZonedDateTimeRange(at("2022-07-01T10:00:00Z", utc), at("2022-07-01T12:00:00Z", utc))
        val b = MpZonedDateTimeRange(at("2022-07-01T12:00:00Z", berlin), at("2022-07-01T14:00:00Z", berlin))
        val c = MpZonedDateTimeRange(at("2022-07-01T13:00:00Z", berlin), at("2022-07-01T14:00:00Z", berlin))

        a.touches(b) shouldBe true
        a.isAdjacentTo(b) shouldBe true
        b.isAdjacentTo(a) shouldBe true
        a.isAdjacentTo(c) shouldBe false
        c.isAdjacentTo(a) shouldBe false
    }

    "cutAway with nothing to cut returns this range, both zones kept (ULTRA-00343 D6)" {
        val range = MpZonedDateTimeRange(at("2022-07-01T10:00:00Z", berlin), at("2022-07-01T12:00:00Z", newYork))
        val far = MpZonedDateTimeRange(at("2022-07-02T10:00:00Z", utc), at("2022-07-02T12:00:00Z", utc))
        val reversed = MpZonedDateTimeRange(at("2022-07-01T12:00:00Z", berlin), at("2022-07-01T10:00:00Z", newYork))
        val inside = MpZonedDateTimeRange(at("2022-07-01T10:30:00Z", utc), at("2022-07-01T11:00:00Z", utc))

        range.cutAway(far) shouldBe listOf(range)
        range.cutAway(reversed) shouldBe listOf(range)
        reversed.cutAway(inside) shouldBe listOf(reversed)
        // something cut: the pieces in the zone of from, as before
        range.cutAway(inside) shouldBe listOf(
            MpZonedDateTimeRange(at("2022-07-01T10:00:00Z", berlin), at("2022-07-01T10:30:00Z", berlin)),
            MpZonedDateTimeRange(at("2022-07-01T11:00:00Z", berlin), at("2022-07-01T12:00:00Z", berlin)),
        )
    }
})
