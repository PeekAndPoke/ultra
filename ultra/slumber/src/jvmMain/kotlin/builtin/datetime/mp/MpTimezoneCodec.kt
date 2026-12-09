package io.peekandpoke.ultra.slumber.builtin.datetime.mp

import io.peekandpoke.ultra.datetime.MpTimezone
import io.peekandpoke.ultra.slumber.Awaker
import io.peekandpoke.ultra.slumber.Slumberer
import io.peekandpoke.ultra.slumber.builtin.datetime.mpTimezoneOrNull

/**
 * Awaker for [MpTimezone] values. Reads a zone id [String] that kotlinx knows (region ids and offsets), as
 * `MpZonedDateTime` does (decision 27); an unknown id, `"SYSTEM"` (decision 28) or one over 64 characters awakes to
 * null.
 */
object MpTimezoneAwaker : Awaker {

    override fun awake(data: Any?, context: Awaker.Context): MpTimezone? = mpTimezoneOrNull(data)
}

/** Slumberer for [MpTimezone] values. Writes the zone id as a plain [String], no wrapper map. */
object MpTimezoneSlumberer : Slumberer {

    override fun slumber(data: Any?, context: Slumberer.Context): String? {

        if (data !is MpTimezone) {
            return null
        }

        return data.id
    }
}
