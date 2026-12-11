package io.peekandpoke.ultra.slumber.builtin.datetime.javatime

import io.peekandpoke.ultra.slumber.Awaker
import io.peekandpoke.ultra.slumber.Slumberer
import io.peekandpoke.ultra.slumber.builtin.datetime.UTC_ID
import io.peekandpoke.ultra.slumber.builtin.datetime.checkedTs
import io.peekandpoke.ultra.slumber.builtin.datetime.toMap
import io.peekandpoke.ultra.slumber.builtin.datetime.tsOrNull
import io.peekandpoke.ultra.slumber.builtin.datetime.utc
import java.time.Instant
import java.time.LocalDate

/**
 * Awaker for [LocalDate] values.
 *
 * Reads the `ts` map entry as epoch milliseconds (a whole number within the JavaScript `Date` range) and always
 * interprets it in UTC: any `timezone` entry is ignored (decision 23).
 */
object LocalDateAwaker : Awaker {

    override fun awake(data: Any?, context: Awaker.Context): LocalDate? {

        if (data !is Map<*, *>) {
            return null
        }

        return tsOrNull(data)?.let { LocalDate.ofInstant(Instant.ofEpochMilli(it), utc) }
    }
}

/**
 * Slumberer for [LocalDate] values. Writes `{ts: epoch millis at start-of-day UTC, timezone: "UTC", human}`;
 * beyond the JavaScript `Date` range is a `SlumbererException`.
 */
object LocalDateSlumberer : Slumberer {

    override fun slumber(data: Any?, context: Slumberer.Context): Map<String, Any>? {

        if (data !is LocalDate) {
            return null
        }

        val zoned = data.atStartOfDay(utc)

        return toMap(context.checkedTs(zoned.toInstant(), data), UTC_ID, zoned.toString())
    }
}
