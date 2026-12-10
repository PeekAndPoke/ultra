package io.peekandpoke.ultra.slumber.adjudication

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.peekandpoke.ultra.datetime.MpInstant
import io.peekandpoke.ultra.datetime.MpLocalDate
import io.peekandpoke.ultra.datetime.MpLocalDateTime
import io.peekandpoke.ultra.datetime.MpLocalTime
import io.peekandpoke.ultra.datetime.MpLocalTimeSlot
import io.peekandpoke.ultra.datetime.MpTimezone
import io.peekandpoke.ultra.datetime.MpZonedDateTime
import io.peekandpoke.ultra.slumber.AwakerException
import io.peekandpoke.ultra.slumber.Codec
import io.peekandpoke.ultra.slumber.SlumbererException
import io.peekandpoke.ultra.slumber.awake
import io.peekandpoke.ultra.slumber.matrix.shouldEqualStrictly
import io.peekandpoke.ultra.slumber.slumber
import java.math.BigDecimal
import java.math.BigInteger
import java.sql.Date as SqlDate
import java.sql.Time as SqlTime
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.Date
import java.util.TimeZone
import kotlin.reflect.KType
import kotlin.reflect.typeOf
import kotlinx.datetime.LocalDate as KxLocalDate
import kotlinx.datetime.LocalDateTime as KxLocalDateTime

// ULTRA-00340 step D, cluster C-12: datetime. Fixed in batch F7; the tests are its regression tests.

data class C12Zone(val zone: ZoneId)

data class C12ZoneOpt(val zone: ZoneId?)

data class C12Offset(val zone: ZoneOffset)

data class C12Tz(val zone: MpTimezone)

data class C12TzOpt(val zone: MpTimezone?)

/** The largest `ts` every date codec reads and writes: the JavaScript `Date` range (decision 25), written out. */
private const val JS_MAX = 8_640_000_000_000_000L

/**
 * Step D of ULTRA-00340, cluster C-12, after fix batch F7. Each test states the correct behaviour; the decision
 * numbers are those of the ticket's "Step E decisions".
 */
class C12DatetimeSpec : StringSpec({

    val codec = Codec.default

    /** Every type that reads `{ts, timezone}`, with a zone the zoned ones accept. */
    val tsTypes: List<KType> = listOf(
        typeOf<Date>(), typeOf<Instant>(), typeOf<LocalDate>(), typeOf<LocalDateTime>(), typeOf<ZonedDateTime>(),
        typeOf<KxLocalDate>(), typeOf<KxLocalDateTime>(),
        typeOf<MpInstant>(), typeOf<MpLocalDate>(), typeOf<MpLocalDateTime>(), typeOf<MpZonedDateTime>(),
    )

    // Zones //////////////////////////////////////////////////////////////////////////////////////////////////////

    "P5A-1 P5B-1: a ZoneId holding an offset zone round-trips" {
        val zones = listOf(ZoneOffset.UTC, ZoneId.of("+02:00"), ZoneId.of("UTC+02:00"), ZoneId.of("UT"))

        zones.forEach { zone ->
            codec.awake(C12Zone::class, codec.slumber(C12Zone(zone))) shouldEqualStrictly C12Zone(zone)
            codec.awake(C12ZoneOpt::class, codec.slumber(C12ZoneOpt(zone))) shouldEqualStrictly C12ZoneOpt(zone)
        }

        codec.slumber(C12Zone(ZoneOffset.UTC)) shouldEqualStrictly mapOf("zone" to "Z")
    }

    "H4 P5B-8a: a field declared ZoneOffset round-trips and refuses a region id" {
        codec.awake(C12Offset::class, codec.slumber(C12Offset(ZoneOffset.ofHours(2)))) shouldEqualStrictly
                C12Offset(ZoneOffset.ofHours(2))
        codec.awake(C12Offset::class, mapOf("zone" to "Z")) shouldEqualStrictly C12Offset(ZoneOffset.UTC)

        shouldThrow<AwakerException> { codec.awake(C12Offset::class, mapOf("zone" to "Europe/Berlin")) }
        shouldThrow<AwakerException> { codec.awake(C12Offset::class, mapOf("zone" to "+99:00")) }
    }

    "P5A-6 P5C-2 H7 (decision 27): MpTimezone accepts only a zone kotlinx knows, with a length cap" {
        shouldThrow<AwakerException> { codec.awake(C12Tz::class, mapOf("zone" to "Mars/Olympus_Mons")) }
        // Strict (decision 1, F3): refused in a nullable field too (was null).
        shouldThrow<AwakerException> { codec.awake(C12TzOpt::class, mapOf("zone" to "Mars/Olympus_Mons")) }

        // 65 characters, a valid offset id would be shorter: refused before any lookup.
        shouldThrow<AwakerException> { codec.awake(C12Tz::class, mapOf("zone" to "A".repeat(65))) }

        listOf("Europe/Berlin", "UTC", "+02:00", "UTC+02:00").forEach { id ->
            codec.awake(C12Tz::class, mapOf("zone" to id)) shouldEqualStrictly C12Tz(MpTimezone.of(id))
        }
        codec.awake(C12Tz::class, mapOf("zone" to "Z")) shouldEqualStrictly C12Tz(MpTimezone.UTC)
    }

    "decision 39: an MpTimezone the reader would refuse is refused on write too" {
        listOf("Mars/Olympus_Mons", "A".repeat(65), "").forEach { id ->
            val tz = MpTimezone.of(id)

            shouldThrow<SlumbererException> { codec.slumber(C12Tz(tz)) }
            shouldThrow<SlumbererException> { codec.slumber(C12TzOpt(tz)) }
            shouldThrow<SlumbererException> { codec.slumber(typeOf<MpTimezone>(), tz) }
        }

        listOf("Europe/Berlin", "UTC", "+02:00").forEach { id ->
            codec.slumber(C12Tz(MpTimezone.of(id))) shouldEqualStrictly mapOf("zone" to id)
        }

        // An MpZonedDateTime cannot hold such a zone: it computes its wall-clock time on construction.
        shouldThrow<Exception> { MpZonedDateTime.fromEpochMillis(0, MpTimezone.of("Mars/Olympus_Mons")) }
    }

    "P5C-5a (decision 28): the zone SYSTEM is refused by every awaker that reads a zone" {
        val doc = mapOf("ts" to 0L, "timezone" to "SYSTEM")

        shouldThrow<AwakerException> { codec.awake(typeOf<MpZonedDateTime>(), doc) }
        shouldThrow<AwakerException> { codec.awake(typeOf<ZonedDateTime>(), doc) }
        shouldThrow<AwakerException> { codec.awake(typeOf<MpTimezone>(), "SYSTEM") }
        shouldThrow<AwakerException> { codec.awake(typeOf<ZoneId>(), "SYSTEM") }
    }

    // The ts number //////////////////////////////////////////////////////////////////////////////////////////////

    "P5A-4 P5B-5 P5C-4: a ts outside the Long range is refused, not wrapped or saturated, by every awaker" {
        val bad = listOf(
            BigInteger.TWO.pow(64) + BigInteger.valueOf(5), BigDecimal("1e100"), 1e300, Double.POSITIVE_INFINITY,
            Double.NEGATIVE_INFINITY, Double.NaN, Float.NaN,
        )

        tsTypes.forEach { type ->
            bad.forEach { ts ->
                shouldThrow<AwakerException> { codec.awake(type, mapOf("ts" to ts, "timezone" to "UTC")) }
            }
        }
    }

    "P5A-4 P5C-4 (decision 26): a fractional ts is refused, a whole one in any Number type is read" {
        tsTypes.forEach { type ->
            listOf(0.9, -0.9, 0.5f, BigDecimal("1.5")).forEach { ts ->
                shouldThrow<AwakerException> { codec.awake(type, mapOf("ts" to ts, "timezone" to "UTC")) }
            }
        }

        listOf<Number>(1000, 1000L, 1000.0, 1000.0f, BigInteger.valueOf(1000), BigDecimal("1000.000")).forEach { ts ->
            codec.awake(typeOf<Date>(), mapOf("ts" to ts, "timezone" to "UTC")) shouldEqualStrictly Date(1000)
        }

        // A numeric String is no ts, as before.
        shouldThrow<AwakerException> { codec.awake(typeOf<Date>(), mapOf("ts" to "1000", "timezone" to "UTC")) }
    }

    "P5C-1 (decision 25): every awaker reads a ts up to the JS Date range and refuses one beyond" {
        tsTypes.forEach { type ->
            listOf(JS_MAX, -JS_MAX).forEach { ts ->
                val awoken = codec.awake(type, mapOf("ts" to ts, "timezone" to "Europe/Berlin"))
                (codec.slumber(type, awoken) as Map<*, *>)["ts"] shouldEqualStrictly ts
            }
            listOf(JS_MAX + 1, -JS_MAX - 1, Long.MAX_VALUE, Long.MIN_VALUE).forEach { ts ->
                shouldThrow<AwakerException> {
                    codec.awake(type, mapOf("ts" to ts, "timezone" to "Europe/Berlin"))
                }
            }
        }

        // The case of step D: the JVM awoke it in the year 287168.
        val beyondJs = mapOf("ts" to 9_000_000_000_000_000L, "timezone" to "Europe/Berlin")
        shouldThrow<AwakerException> { codec.awake(typeOf<MpZonedDateTime>(), beyondJs) }
    }

    "P5A-3 (decision 26): java.time LocalTime reads whole seconds of the day only" {
        listOf(-0.9, 0.5, 86399.9, 86400, -1, Double.NaN, 1e300).forEach { secs ->
            shouldThrow<AwakerException> { codec.awake(typeOf<LocalTime>(), secs) }
        }

        codec.awake(typeOf<LocalTime>(), 86399.0) shouldEqualStrictly LocalTime.of(23, 59, 59)
        codec.awake(typeOf<LocalTime>(), BigInteger.ZERO) shouldEqualStrictly LocalTime.MIDNIGHT
    }

    "P5A-4 (decision 26): MpLocalTime reads whole milliseconds only, and still wraps a whole number into the day" {
        listOf(0.5, -0.9, 86_400_000.5, Double.NaN, Double.MAX_VALUE, 9.223372036854775808E18).forEach { millis ->
            shouldThrow<AwakerException> { codec.awake(typeOf<MpLocalTime>(), millis) }
        }

        codec.awake(typeOf<MpLocalTime>(), 86_400_000.0) shouldEqualStrictly MpLocalTime.EndOfDay
        codec.awake(typeOf<MpLocalTime>(), -1000L) shouldEqualStrictly MpLocalTime.of(23, 59, 59)
        codec.awake(typeOf<MpLocalTime>(), 4_294_967_296L) shouldEqualStrictly MpLocalTime.of(17, 2, 47, 296)

        // A slot reads its from and to the same way.
        shouldThrow<AwakerException> {
            codec.awake(typeOf<MpLocalTimeSlot>(), mapOf("from" to 0.5, "duration" to 1000L))
        }
        codec.awake(typeOf<MpLocalTimeSlot>(), mapOf("from" to 1000.0, "duration" to 1000L)) shouldEqualStrictly
                MpLocalTimeSlot.of(MpLocalTime.ofMilliSeconds(1000), MpLocalTime.ofMilliSeconds(2000))
    }

    // Values beyond the range ////////////////////////////////////////////////////////////////////////////////////

    "P5A-2 P5B-4 (decision 25): slumbering a java.time value beyond the JS Date range raises a SlumbererException" {
        listOf<Any>(
            Instant.MAX, Instant.MIN, LocalDate.MAX, LocalDate.MIN, LocalDateTime.MAX,
            Instant.ofEpochMilli(JS_MAX + 1), Date(JS_MAX + 1), Date(Long.MIN_VALUE),
            ZonedDateTime.ofInstant(Instant.ofEpochMilli(-JS_MAX - 1), ZoneId.of("Europe/Berlin")),
        ).forEach { value ->
            shouldThrow<SlumbererException> { codec.slumber(mapOf("v" to value)) }
            shouldThrow<SlumbererException> { codec.slumber(value) }
        }

        // The edge is written.
        (codec.slumber(Instant.ofEpochMilli(JS_MAX)) as Map<*, *>)["ts"] shouldEqualStrictly JS_MAX
    }

    "P5A-2 P5B-4 (decision 25): an Mp or kotlinx date beyond the JS Date range is refused at slumber" {
        listOf<Pair<KType, Any>>(
            typeOf<MpLocalDate>() to MpLocalDate.of(999_999_999, 12, 31),
            typeOf<KxLocalDate>() to KxLocalDate(300_000_000, 1, 1),
            typeOf<KxLocalDateTime>() to KxLocalDateTime(300_000, 1, 1, 0, 0),
            typeOf<MpLocalDateTime>() to MpLocalDateTime.of(300_000, 1, 1),
            typeOf<MpInstant>() to MpInstant.fromEpochMillis(JS_MAX + 1),
            typeOf<MpZonedDateTime>() to MpInstant.fromEpochMillis(-JS_MAX - 1).atZone(MpTimezone.of("Europe/Berlin")),
        ).forEach { (type, value) ->
            shouldThrow<SlumbererException> { codec.slumber(type, value) }
            shouldThrow<SlumbererException> { codec.slumber(mapOf("v" to value)) }
        }
    }

    "P5C-3 (decision 25): the lowest Long ts is refused on read" {
        shouldThrow<AwakerException> {
            codec.awake(typeOf<LocalDate>(), mapOf("ts" to Long.MIN_VALUE, "timezone" to "UTC"))
        }
    }

    // Shapes /////////////////////////////////////////////////////////////////////////////////////////////////////

    "P5A-7 P5B-9 P5C-5b H6 (decision 21): the human text of a java.util.Date is ISO-8601 in UTC, whatever the JVM zone" {
        val date = Date(1_649_116_800_000L)
        val original = TimeZone.getDefault()

        val (berlin, utc) = try {
            TimeZone.setDefault(TimeZone.getTimeZone("Europe/Berlin"))
            val b = codec.slumber(date)
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
            b to codec.slumber(date)
        } finally {
            TimeZone.setDefault(original)
        }

        berlin shouldEqualStrictly utc
        (utc as Map<*, *>)["human"] shouldEqualStrictly "2022-04-05T00:00:00Z"
    }

    "R1-1 (F7 gate): a java.sql.Date or java.sql.Time slumbered as java.util.Date still slumbers" {
        val ts = 1_649_116_800_000L
        val expected = mapOf("ts" to ts, "timezone" to "UTC", "human" to "2022-04-05T00:00:00Z")

        // Only through the declared type: nested, slumber dispatches on the runtime class and finds no slumberer
        // for java.sql.Date (P5A-5, batch F5).
        listOf<Date>(SqlDate(ts), SqlTime(ts)).forEach { value ->
            codec.slumber(typeOf<Date>(), value) shouldEqualStrictly expected
            codec.slumber(typeOf<Date?>(), value) shouldEqualStrictly expected
        }
    }

    "P5B-7 H7 (decision 23): every local date family ignores the stored timezone and reads in UTC" {
        // 2023-12-31T23:00Z is already 2024-01-01 in Berlin.
        val ts = 1_704_063_600_000L
        val docs = listOf(
            mapOf("ts" to ts, "timezone" to "Europe/Berlin"),
            mapOf("ts" to ts),
            mapOf("ts" to ts, "timezone" to 42),
            mapOf("ts" to ts, "timezone" to "Mars/Olympus_Mons"),
            mapOf("ts" to ts, "timezone" to "SYSTEM"),
        )

        docs.forEach { doc ->
            codec.awake(LocalDate::class, doc) shouldEqualStrictly LocalDate.of(2023, 12, 31)
            codec.awake(KxLocalDate::class, doc) shouldEqualStrictly KxLocalDate(2023, 12, 31)
            codec.awake(MpLocalDate::class, doc) shouldEqualStrictly MpLocalDate.of(2023, 12, 31)
            codec.awake(LocalDateTime::class, doc) shouldEqualStrictly LocalDateTime.of(2023, 12, 31, 23, 0)
            codec.awake(KxLocalDateTime::class, doc) shouldEqualStrictly KxLocalDateTime(2023, 12, 31, 23, 0)
            codec.awake(MpLocalDateTime::class, doc) shouldEqualStrictly MpLocalDateTime.of(2023, 12, 31, 23, 0)
        }

        // The zoned types keep their zone.
        val berlin = mapOf("ts" to ts, "timezone" to "Europe/Berlin")
        codec.awake(MpZonedDateTime::class, berlin)!!.toLocalDate() shouldEqualStrictly MpLocalDate.of(2024, 1, 1)
        codec.awake(ZonedDateTime::class, berlin)!!.toLocalDate() shouldEqualStrictly LocalDate.of(2024, 1, 1)
    }
})
