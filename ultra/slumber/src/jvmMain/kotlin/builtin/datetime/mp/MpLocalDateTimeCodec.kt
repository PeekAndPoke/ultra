package io.peekandpoke.ultra.slumber.builtin.datetime.mp

import io.peekandpoke.ultra.datetime.MpInstant
import io.peekandpoke.ultra.datetime.MpLocalDateTime
import io.peekandpoke.ultra.slumber.Awaker
import io.peekandpoke.ultra.slumber.Slumberer
import io.peekandpoke.ultra.slumber.builtin.datetime.UTC_ID
import io.peekandpoke.ultra.slumber.builtin.datetime.checkedTs
import io.peekandpoke.ultra.slumber.builtin.datetime.mpUtc
import io.peekandpoke.ultra.slumber.builtin.datetime.toMap
import io.peekandpoke.ultra.slumber.builtin.datetime.tsOrNull

/**
 * Awaker for [MpLocalDateTime] values. Reads `ts` (epoch millis, a whole number within the JavaScript `Date` range)
 * in UTC; any `timezone` entry is ignored (decision 23).
 */
object MpLocalDateTimeAwaker : Awaker {

    override fun awake(data: Any?, context: Awaker.Context): MpLocalDateTime? {

        if (data !is Map<*, *>) {
            return null
        }

        return tsOrNull(data)?.let { MpInstant.fromEpochMillis(it).atZone(mpUtc).datetime }
    }
}

/**
 * Slumberer for [MpLocalDateTime] values. Writes `{ts: epoch millis (as if UTC), timezone: "UTC", human}`.
 * Precision: milliseconds, below is dropped. Beyond the JavaScript `Date` range is a `SlumbererException`.
 */
object MpLocalDateTimeSlumberer : Slumberer {

    override fun slumber(data: Any?, context: Slumberer.Context): Map<String, Any>? {

        if (data !is MpLocalDateTime) {
            return null
        }

        // Built once: MpLocalDateTime.toIsoString() would build it again.
        val zoned = data.atZone(mpUtc)

        return toMap(
            ts = context.checkedTs(zoned.toEpochMillis(), data),
            timezone = UTC_ID,
            human = zoned.toIsoString(),
        )
    }
}
