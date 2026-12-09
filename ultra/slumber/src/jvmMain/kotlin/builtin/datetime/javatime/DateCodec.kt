package io.peekandpoke.ultra.slumber.builtin.datetime.javatime

import io.peekandpoke.ultra.slumber.Awaker
import io.peekandpoke.ultra.slumber.Slumberer
import io.peekandpoke.ultra.slumber.builtin.datetime.UTC_ID
import io.peekandpoke.ultra.slumber.builtin.datetime.checkedTs
import io.peekandpoke.ultra.slumber.builtin.datetime.toMap
import io.peekandpoke.ultra.slumber.builtin.datetime.tsOrNull
import java.time.Instant
import java.util.Date

/**
 * Awaker for [Date] values. Reads the `ts` map entry as epoch milliseconds (a whole number within the JavaScript
 * `Date` range); any `timezone` entry is ignored. Precision: milliseconds.
 */
object DateAwaker : Awaker {

    override fun awake(data: Any?, context: Awaker.Context): Date? {

        if (data !is Map<*, *>) {
            return null
        }

        return tsOrNull(data)?.let { Date(it) }
    }
}

/**
 * Slumberer for [Date] values. Writes `{ts: epoch millis, timezone: "UTC", human: ISO-8601 in UTC}`; a value
 * beyond the JavaScript `Date` range is a `SlumbererException`.
 */
object DateSlumberer : Slumberer {

    override fun slumber(data: Any?, context: Slumberer.Context): Map<String, Any>? {

        if (data !is Date) {
            return null
        }

        // data.time, not toInstant(): java.sql.Date and java.sql.Time throw on toInstant().
        val ts = context.checkedTs(data.time, data)

        return toMap(ts, UTC_ID, Instant.ofEpochMilli(ts).toString())
    }
}
