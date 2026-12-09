package io.peekandpoke.ultra.slumber.builtin.datetime.javatime

import io.peekandpoke.ultra.slumber.Awaker
import io.peekandpoke.ultra.slumber.Slumberer
import io.peekandpoke.ultra.slumber.builtin.datetime.javaZoneOrNull
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Awaker for [ZoneId] values.
 *
 * Reads a zone id [String] as [ZoneId.of] does: region ids and offset ids such as `"Z"`, `"+02:00"` or
 * `"UTC+02:00"`, so every [ZoneId] the slumberer writes reads back. `"SYSTEM"` and ids over 64 characters are refused.
 */
object ZoneIdAwaker : Awaker {

    override fun awake(data: Any?, context: Awaker.Context): ZoneId? = javaZoneOrNull(data)
}

/** Awaker for [ZoneOffset] values. Reads an offset id [String] such as `"Z"` or `"+02:00"`. */
object ZoneOffsetAwaker : Awaker {

    override fun awake(data: Any?, context: Awaker.Context): ZoneOffset? = javaZoneOrNull(data) as? ZoneOffset
}

/** Slumberer for [ZoneId] values, [ZoneOffset] included. Writes the zone id as a plain [String], no wrapper map. */
object ZoneIdSlumberer : Slumberer {

    override fun slumber(data: Any?, context: Slumberer.Context): String? {

        if (data !is ZoneId) {
            return null
        }

        return data.id
    }
}
