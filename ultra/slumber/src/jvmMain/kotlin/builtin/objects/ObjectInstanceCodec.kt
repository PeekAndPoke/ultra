package io.peekandpoke.ultra.slumber.builtin.objects

import io.peekandpoke.ultra.slumber.Awaker
import io.peekandpoke.ultra.slumber.Slumberer

/**
 * Codec for Kotlin `object` singletons. Deserializes to the singleton [instance]; serializes to an empty map.
 *
 * `BuiltInModule` uses only its awaker; objects are written by `DataClassSlumberer`.
 */
class ObjectInstanceCodec(private val instance: Any) : Awaker, Slumberer {

    // TODO(scan): no validation - ANY non-null input yields the singleton, so `"garbage"` or a map for
    //   a completely different type awakes successfully.
    override fun awake(data: Any?, context: Awaker.Context): Any? {
        if (data == null) {
            return null
        }

        return instance
    }

    // Always the empty map. BuiltInModule writes objects with DataClassSlumberer instead, which keeps their
    // @Slumber.Field properties (P3B-16); this stays for modules that use the codec directly.
    override fun slumber(data: Any?, context: Slumberer.Context): Any? {

        if (data == null) {
            return null
        }

        return emptyMap<Any, Any>()
    }
}
