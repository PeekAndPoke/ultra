package io.peekandpoke.ultra.slumber.builtin.datetime

import io.peekandpoke.ultra.datetime.MpTimezone
import io.peekandpoke.ultra.slumber.Slumberer
import io.peekandpoke.ultra.slumber.SlumbererException
import io.peekandpoke.ultra.slumber.builtin.primitive.ExactNumbers
import kotlinx.datetime.IllegalTimeZoneException
import kotlinx.datetime.TimeZone
import java.time.DateTimeException
import java.time.Instant
import java.time.ZoneId

/*
 * Shared utilities of the date/time codecs.
 *
 * Reading: an awaker returns null for input it cannot read, and Slumber then refuses it with an `AwakerException`
 * naming the path. The factories underneath THROW instead, which a request body turned into a 500 (ULTRA-00294).
 */

/** The `java.time` UTC zone, used by the `javatime` codecs as their fixed slumbering zone. */
internal val utc: ZoneId = ZoneId.of("UTC")

/** The [MpTimezone] UTC zone, built once: [MpTimezone.UTC] allocates on every call. */
internal val mpUtc: MpTimezone = MpTimezone.UTC

/** The zone id every date slumberer writes for a value without a zone of its own. */
internal const val UTC_ID = "UTC"

/**
 * The largest `ts` Slumber reads or writes, in epoch milliseconds: the range of a JavaScript `Date`
 * (ULTRA-00340 decision 25).
 */
internal const val MAX_TS = 8_640_000_000_000_000L

/** The longest zone id read, as in `TimezoneEngine` of ultra/datetime. */
private const val MAX_ZONE_ID_LENGTH = 64

/** Map key for the epoch-millisecond timestamp. */
internal const val TS = "ts"

/** Map key for the zone id string. */
internal const val TIMEZONE = "timezone"

/** Map key for the debug-only human-readable rendering; never read back by any Awaker. */
internal const val HUMAN = "human"

/**
 * The `ts` entry of [data] as epoch milliseconds, or null (decisions 25 and 26): only a Number holding a whole
 * value within +/-[MAX_TS]. A fraction, NaN, Infinity or a number beyond that range gives null.
 */
internal fun tsOrNull(data: Map<*, *>): Long? = wholeOrNull(data[TS])?.takeIf { it in -MAX_TS..MAX_TS }

/** [data] as a [Long] when it is a Number holding a whole value within the Long range, else null (decision 26). */
internal fun wholeOrNull(data: Any?): Long? = (data as? Number)?.let { ExactNumbers.toLong(it) }

/** [id] when it is a String that may name a zone: at most 64 characters, and not "SYSTEM" (decision 28). */
private fun zoneIdText(id: Any?): String? =
    (id as? String)?.takeIf { it.length <= MAX_ZONE_ID_LENGTH && it != "SYSTEM" }

/** The `java.time` zone [id] names; null when it is no String or names no zone. */
internal fun javaZoneOrNull(id: Any?): ZoneId? = zoneIdText(id)?.let {
    try {
        ZoneId.of(it)
    } catch (_: DateTimeException) {
        null
    }
}

/** Whether kotlinx knows the zone [id]. */
private fun isKotlinxZone(id: String): Boolean = try {
    TimeZone.of(id)
    true
} catch (_: IllegalTimeZoneException) {
    false
}

/**
 * The [MpTimezone] [id] names; null when it is no String or names no zone that kotlinx, which computes with it,
 * knows (decision 27). `"UTC"` takes a fast path.
 */
internal fun mpTimezoneOrNull(id: Any?): MpTimezone? = when (val text = zoneIdText(id)) {
    null -> null
    UTC_ID -> mpUtc
    else -> MpTimezone.of(text).takeIf { isKotlinxZone(it.id) }
}

/** [ts] when it is within +/-[MAX_TS]; else a [SlumbererException] for [data] (decision 25). */
internal fun Slumberer.Context.checkedTs(ts: Long, data: Any): Long = when (ts) {
    in -MAX_TS..MAX_TS -> ts
    else -> throw SlumbererException(
        message = "Value at path '$path' is outside the date range Slumber stores " +
            "(+/-$MAX_TS ms around the epoch, as a JavaScript Date)",
        input = data,
    )
}

/** The epoch millis of [instant], checked as by the other [checkedTs]; `toEpochMilli` alone may throw. */
internal fun Slumberer.Context.checkedTs(instant: Instant, data: Any): Long = checkedTs(
    ts = try {
        instant.toEpochMilli()
    } catch (_: ArithmeticException) {
        Long.MAX_VALUE
    },
    data = data,
)

/** Builds the shared `{ts, timezone, human}` wire map used by the date/time slumberers in this package. */
internal fun toMap(ts: Long, timezone: String, human: String): Map<String, Any> = mapOf(
    TS to ts,
    TIMEZONE to timezone,
    HUMAN to human,
)
