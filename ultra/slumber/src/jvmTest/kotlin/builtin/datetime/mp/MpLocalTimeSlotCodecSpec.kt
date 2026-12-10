package io.peekandpoke.ultra.slumber.builtin.datetime.mp

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.peekandpoke.ultra.datetime.MpLocalTime
import io.peekandpoke.ultra.datetime.MpLocalTimeSlot
import io.peekandpoke.ultra.slumber.AwakerException
import io.peekandpoke.ultra.slumber.Codec
import io.peekandpoke.ultra.slumber.awake
import io.peekandpoke.ultra.slumber.slumber
import java.math.BigDecimal
import java.math.BigInteger
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds

/** ULTRA-00341 batch 3b-2: slumber stores a slot as `{from, duration, to}` and still reads the old `{from, to}`. */
class MpLocalTimeSlotCodecSpec : StringSpec({

    val codec = Codec.default
    val longest = 9_007_199_254_740_991L.milliseconds
    val night = MpLocalTimeSlot.of(MpLocalTime.of(22, 0), 4.hours)

    data class Wrapper(val slot: MpLocalTimeSlot)
    data class NullableWrapper(val slot: MpLocalTimeSlot?)

    "slumbered as {from, duration, to} in milliseconds; to is derived" {
        codec.slumber(night) shouldBe mapOf("from" to 79_200_000L, "duration" to 14_400_000L, "to" to 7_200_000L)
        codec.slumber(MpLocalTimeSlot.completeDay) shouldBe
                mapOf("from" to 0L, "duration" to 86_400_000L, "to" to 86_400_000L)
    }

    "awakes equal, also inside an object; a present duration wins over a disagreeing to" {
        codec.awake<MpLocalTimeSlot>(codec.slumber(night)) shouldBe night
        codec.awake<Wrapper>(codec.slumber(Wrapper(night))) shouldBe Wrapper(night)
        codec.awake<MpLocalTimeSlot>(mapOf("from" to 79_200_000L, "duration" to 14_400_000, "to" to 0)) shouldBe night
        codec.awake<MpLocalTimeSlot>(mapOf("from" to 79_200_000.0, "duration" to 14_400_000.0)) shouldBe night
    }

    "Duration.INFINITE is the longest slot, 2^53 - 1 ms, stored as that number with the clock time of its end" {
        val open = MpLocalTimeSlot.of(MpLocalTime.of(10, 0), Duration.INFINITE)

        codec.slumber(open) shouldBe
                mapOf("from" to 36_000_000L, "duration" to 9_007_199_254_740_991L, "to" to 68_340_991L)
        codec.awake<MpLocalTimeSlot>(codec.slumber(open)) shouldBe open
    }

    "the old shape {from, to}: after from is the difference, before from is overnight, equal is empty" {
        codec.awake<MpLocalTimeSlot>(mapOf("from" to 79_200_000L, "to" to 7_200_000L)) shouldBe night
        codec.awake<MpLocalTimeSlot>(mapOf("from" to 0L, "to" to 86_400_000L)) shouldBe MpLocalTimeSlot.completeDay
        codec.awake<MpLocalTimeSlot>(mapOf("from" to 36_000_000L, "to" to 36_000_000L))?.isEmpty shouldBe true
        codec.awake<MpLocalTimeSlot>(mapOf("from" to 86_400_000L, "to" to 86_400_000L))?.isEmpty shouldBe true
        codec.awake<MpLocalTimeSlot>(mapOf("from" to 0L, "to" to 86_399_999L))?.duration shouldBe
                86_399_999.milliseconds
    }

    "neither duration nor to, or no from, is refused, also as nullable (decision 1)" {
        shouldThrow<AwakerException> { codec.awake<MpLocalTimeSlot?>(mapOf("from" to 0L)) }
        shouldThrow<AwakerException> { codec.awake<MpLocalTimeSlot?>(mapOf("to" to 0L)) }
        shouldThrow<AwakerException> { codec.awake<MpLocalTimeSlot?>("nonsense") }
        shouldThrow<AwakerException> { codec.awake<NullableWrapper>(mapOf("slot" to mapOf("from" to 0L))) }
        codec.awake<NullableWrapper>(mapOf("slot" to null)) shouldBe NullableWrapper(null)
    }

    // ULTRA-00340 decision 38: a duration is lossless only; it was truncated and saturated before.
    "a BigDecimal with a huge exponent is refused fast, no exception" {
        /** The slot, or the AwakerException that refused it (strict, decision 1). */
        fun awakeWithin(duration: BigDecimal): Any? {
            val worker = Executors.newSingleThreadExecutor { Thread(it).apply { isDaemon = true } }

            return try {
                worker.submit<Any?> {
                    try {
                        codec.awake<MpLocalTimeSlot?>(mapOf("from" to 0L, "duration" to duration))
                    } catch (e: AwakerException) {
                        e
                    }
                }.get(5, TimeUnit.SECONDS)
            } finally {
                worker.shutdownNow()
            }
        }

        awakeWithin(BigDecimal("1e400000000")).shouldBeInstanceOf<AwakerException>()
        awakeWithin(BigDecimal("-1e400000000")).shouldBeInstanceOf<AwakerException>()
        awakeWithin(BigDecimal("1e-400000000")).shouldBeInstanceOf<AwakerException>()
    }

    "NaN and Infinity are no duration (decision 38; Infinity gave the longest or an empty slot before)" {
        listOf(Double.NaN, Float.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY).forEach { duration ->
            shouldThrow<AwakerException> { codec.awake<MpLocalTimeSlot?>(mapOf("from" to 0L, "duration" to duration)) }
        }
    }

    "at the cap: 2^53 - 1 stays, a whole number above is cut to it by the slot; a fraction is refused" {
        fun awake(duration: Number) =
            codec.awake<MpLocalTimeSlot?>(mapOf("from" to 0L, "duration" to duration))?.duration

        awake(BigInteger("9007199254740991")) shouldBe longest
        awake(BigInteger("9007199254740992")) shouldBe longest
        awake(9.007199254740993e15) shouldBe longest
        awake(Long.MAX_VALUE) shouldBe longest
        shouldThrow<AwakerException> { awake(BigDecimal("9007199254740990.5")) }
        shouldThrow<AwakerException> { awake(BigDecimal("9007199254740991.5")) }
    }

    "only an ABSENT duration falls back to to: an explicit null or a non-number duration is refused" {
        shouldThrow<AwakerException> {
            codec.awake<MpLocalTimeSlot?>(mapOf("from" to 0L, "duration" to null, "to" to 3_600_000L))
        }
        shouldThrow<AwakerException> {
            codec.awake<MpLocalTimeSlot?>(mapOf("from" to 0L, "duration" to "x", "to" to 3_600_000L))
        }
    }

    "a duration beyond Long or with a fraction is refused (decision 38); a whole one in any Number type is read" {
        fun awake(duration: Number) = codec.awake<MpLocalTimeSlot?>(mapOf("from" to 79_200_000L, "duration" to duration))

        listOf<Number>(
            BigInteger("18446744073709551621"), BigInteger("-18446744073709551621"), BigDecimal("1e30"),
            BigDecimal("1e19"), BigDecimal("-1e19"), BigDecimal("14400000.9"), 14_400_000.5, -1e30,
            BigInteger("-18446744073709551611"),
        ).forEach { shouldThrow<AwakerException> { awake(it) } }

        listOf<Number>(14_400_000, 14_400_000L, 14_400_000.0, BigInteger.valueOf(14_400_000), BigDecimal("14400000.0"))
            .forEach { awake(it) shouldBe night }

        // Long.MIN_VALUE is the raw shape's "absent" marker: as any negative duration, an empty slot.
        codec.awake<MpLocalTimeSlot>(mapOf("from" to 0L, "duration" to Long.MIN_VALUE))?.isEmpty shouldBe true
        codec.awake<MpLocalTimeSlot>(mapOf("from" to 0L, "duration" to -1L))?.isEmpty shouldBe true
    }
})
