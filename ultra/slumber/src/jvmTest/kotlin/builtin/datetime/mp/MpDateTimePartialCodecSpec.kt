package io.peekandpoke.ultra.slumber.builtin.datetime.mp

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.peekandpoke.ultra.datetime.MpClosedLocalDateRange
import io.peekandpoke.ultra.datetime.MpInstant
import io.peekandpoke.ultra.datetime.MpInstantRange
import io.peekandpoke.ultra.datetime.MpLocalDate
import io.peekandpoke.ultra.datetime.MpLocalDateRange
import io.peekandpoke.ultra.datetime.MpLocalTime
import io.peekandpoke.ultra.datetime.MpLocalTimeSlot
import io.peekandpoke.ultra.datetime.MpTimezone
import io.peekandpoke.ultra.datetime.MpZonedDateTimeRange
import io.peekandpoke.ultra.slumber.Codec
import io.peekandpoke.ultra.slumber.awake
import io.peekandpoke.ultra.slumber.slumber
import kotlin.reflect.KClass

/**
 * ULTRA-00343 batch B: slumber (karango, monko) writes a null end of a `Partial` as `to = null` and reads a missing
 * key and an explicit null alike as null. Unchanged by the null defaults; pinned for all five `Partial`s.
 */
class MpDateTimePartialCodecSpec : StringSpec({

    val codec = Codec.default

    fun <P : Any, X : Any> rows(name: String, cls: KClass<P>, make: (X?, X?) -> P, x: X, y: X) {
        val xs = codec.slumber(x)
        val ys = codec.slumber(y)

        "$name: every end is written, a null end as null" {
            codec.slumber(make(x, null)) shouldBe mapOf("from" to xs, "to" to null)
            codec.slumber(make(null, y)) shouldBe mapOf("from" to null, "to" to ys)
            codec.slumber(make(null, null)) shouldBe mapOf("from" to null, "to" to null)
            codec.slumber(make(x, y)) shouldBe mapOf("from" to xs, "to" to ys)
        }

        "$name: a missing key and an explicit null both read as null; both ends round-trip" {
            codec.awake(cls, mapOf("from" to xs)) shouldBe make(x, null)
            codec.awake(cls, mapOf("to" to ys)) shouldBe make(null, y)
            codec.awake(cls, emptyMap<String, Any?>()) shouldBe make(null, null)
            codec.awake(cls, mapOf("from" to xs, "to" to null)) shouldBe make(x, null)
            codec.awake(cls, mapOf("from" to null, "to" to null)) shouldBe make(null, null)
            codec.awake(cls, codec.slumber(make(x, y))) shouldBe make(x, y)
        }
    }

    val instantX = MpInstant.parse("2024-07-01T10:00:00Z")
    val instantY = MpInstant.parse("2024-07-02T10:00:00Z")

    rows(
        "MpInstantRange.Partial", MpInstantRange.Partial::class,
        { f, t -> MpInstantRange.Partial(from = f, to = t) }, instantX, instantY,
    )

    rows(
        "MpZonedDateTimeRange.Partial", MpZonedDateTimeRange.Partial::class,
        { f, t -> MpZonedDateTimeRange.Partial(from = f, to = t) },
        instantX.atZone(MpTimezone.of("Europe/Berlin")), instantY.atZone(MpTimezone.of("America/New_York")),
    )

    rows(
        "MpLocalDateRange.Partial", MpLocalDateRange.Partial::class,
        { f, t -> MpLocalDateRange.Partial(from = f, to = t) }, MpLocalDate.of(2024, 7, 1), MpLocalDate.of(2024, 7, 5),
    )

    rows(
        "MpClosedLocalDateRange.Partial", MpClosedLocalDateRange.Partial::class,
        { f, t -> MpClosedLocalDateRange.Partial(from = f, to = t) },
        MpLocalDate.of(2024, 7, 1), MpLocalDate.of(2024, 7, 5),
    )

    "MpLocalTimeSlot.Partial: the ends are bare numbers, a null end is null" {
        codec.slumber(MpLocalTimeSlot.Partial(from = MpLocalTime.of(10, 0), to = null)) shouldBe
                mapOf("from" to 36_000_000L, "to" to null)
    }

    rows(
        "MpLocalTimeSlot.Partial", MpLocalTimeSlot.Partial::class,
        { f, t -> MpLocalTimeSlot.Partial(from = f, to = t) }, MpLocalTime.of(10, 0), MpLocalTime.of(12, 0),
    )
})
