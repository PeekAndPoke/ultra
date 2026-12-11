package io.peekandpoke.ultra.slumber.builtin.datetime.mp

import io.peekandpoke.ultra.datetime.MpLocalTime
import io.peekandpoke.ultra.slumber.Awaker
import io.peekandpoke.ultra.slumber.Slumberer
import io.peekandpoke.ultra.slumber.builtin.datetime.wholeOrNull

/**
 * Awaker for [MpLocalTime] values. Reads a whole number of milliseconds of the day: exactly one day is 24:00
 * ([MpLocalTime.EndOfDay]), every other value wraps into the day, as `MpLocalTime` itself normalises. A fraction,
 * NaN or a number beyond the Long range awakes to null (decision 26).
 */
object MpLocalTimeAwaker : Awaker {

    private const val MILLIS_PER_DAY = MpLocalTime.MILLIS_PER_DAY.toLong()

    override fun awake(data: Any?, context: Awaker.Context): MpLocalTime? {

        val millis = wholeOrNull(data) ?: return null

        if (millis == MILLIS_PER_DAY) return MpLocalTime.EndOfDay

        return MpLocalTime.ofMilliSeconds(millis.mod(MILLIS_PER_DAY).toInt())
    }
}

/**
 * Slumberer for [MpLocalTime] values. Writes the milliseconds of the day as a [Long], no wrapper map. Precision:
 * milliseconds (decision 22).
 */
object MpLocalTimeSlumberer : Slumberer {

    override fun slumber(data: Any?, context: Slumberer.Context): Long? {

        if (data !is MpLocalTime) {
            return null
        }

        // Still a Long, so the stored number type does not change with the Int storage.
        return data.inWholeMilliSeconds().toLong()
    }
}
