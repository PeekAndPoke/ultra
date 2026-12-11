package io.peekandpoke.ultra.slumber.builtin.datetime.mp

import io.peekandpoke.ultra.datetime.MpInstant
import io.peekandpoke.ultra.slumber.Awaker
import io.peekandpoke.ultra.slumber.Slumberer
import io.peekandpoke.ultra.slumber.builtin.datetime.UTC_ID
import io.peekandpoke.ultra.slumber.builtin.datetime.checkedTs
import io.peekandpoke.ultra.slumber.builtin.datetime.mpUtc
import io.peekandpoke.ultra.slumber.builtin.datetime.toMap
import io.peekandpoke.ultra.slumber.builtin.datetime.tsOrNull

/**
 * Awaker for [MpInstant] values. Reads the `ts` map entry as epoch milliseconds (a whole number within the
 * JavaScript `Date` range); timezone-free by nature.
 */
object MpInstantAwaker : Awaker {

    override fun awake(data: Any?, context: Awaker.Context): MpInstant? {

        if (data !is Map<*, *>) {
            return null
        }

        return tsOrNull(data)?.let { MpInstant.fromEpochMillis(it) }
    }
}

/**
 * Slumberer for [MpInstant] values. Writes `{ts: epoch millis, timezone: "UTC", human: isoString}`. Precision:
 * milliseconds, below is dropped. Beyond the JavaScript `Date` range is a `SlumbererException`.
 */
object MpInstantSlumberer : Slumberer {

    override fun slumber(data: Any?, context: Slumberer.Context): Map<String, Any>? {

        if (data !is MpInstant) {
            return null
        }

        return toMap(
            ts = context.checkedTs(data.toEpochMillis(), data),
            timezone = UTC_ID,
            human = data.atZone(mpUtc).toIsoString(),
        )
    }
}
