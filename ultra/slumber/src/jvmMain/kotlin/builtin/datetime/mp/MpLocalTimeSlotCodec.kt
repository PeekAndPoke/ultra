package io.peekandpoke.ultra.slumber.builtin.datetime.mp

import io.peekandpoke.ultra.datetime.MpLocalTimeSlot
import io.peekandpoke.ultra.datetime.MpLocalTimeSlotRawData
import io.peekandpoke.ultra.datetime.toRawData
import io.peekandpoke.ultra.datetime.toSlotOrNull
import io.peekandpoke.ultra.slumber.Awaker
import io.peekandpoke.ultra.slumber.Slumberer
import io.peekandpoke.ultra.slumber.builtin.datetime.wholeOrNull

/**
 * Awaker for [MpLocalTimeSlot] values. Reads `{from, duration, to}` in milliseconds and decodes through
 * [toSlotOrNull]: `to` only when `duration` is absent (the old `{from, to}`). Null when `from` is missing, when
 * `duration` is present but not a whole number within the Long range (also an explicit null, a fraction, NaN or
 * Infinity; decision 38), or when both `duration` and `to` are missing. A whole duration beyond
 * `MpLocalTimeSlot.MAX_DURATION_MILLIS` is cut to it by the slot itself; a negative one gives an empty slot.
 */
object MpLocalTimeSlotAwaker : Awaker {

    override fun awake(data: Any?, context: Awaker.Context): MpLocalTimeSlot? {

        if (data !is Map<*, *>) {
            return null
        }

        // from and to are read as MpLocalTime values (exactly one day is 24:00, every other whole number wraps, a
        // fraction is refused), then handed to the shared rule as milliseconds of the day
        val from = data["from"]?.let { MpLocalTimeAwaker.awake(it, context) }?.inWholeMilliSeconds() ?: return null
        val to = data["to"]?.let { MpLocalTimeAwaker.awake(it, context) }?.inWholeMilliSeconds()?.toLong()

        val raw = when {
            data.containsKey("duration") -> MpLocalTimeSlotRawData(
                from = from.toLong(),
                // Long.MIN_VALUE marks "absent" in the raw shape: any negative duration is an empty slot anyway.
                duration = wholeOrNull(data["duration"])?.coerceAtLeast(Long.MIN_VALUE + 1) ?: return null,
                to = to,
            )

            else -> MpLocalTimeSlotRawData(from = from.toLong(), to = to)
        }

        return raw.toSlotOrNull()
    }
}

/** Slumberer for [MpLocalTimeSlot] values. Writes `{from, duration, to}` in milliseconds, `to` derived. */
object MpLocalTimeSlotSlumberer : Slumberer {

    override fun slumber(data: Any?, context: Slumberer.Context): Map<String, Any?>? {

        if (data !is MpLocalTimeSlot) {
            return null
        }

        val raw = data.toRawData()

        return mapOf("from" to raw.from, "duration" to raw.duration, "to" to raw.to)
    }
}
