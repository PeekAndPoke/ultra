package io.peekandpoke.ultra.slumber.builtin.datetime.javatime

import io.peekandpoke.ultra.slumber.Awaker
import io.peekandpoke.ultra.slumber.Slumberer
import io.peekandpoke.ultra.slumber.builtin.datetime.wholeOrNull
import java.time.LocalTime

/**
 * Awaker for [LocalTime] values. Reads a whole number of seconds of the day (`0..86399`); a fraction, NaN or any
 * other number awakes to null (decision 26).
 */
object LocalTimeAwaker : Awaker {

    private const val LAST_SECOND_OF_DAY = 86399L

    override fun awake(data: Any?, context: Awaker.Context): LocalTime? {
        return wholeOrNull(data)
            ?.takeIf { it in 0L..LAST_SECOND_OF_DAY }
            ?.let { LocalTime.ofSecondOfDay(it) }
    }
}

/**
 * Slumberer for [LocalTime] values. Writes the seconds of the day as an [Int] (`0..86399`), no wrapper map.
 * Precision: whole seconds, below is dropped (decision 22).
 */
object LocalTimeSlumberer : Slumberer {

    override fun slumber(data: Any?, context: Slumberer.Context): Int? {

        if (data !is LocalTime) {
            return null
        }

        return data.toSecondOfDay()
    }
}
