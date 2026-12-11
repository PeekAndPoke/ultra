package io.peekandpoke.ultra.slumber.builtin.datetime.javatime

import io.peekandpoke.ultra.slumber.Awaker
import io.peekandpoke.ultra.slumber.Slumberer
import io.peekandpoke.ultra.slumber.builtin.datetime.TIMEZONE
import io.peekandpoke.ultra.slumber.builtin.datetime.checkedTs
import io.peekandpoke.ultra.slumber.builtin.datetime.javaZoneOrNull
import io.peekandpoke.ultra.slumber.builtin.datetime.toMap
import io.peekandpoke.ultra.slumber.builtin.datetime.tsOrNull
import java.time.Instant
import java.time.ZonedDateTime

/**
 * Awaker for [ZonedDateTime] values. Reads `{ts: epoch millis, timezone: zone id string}`: a whole `ts` within the
 * JavaScript `Date` range and a zone java.time knows.
 */
object ZonedDateTimeAwaker : Awaker {

    override fun awake(data: Any?, context: Awaker.Context): ZonedDateTime? {

        if (data !is Map<*, *>) {
            return null
        }

        val ts = tsOrNull(data) ?: return null
        val timezone = javaZoneOrNull(data[TIMEZONE]) ?: return null

        return ZonedDateTime.ofInstant(Instant.ofEpochMilli(ts), timezone)
    }
}

/**
 * Slumberer for [ZonedDateTime] values. Writes `{ts: epoch millis, timezone: zone id string, human}`. Precision:
 * milliseconds, below is dropped. Beyond the JavaScript `Date` range is a `SlumbererException`.
 */
object ZonedDateTimeSlumberer : Slumberer {

    override fun slumber(data: Any?, context: Slumberer.Context): Map<String, Any>? {

        if (data !is ZonedDateTime) {
            return null
        }

        return toMap(context.checkedTs(data.toInstant(), data), data.zone.id, data.toString())
    }
}
