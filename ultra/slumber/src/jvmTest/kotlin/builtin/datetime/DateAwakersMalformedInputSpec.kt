package io.peekandpoke.ultra.slumber.builtin.datetime

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.peekandpoke.ultra.datetime.MpInstant
import io.peekandpoke.ultra.datetime.MpLocalDate
import io.peekandpoke.ultra.datetime.MpLocalDateTime
import io.peekandpoke.ultra.datetime.MpLocalTime
import io.peekandpoke.ultra.datetime.MpTimezone
import io.peekandpoke.ultra.datetime.MpZonedDateTime
import io.peekandpoke.ultra.slumber.AwakerException
import io.peekandpoke.ultra.slumber.Codec
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Date
import kotlin.reflect.KType
import kotlin.reflect.KTypeProjection
import kotlin.reflect.full.createType
import kotlin.reflect.typeOf
import kotlinx.datetime.Month
import kotlinx.datetime.LocalDate as KxLocalDate
import kotlinx.datetime.LocalDateTime as KxLocalDateTime

/**
 * A date awaker returns null for input it cannot read, as every awaker does, and Slumber turns that into an
 * [AwakerException] naming the path (ULTRA-00294). They used to THROW: an NPE, a `ClassCastException` or a zone
 * exception, which a REST body turned into a 500, and which failed an object even where the field is nullable.
 */
class DateAwakersMalformedInputSpec : StringSpec({

    val codec = Codec.default

    val ts = 1649116800000L

    /**
     * The date types that read a `{ts, timezone}` map, with whether they read the zone. The local types ignore it
     * and compute in UTC (ULTRA-00340 decision 23, batch F7; the Mp and kotlinx local types read it before).
     */
    val mapped: List<Pair<KType, Boolean>> = listOf(
        typeOf<MpZonedDateTime>() to true,
        typeOf<ZonedDateTime>() to true,
        typeOf<MpLocalDate>() to false,
        typeOf<MpLocalDateTime>() to false,
        typeOf<KxLocalDate>() to false,
        typeOf<KxLocalDateTime>() to false,
        typeOf<MpInstant>() to false,
        typeOf<Instant>() to false,
        typeOf<LocalDate>() to false,
        typeOf<LocalDateTime>() to false,
        typeOf<Date>() to false,
    )

    /** Those that read the zone: an unknown one is refused. */
    val zoned = mapped.filter { it.second }.map { it.first }

    val missingZone = mapOf("ts" to ts)
    val nonStringZones = listOf(mapOf("ts" to ts, "timezone" to 42), mapOf("ts" to ts, "timezone" to mapOf("a" to 1)))
    // "SYSTEM" is refused like an unknown zone (decision 28, batch F7; read as the server's zone before).
    val unknownZones = listOf("Mars/Olympus_Mons", "", "+99:00", "Europe/", "SYSTEM", "A".repeat(65))
        .map { mapOf("ts" to ts, "timezone" to it) }
    val noTs = listOf(mapOf("timezone" to "UTC"), mapOf("ts" to "yesterday", "timezone" to "UTC"), emptyMap<String, Any>())
    val notAMap = listOf("2022-04-05", 42, listOf(1), true)

    /** Read as [type] at the root and in a box, non-null: refused; in a nullable box: null. */
    fun refused(type: KType, input: Any?) = withClue("$type <- $input") {
        shouldThrow<AwakerException> { codec.awake(type, input) }
        shouldThrow<AwakerException> { codec.awake(boxOf(type), mapOf("value" to input)) }
        (codec.awake(nullableBoxOf(type), mapOf("value" to input)) as NullableBox<*>).value.shouldBeNull()
    }

    "a zone that is missing or not a string is refused by the awakers that need one" {
        zoned.forEach { type ->
            refused(type, missingZone)
            nonStringZones.forEach { refused(type, it) }
        }
    }

    "a zone no one knows is refused by every awaker that reads the zone" {
        zoned.forEach { type -> unknownZones.forEach { refused(type, it) } }
    }

    "a missing or non-numeric ts, or no map at all, is refused by every map-reading awaker" {
        mapped.forEach { (type, _) -> (noTs + notAMap).forEach { refused(type, it) } }
    }

    "no date awaker throws anything but AwakerException, whatever it is given" {
        val everything: List<Any?> = listOf(missingZone) + nonStringZones + unknownZones + noTs + notAMap +
            listOf(Long.MAX_VALUE, Long.MIN_VALUE, 1e300, -1e300, Double.NaN).flatMap { n ->
                listOf(n, mapOf("ts" to n, "timezone" to "UTC"), mapOf("ts" to n, "timezone" to "Pacific/Kiritimati"))
            }
        val types = mapped.map { it.first } +
            listOf(typeOf<LocalTime>(), typeOf<MpLocalTime>(), typeOf<ZoneId>(), typeOf<MpTimezone>())

        types.forEach { type ->
            everything.forEach { input ->
                withClue("$type <- $input") {
                    try {
                        codec.awake(type, input)
                    } catch (_: AwakerException) {
                        // refused: fine
                    }
                }
            }
        }
    }

    "valid zones read the date in the zone given: a region, an offset and Z; SYSTEM is refused" {
        // 2022-04-04T22:00Z: still April 4 in UTC, already April 5 east of it. A zone ignored reads the wrong day.
        val lateEvening = 1649109600000L

        fun mp(zone: String) = codec.awake(typeOf<MpZonedDateTime>(), mapOf("ts" to lateEvening, "timezone" to zone))
            .let { (it as MpZonedDateTime).toLocalDate() }

        fun jt(zone: String) = codec.awake(typeOf<ZonedDateTime>(), mapOf("ts" to lateEvening, "timezone" to zone))
            .let { (it as ZonedDateTime).toLocalDate() }

        mp("Europe/Bucharest") shouldBe MpLocalDate.of(2022, Month.APRIL, 5)
        mp("+03:00") shouldBe MpLocalDate.of(2022, Month.APRIL, 5)
        mp("UTC+03:00") shouldBe MpLocalDate.of(2022, Month.APRIL, 5)
        mp("Z") shouldBe MpLocalDate.of(2022, Month.APRIL, 4)
        jt("Europe/Bucharest") shouldBe LocalDate.of(2022, 4, 5)
        jt("+03:00") shouldBe LocalDate.of(2022, 4, 5)
        jt("Z") shouldBe LocalDate.of(2022, 4, 4)

        refused(typeOf<MpZonedDateTime>(), mapOf("ts" to lateEvening, "timezone" to "SYSTEM"))
    }

    "the local types ignore the zone and read the date in UTC (decision 23)" {
        val lateEvening = 1649109600000L

        listOf("Europe/Bucharest", "+03:00", "Mars/Olympus_Mons", "SYSTEM").forEach { zone ->
            val doc = mapOf("ts" to lateEvening, "timezone" to zone)

            codec.awake(typeOf<MpLocalDate>(), doc) shouldBe MpLocalDate.of(2022, Month.APRIL, 4)
            codec.awake(typeOf<KxLocalDate>(), doc) shouldBe KxLocalDate(2022, 4, 4)
        }

        codec.awake(typeOf<MpLocalDate>(), mapOf("ts" to lateEvening)) shouldBe MpLocalDate.of(2022, Month.APRIL, 4)
    }
})

private data class Box<T>(val value: T)

private fun boxOf(type: KType): KType = Box::class.createType(listOf(KTypeProjection.invariant(type)))

/** `T?` in the constructor: a `Box<X?>` would not do, Slumber reads nullability off the declared parameter. */
private data class NullableBox<T>(val value: T?)

private fun nullableBoxOf(type: KType): KType = NullableBox::class.createType(listOf(KTypeProjection.invariant(type)))
