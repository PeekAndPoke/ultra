package io.peekandpoke.ultra.slumber.builtin.datetime.javatime

import io.peekandpoke.ultra.slumber.Awaker
import io.peekandpoke.ultra.slumber.Slumberer
import io.peekandpoke.ultra.slumber.builtin.datetime.UTC_ID
import io.peekandpoke.ultra.slumber.builtin.datetime.checkedTs
import io.peekandpoke.ultra.slumber.builtin.datetime.toMap
import io.peekandpoke.ultra.slumber.builtin.datetime.tsOrNull
import java.time.Instant

/**
 * Awaker for [Instant] values. Reads the `ts` map entry as epoch milliseconds (a whole number within the JavaScript
 * `Date` range); timezone-free by nature.
 */
object InstantAwaker : Awaker {

    override fun awake(data: Any?, context: Awaker.Context): Instant? {

        if (data !is Map<*, *>) {
            return null
        }

        return tsOrNull(data)?.let { Instant.ofEpochMilli(it) }
    }
}

/**
 * Slumberer for [Instant] values. Writes `{ts: epoch millis, timezone: "UTC", human}`. Precision: milliseconds,
 * below is dropped. Beyond the JavaScript `Date` range is a `SlumbererException`.
 */
object InstantSlumberer : Slumberer {

    override fun slumber(data: Any?, context: Slumberer.Context): Map<String, Any>? {

        if (data !is Instant) {
            return null
        }

        return toMap(context.checkedTs(data, data), UTC_ID, data.toString())
    }
}
