package io.peekandpoke.ultra.slumber.adjudication

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.peekandpoke.ultra.datetime.MpLocalDate
import io.peekandpoke.ultra.datetime.MpTimezone
import io.peekandpoke.ultra.datetime.MpZonedDateTime
import io.peekandpoke.ultra.slumber.AwakerException
import io.peekandpoke.ultra.slumber.Codec
import io.peekandpoke.ultra.slumber.SlumbererException
import io.peekandpoke.ultra.slumber.awake
import io.peekandpoke.ultra.slumber.matrix.shouldEqualStrictly
import io.peekandpoke.ultra.slumber.slumber
import kotlinx.datetime.IllegalTimeZoneException
import java.math.BigDecimal
import java.math.BigInteger
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Date
import java.util.TimeZone
import kotlin.reflect.KType
import kotlin.reflect.typeOf
import kotlinx.datetime.LocalDate as KxLocalDate

// ULTRA-00340 step D, cluster C-12: datetime.

data class C12Zone(val zone: ZoneId)

data class C12ZoneOpt(val zone: ZoneId?)

data class C12Tz(val zone: MpTimezone)

/**
 * Step D of ULTRA-00340, cluster C-12. Each test states the correct behaviour behind a [knownDefect] marker; a
 * `// Today:` pin after the marker records what happens now.
 */
class C12DatetimeSpec : StringSpec({

    val codec = Codec.default

    // Zones //////////////////////////////////////////////////////////////////////////////////////////////////////

    "P5A-1 P5B-1: a ZoneId holding an offset zone round-trips" {
        val zones = listOf(ZoneOffset.UTC, ZoneId.of("+02:00"), ZoneId.of("UTC+02:00"), ZoneId.of("UT"))

        knownDefect("P5A-1", AssertionError::class, AwakerException::class) {
            zones.forEach { zone ->
                codec.awake(C12Zone::class, codec.slumber(C12Zone(zone))) shouldEqualStrictly C12Zone(zone)
            }
        }

        // Today: written as "Z", refused on read; under a nullable field it silently becomes null.
        codec.slumber(C12Zone(ZoneOffset.UTC)) shouldEqualStrictly mapOf("zone" to "Z")
        shouldThrow<AwakerException> { codec.awake(C12Zone::class, mapOf("zone" to "Z")) }
        codec.awake(C12ZoneOpt::class, mapOf("zone" to "Z")) shouldEqualStrictly C12ZoneOpt(null)
    }

    "P5A-6 P5C-2 H7 pin (decision): MpTimezone accepts any string, and fails at the first zone calculation" {
        val tz = codec.awake(C12Tz::class, mapOf("zone" to "Mars/Olympus_Mons"))!!

        tz shouldEqualStrictly C12Tz(MpTimezone.of("Mars/Olympus_Mons"))
        shouldThrow<IllegalTimeZoneException> { tz.zone.kotlinx }
    }

    "P5C-5a pin (decision): the zone SYSTEM resolves to the server's default zone" {
        val zoned = codec.awake(MpZonedDateTime::class, mapOf("ts" to 0L, "timezone" to "SYSTEM"))!!

        zoned.timezone shouldEqualStrictly MpTimezone.systemDefault
    }

    // The ts number //////////////////////////////////////////////////////////////////////////////////////////////

    "P5A-4 P5B-5 P5C-4: a ts outside the Long range is refused, not wrapped or saturated" {
        fun date(ts: Any) = codec.awake(typeOf<Date>(), mapOf("ts" to ts, "timezone" to "UTC"))

        knownDefect("P5A-4") {
            shouldThrow<AwakerException> { date(BigInteger.TWO.pow(64) + BigInteger.valueOf(5)) }
            shouldThrow<AwakerException> { date(BigDecimal("1e100")) }
            shouldThrow<AwakerException> { date(1e300) }
            shouldThrow<AwakerException> { date(Double.POSITIVE_INFINITY) }
        }

        // Today: wrapped to 5 ms, to 0, and saturated to Long.MAX_VALUE.
        date(BigInteger.TWO.pow(64) + BigInteger.valueOf(5)) shouldEqualStrictly Date(5)
        date(BigDecimal("1e100")) shouldEqualStrictly Date(0)
        date(1e300) shouldEqualStrictly Date(Long.MAX_VALUE)
        date(Double.POSITIVE_INFINITY) shouldEqualStrictly Date(Long.MAX_VALUE)
    }

    "P5A-4 P5C-4 pin (decision): a fractional ts is truncated" {
        codec.awake(typeOf<Date>(), mapOf("ts" to 0.9, "timezone" to "UTC")) shouldEqualStrictly Date(0)
        codec.awake(typeOf<Date>(), mapOf("ts" to -0.9, "timezone" to "UTC")) shouldEqualStrictly Date(0)
    }

    "P5C-1: an MpZonedDateTime outside the range of JS dates is refused" {
        // The JS engine refuses beyond 8.64e15 ms in a region zone (TimezoneEngineJs.kt:83).
        val beyondJs = mapOf("ts" to 9_000_000_000_000_000L, "timezone" to "Europe/Berlin")

        knownDefect("P5C-1") {
            shouldThrow<AwakerException> { codec.awake(typeOf<MpZonedDateTime>(), beyondJs) }
        }

        // Today: the JVM awakes it, in the year 287168.
        (codec.awake(typeOf<MpZonedDateTime>(), beyondJs) as MpZonedDateTime).toInstant().toEpochMillis() shouldEqualStrictly
                9_000_000_000_000_000L
    }

    "P5A-3: java.time LocalTime refuses a number outside the day, also a negative fraction" {
        knownDefect("P5A-3") {
            shouldThrow<AwakerException> { codec.awake(typeOf<LocalTime>(), -0.9) }
        }

        // Today: -0.9 truncates to 0, inside the range the KDoc checks.
        codec.awake(typeOf<LocalTime>(), -0.9) shouldEqualStrictly LocalTime.MIDNIGHT
    }

    // Values beyond the epoch-millis range ///////////////////////////////////////////////////////////////////////

    "P5A-2 P5B-4: slumbering a java.time value beyond the millis range raises a SlumbererException" {
        knownDefect("P5A-2", ArithmeticException::class) {
            listOf<Any>(Instant.MAX, LocalDate.MAX).forEach { value ->
                try {
                    codec.slumber(mapOf("v" to value))
                } catch (_: SlumbererException) {
                    // the correct outcome
                }
            }
        }
    }

    "P5A-2 P5B-4: an Mp or kotlinx date beyond the millis range is refused or round-trips" {
        fun roundTrips(type: KType, value: Any) {
            val slumbered = try {
                codec.slumber(type, value)
            } catch (_: SlumbererException) {
                return
            }
            codec.awake(type, slumbered) shouldEqualStrictly value
        }

        knownDefect("P5A-2") {
            roundTrips(typeOf<MpLocalDate>(), MpLocalDate.of(999_999_999, 12, 31))
            roundTrips(typeOf<KxLocalDate>(), KxLocalDate(300_000_000, 1, 1))
        }

        // Today: ts saturates to Long.MAX_VALUE, which reads back as another day.
        (codec.slumber(MpLocalDate.of(999_999_999, 12, 31)) as Map<*, *>)["ts"] shouldEqualStrictly Long.MAX_VALUE
        codec.awake(KxLocalDate::class, codec.slumber(KxLocalDate(300_000_000, 1, 1))) shouldEqualStrictly
                KxLocalDate(292278994, 8, 17)
    }

    "P5C-3: a java.time LocalDate awoken from the lowest ts can be slumbered again" {
        knownDefect("P5C-3", ArithmeticException::class) {
            val date = try {
                codec.awake(typeOf<LocalDate>(), mapOf("ts" to Long.MIN_VALUE, "timezone" to "UTC"))
            } catch (_: AwakerException) {
                // refusing the input is a correct outcome
                return@knownDefect
            }

            try {
                codec.slumber(typeOf<LocalDate>(), date)
            } catch (_: SlumbererException) {
                // a clean refusal is a correct outcome
            }
        }
    }

    // Shapes /////////////////////////////////////////////////////////////////////////////////////////////////////

    "P5A-7 P5B-9 P5C-5b H6: the human text of a java.util.Date does not depend on the JVM default zone" {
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

        knownDefect("H6") {
            berlin shouldEqualStrictly utc
        }

        // Today: both say "timezone": "UTC", the human text is in the JVM zone.
        (berlin as Map<*, *>)["human"] shouldEqualStrictly "Tue Apr 05 02:00:00 CEST 2022"
        (utc as Map<*, *>)["human"] shouldEqualStrictly "Tue Apr 05 00:00:00 UTC 2022"
    }

    "P5B-7 H7 pin (decision): one {ts, timezone} document reads differently per date family" {
        // 2023-12-31T23:00Z is already 2024-01-01 in Berlin.
        val doc = mapOf("ts" to 1_704_063_600_000L, "timezone" to "Europe/Berlin")

        codec.awake(LocalDate::class, doc) shouldEqualStrictly LocalDate.of(2023, 12, 31)
        codec.awake(KxLocalDate::class, doc) shouldEqualStrictly KxLocalDate(2024, 1, 1)
        codec.awake(MpLocalDate::class, doc) shouldEqualStrictly MpLocalDate.of(2024, 1, 1)

        // A zone that is not a String: kotlinx assumes UTC, Mp refuses.
        codec.awake(KxLocalDate::class, mapOf("ts" to 0L, "timezone" to 42)) shouldEqualStrictly KxLocalDate(1970, 1, 1)
        codec.awake(typeOf<MpLocalDate?>(), mapOf("ts" to 0L, "timezone" to 42)) shouldEqualStrictly null
    }
})
