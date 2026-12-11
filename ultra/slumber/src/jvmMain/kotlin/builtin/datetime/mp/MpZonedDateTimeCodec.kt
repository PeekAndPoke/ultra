package io.peekandpoke.ultra.slumber.builtin.datetime.mp

import io.peekandpoke.ultra.datetime.MpInstant
import io.peekandpoke.ultra.datetime.MpZonedDateTime
import io.peekandpoke.ultra.slumber.Awaker
import io.peekandpoke.ultra.slumber.Slumberer
import io.peekandpoke.ultra.slumber.builtin.datetime.TIMEZONE
import io.peekandpoke.ultra.slumber.builtin.datetime.checkedTs
import io.peekandpoke.ultra.slumber.builtin.datetime.mpTimezoneOrNull
import io.peekandpoke.ultra.slumber.builtin.datetime.toMap
import io.peekandpoke.ultra.slumber.builtin.datetime.tsOrNull

/**
 * Awaker for [MpZonedDateTime] values. Reads `ts` (epoch millis, a whole number within the JavaScript `Date` range)
 * and a required `timezone` zone id string; null without both.
 */
object MpZonedDateTimeAwaker : Awaker {

    override fun awake(data: Any?, context: Awaker.Context): MpZonedDateTime? {

        if (data !is Map<*, *>) {
            return null
        }

        val ts = tsOrNull(data) ?: return null
        val timezone = mpTimezoneOrNull(data[TIMEZONE]) ?: return null

        // ts is the instant: rebuilding from the local time would move the second half of a DST overlap
        return MpInstant.fromEpochMillis(ts).atZone(timezone)
    }
}

/**
 * Slumberer for [MpZonedDateTime] values. Writes `{ts: epoch millis, timezone: zone id string, human: isoString}`.
 * Precision: milliseconds. Beyond the JavaScript `Date` range is a `SlumbererException`.
 */
object MpZonedDateTimeSlumberer : Slumberer {

    override fun slumber(data: Any?, context: Slumberer.Context): Map<String, Any>? {

        if (data !is MpZonedDateTime) {
            return null
        }

        return toMap(
            ts = context.checkedTs(data.toEpochMillis(), data),
            timezone = data.timezone.id,
            human = data.toIsoString(),
        )
    }
}
