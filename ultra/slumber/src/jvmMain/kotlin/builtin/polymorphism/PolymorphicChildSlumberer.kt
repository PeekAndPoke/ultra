package io.peekandpoke.ultra.slumber.builtin.polymorphism

import io.peekandpoke.ultra.slumber.Slumberer
import kotlin.reflect.KClass

/**
 * Serializes a polymorphic child [cls] by delegating to [childSlumberer] and writing the
 * [discriminator]/[identifier] pair as the FIRST key of the result map, where kotlinx's streaming decoder looks for
 * it (P3B-15).
 *
 * This is the path a child takes when it is slumbered STANDALONE (as a root value, a data-class
 * field or a collection element) — those all dispatch on the runtime class, so the discriminator is
 * written without any parent slumberer being involved. A value whose runtime class is not [cls] (a declared
 * abstract or open child) is re-dispatched on its runtime class (P3B-11); [childSlumberer] is null when [cls] is
 * abstract.
 */
class PolymorphicChildSlumberer(
    private val cls: KClass<*>,
    private val discriminator: String,
    private val identifier: String,
    private val childSlumberer: Slumberer?,
) : Slumberer {

    override fun slumber(data: Any?, context: Slumberer.Context): Any? {

        if (data == null) {
            return null
        }

        if (data::class != cls || childSlumberer == null) {
            return context.slumber(data)
        }

        return when (val result = childSlumberer.slumber(data, context)) {
            is Map<*, *> -> LinkedHashMap<Any?, Any?>(result.size + 1).apply {
                put(discriminator, identifier)
                putAll(result)
            }

            else -> result
        }
    }
}
