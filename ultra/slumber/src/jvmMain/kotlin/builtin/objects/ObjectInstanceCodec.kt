package io.peekandpoke.ultra.slumber.builtin.objects

import io.peekandpoke.ultra.slumber.Awaker
import io.peekandpoke.ultra.slumber.Slumberer

/**
 * Codec for Kotlin `object` singletons. Reads any map as the singleton [instance] (anything else awakes to null,
 * which the engine refuses); serializes to an empty map.
 *
 * `BuiltInModule` uses only its awaker; objects are written by `DataClassSlumberer`.
 */
class ObjectInstanceCodec(private val instance: Any) : Awaker, Slumberer {

    // An object needs a map, like any class (decision 2 (d), D7): its @Slumber.Field properties are written as one.
    override fun awake(data: Any?, context: Awaker.Context): Any? = when (data) {
        is Map<*, *> -> instance
        else -> null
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
