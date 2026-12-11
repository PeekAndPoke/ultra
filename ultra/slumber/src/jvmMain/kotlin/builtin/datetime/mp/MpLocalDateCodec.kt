package io.peekandpoke.ultra.slumber.builtin.datetime.mp

import io.peekandpoke.ultra.datetime.MpInstant
import io.peekandpoke.ultra.datetime.MpLocalDate
import io.peekandpoke.ultra.slumber.Awaker
import io.peekandpoke.ultra.slumber.Slumberer
import io.peekandpoke.ultra.slumber.builtin.datetime.UTC_ID
import io.peekandpoke.ultra.slumber.builtin.datetime.checkedTs
import io.peekandpoke.ultra.slumber.builtin.datetime.mpUtc
import io.peekandpoke.ultra.slumber.builtin.datetime.toMap
import io.peekandpoke.ultra.slumber.builtin.datetime.tsOrNull

/**
 * Awaker for [MpLocalDate] values. Reads `ts` (epoch millis, a whole number within the JavaScript `Date` range) in
 * UTC; any `timezone` entry is ignored (decision 23).
 */
object MpLocalDateAwaker : Awaker {

    override fun awake(data: Any?, context: Awaker.Context): MpLocalDate? {

        if (data !is Map<*, *>) {
            return null
        }

        return tsOrNull(data)?.let { MpInstant.fromEpochMillis(it).atZone(mpUtc).toLocalDate() }
    }
}

/**
 * Slumberer for [MpLocalDate] values. Writes `{ts: epoch millis at start-of-day UTC, timezone: "UTC", human}`;
 * beyond the JavaScript `Date` range is a `SlumbererException`.
 */
object MpLocalDateSlumberer : Slumberer {

    override fun slumber(data: Any?, context: Slumberer.Context): Map<String, Any>? {

        if (data !is MpLocalDate) {
            return null
        }

        // Built once: MpLocalDate.toIsoString() would build it again.
        val zoned = data.atStartOfDay(mpUtc)

        return toMap(
            ts = context.checkedTs(zoned.toEpochMillis(), data),
            timezone = UTC_ID,
            human = zoned.toIsoString(),
        )
    }
}
