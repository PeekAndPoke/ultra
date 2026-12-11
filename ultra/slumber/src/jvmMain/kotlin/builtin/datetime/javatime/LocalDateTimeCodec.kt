package io.peekandpoke.ultra.slumber.builtin.datetime.javatime

import io.peekandpoke.ultra.slumber.Awaker
import io.peekandpoke.ultra.slumber.Slumberer
import io.peekandpoke.ultra.slumber.builtin.datetime.UTC_ID
import io.peekandpoke.ultra.slumber.builtin.datetime.checkedTs
import io.peekandpoke.ultra.slumber.builtin.datetime.toMap
import io.peekandpoke.ultra.slumber.builtin.datetime.tsOrNull
import io.peekandpoke.ultra.slumber.builtin.datetime.utc
import java.time.Instant
import java.time.LocalDateTime

/**
 * Awaker for [LocalDateTime] values.
 *
 * Reads the `ts` map entry as epoch milliseconds (a whole number within the JavaScript `Date` range) and always
 * interprets it in UTC: any `timezone` entry is ignored (decision 23).
 */
object LocalDateTimeAwaker : Awaker {

    override fun awake(data: Any?, context: Awaker.Context): LocalDateTime? {

        if (data !is Map<*, *>) {
            return null
        }

        return tsOrNull(data)?.let { LocalDateTime.ofInstant(Instant.ofEpochMilli(it), utc) }
    }
}

/**
 * Slumberer for [LocalDateTime] values. Writes `{ts: epoch millis (as if UTC), timezone: "UTC", human}`. Precision:
 * milliseconds, below is dropped. Beyond the JavaScript `Date` range is a `SlumbererException`.
 */
object LocalDateTimeSlumberer : Slumberer {

    override fun slumber(data: Any?, context: Slumberer.Context): Map<String, Any>? {

        if (data !is LocalDateTime) {
            return null
        }

        val zoned = data.atZone(utc)

        return toMap(context.checkedTs(zoned.toInstant(), data), UTC_ID, zoned.toString())
    }
}
