package io.peekandpoke.ultra.slumber.builtin.polymorphism

import io.peekandpoke.ultra.slumber.Slumberer
import kotlin.reflect.KClass

/**
 * Serializes a value whose DECLARED type is the polymorphic parent [cls].
 *
 * Re-dispatches on the runtime class through `context.slumber(data)`, whose [PolymorphicChildSlumberer] writes the
 * discriminator and identifier; it never overwrites them (E3). An instance of [cls] itself is refused with a
 * `SlumbererException`: a parent is not one of its own children, so no awaker could read it back (E2).
 */
class PolymorphicParentSlumberer(private val cls: KClass<*>) : Slumberer {

    override fun slumber(data: Any?, context: Slumberer.Context): Any? {

        if (data == null) {
            return null
        }

        if (data::class == cls) {
            context.reject(
                input = data,
                reason = "${cls.simpleName} is a polymorphic parent; only its children can be written",
            )
        }

        return context.slumber(data)
    }
}
