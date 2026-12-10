package io.peekandpoke.ultra.slumber.builtin.collections

import io.peekandpoke.ultra.slumber.Slumberer

/**
 * Serializes Maps by slumbering keys and values by their runtime type.
 *
 * Keys are written as JSON object keys: a String as is, a number, Boolean or Char as its text (P4A-2). A null key
 * (decision 46), a key that writes as a map, a list or null (decision 20), and two keys that write the same text
 * (F3) are a `SlumbererException`.
 */
object MapSlumberer : Slumberer {

    /** Input that is not a `Map` slumbers to `null`. */
    override fun slumber(data: Any?, context: Slumberer.Context): Map<*, *>? {

        if (data !is Map<*, *>) {
            return null
        }

        val out = LinkedHashMap<String, Any?>(data.size * 2)

        data.forEach { (k, v) ->
            // The key reaches a path only quoted, escaped and cut; see MapAwaker.
            val at = context.stepIntoMapKey(k)
            val key = keyText(k, at)

            if (out.containsKey(key)) {
                at.reject(input = k, reason = "another key writes the same key")
            }

            out[key] = context.stepIntoMapValue(k).slumber(v)
        }

        return out
    }

    /** The JSON object key that [key] writes as. */
    private fun keyText(key: Any?, at: Slumberer.Context): String {
        if (key == null) {
            at.reject(input = null, reason = "a map key must not be null")
        }

        return when (val written = at.slumber(key)) {
            is String -> written
            is Number, is Boolean, is Char -> written.toString()
            else -> at.reject(
                input = key,
                reason = "a key of type ${key::class.simpleName} must write as a string, a number or a Boolean",
            )
        }
    }
}
