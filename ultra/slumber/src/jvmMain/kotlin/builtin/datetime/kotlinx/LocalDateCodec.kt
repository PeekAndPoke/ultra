package io.peekandpoke.ultra.slumber.builtin.datetime.kotlinx

import io.peekandpoke.ultra.slumber.Awaker
import io.peekandpoke.ultra.slumber.Slumberer
import io.peekandpoke.ultra.slumber.builtin.datetime.UTC_ID
import io.peekandpoke.ultra.slumber.builtin.datetime.checkedTs
import io.peekandpoke.ultra.slumber.builtin.datetime.toMap
import io.peekandpoke.ultra.slumber.builtin.datetime.tsOrNull
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

/**
 * Awaker for [LocalDate] values.
 *
 * Reads `ts` (epoch millis, a whole number within the JavaScript `Date` range) in UTC; any `timezone` entry is
 * ignored (decision 23).
 */
object LocalDateAwaker : Awaker {

    override fun awake(data: Any?, context: Awaker.Context): LocalDate? {

        if (data !is Map<*, *>) {
            return null
        }

        return tsOrNull(data)?.let { Instant.fromEpochMilliseconds(it).toLocalDateTime(TimeZone.UTC).date }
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

        val zoned = data.atStartOfDayIn(TimeZone.UTC)

        return toMap(context.checkedTs(zoned.toEpochMilliseconds(), data), UTC_ID, zoned.toString())
    }
}
