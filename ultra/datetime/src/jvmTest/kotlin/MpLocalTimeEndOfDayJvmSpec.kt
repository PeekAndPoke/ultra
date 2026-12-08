package io.peekandpoke.ultra.datetime

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import java.time.LocalTime

/** ULTRA-00316 track A batch 3a: `EndOfDay` and java.time, which cannot hold 24:00. ULTRA-00342: milliseconds. */
@Suppress("unused")
class MpLocalTimeEndOfDayJvmSpec : StringSpec({

    "EndOfDay.jvm is LocalTime.MAX, the last instant of the day; the reverse gives Max, never EndOfDay" {
        MpLocalTime.EndOfDay.jvm shouldBe LocalTime.MAX
        LocalTime.MAX.mp shouldBe MpLocalTime.Max
        LocalTime.MAX.mp shouldBe MpLocalTime.of(23, 59, 59, 999)
    }

    "ULTRA-00342: .jvm keeps the milliseconds, Max is 23:59:59.999" {
        MpLocalTime.Max.jvm shouldBe LocalTime.of(23, 59, 59, 999_000_000)
        MpLocalTime.of(12, 34, 56, 789).jvm shouldBe LocalTime.of(12, 34, 56, 789_000_000)
        MpLocalTime.ofMilliSeconds(1).jvm shouldBe LocalTime.of(0, 0, 0, 1_000_000)
        MpLocalTime.Min.jvm shouldBe LocalTime.MIDNIGHT
    }

    "ULTRA-00342: Max.jvm stays before EndOfDay.jvm, the order is kept" {
        (MpLocalTime.Max.jvm < MpLocalTime.EndOfDay.jvm) shouldBe true
    }

    "ULTRA-00342: LocalTime.mp keeps the milliseconds and truncates below them" {
        LocalTime.of(12, 34, 56, 789_000_000).mp shouldBe MpLocalTime.of(12, 34, 56, 789)
        LocalTime.of(12, 34, 56, 789_999_999).mp shouldBe MpLocalTime.of(12, 34, 56, 789)
        LocalTime.of(0, 0, 0, 999_999).mp shouldBe MpLocalTime.Min
        LocalTime.of(0, 0, 0, 1_000_000).mp shouldBe MpLocalTime.ofMilliSeconds(1)
    }

    "ULTRA-00342: t.jvm.mp == t for times with milliseconds" {
        val times = listOf(0, 1, 999, 1_000, 1_001, 45_123, 3_599_999, 43_200_000, 52_215_501, 86_399_998, 86_399_999)
            .map { MpLocalTime.ofMilliSeconds(it) } +
                (0 until 86_400_000 step 7_654_321).map { MpLocalTime.ofMilliSeconds(it) }

        times.forEach { t -> t.jvm.mp shouldBe t }
    }
})
