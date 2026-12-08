package io.peekandpoke.ultra.datetime

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import java.time.LocalTime

/** ULTRA-00316 track A batch 3a: `EndOfDay` and java.time, which cannot hold 24:00. */
@Suppress("unused")
class MpLocalTimeEndOfDayJvmSpec : StringSpec({

    "EndOfDay.jvm is LocalTime.MAX, the last instant of the day; the reverse never gives EndOfDay" {
        MpLocalTime.EndOfDay.jvm shouldBe LocalTime.MAX
        LocalTime.MAX.mp shouldBe MpLocalTime.of(23, 59, 59)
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
})
