package io.peekandpoke.ultra.slumber.builtin.datetime.kotlinx

import io.peekandpoke.ultra.slumber.Awaker
import io.peekandpoke.ultra.slumber.Slumberer
import io.peekandpoke.ultra.slumber.builtin.datetime.UTC_ID
import io.peekandpoke.ultra.slumber.builtin.datetime.checkedTs
import io.peekandpoke.ultra.slumber.builtin.datetime.toMap
import io.peekandpoke.ultra.slumber.builtin.datetime.tsOrNull
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

/**
 * Awaker for [LocalDateTime] values.
 *
 * Reads `ts` (epoch millis, a whole number within the JavaScript `Date` range) in UTC; any `timezone` entry is
 * ignored (decision 23).
 */
object LocalDateTimeAwaker : Awaker {

    override fun awake(data: Any?, context: Awaker.Context): LocalDateTime? {

        if (data !is Map<*, *>) {
            return null
        }

        return tsOrNull(data)?.let { Instant.fromEpochMilliseconds(it).toLocalDateTime(TimeZone.UTC) }
    }
}

/**
 * Slumberer for [LocalDateTime] values. Writes `{ts: epoch millis (as if UTC), timezone: "UTC", human}`.
 * Precision: milliseconds, below is dropped. Beyond the JavaScript `Date` range is a `SlumbererException`.
 */
object LocalDateTimeSlumberer : Slumberer {

    override fun slumber(data: Any?, context: Slumberer.Context): Map<String, Any>? {

        if (data !is LocalDateTime) {
            return null
        }

        val zoned = data.toInstant(TimeZone.UTC)

        // The literal "UTC", not TimeZone.UTC.id: that was "Z" before kotlinx-datetime 0.7.
        return toMap(context.checkedTs(zoned.toEpochMilliseconds(), data), UTC_ID, zoned.toString())
    }
}
