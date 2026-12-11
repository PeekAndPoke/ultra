package io.peekandpoke.ultra.slumber.builtin.polymorphism

import io.peekandpoke.ultra.slumber.Slumberer
import kotlin.reflect.KClass

/**
 * Refuses to write [cls], an enum or value class under a polymorphic parent: it would be written as a bare scalar
 * without a discriminator, which no parent awaker can read back (ULTRA-00340 decision 12). A null writes as null.
 */
internal class ScalarChildSlumberer(private val cls: KClass<*>, private val kind: String) : Slumberer {

    override fun slumber(data: Any?, context: Slumberer.Context): Any? {
        if (data == null) return null

        context.reject(
            input = data,
            reason = "${cls.simpleName} is $kind under a polymorphic parent; it would be written without " +
                    "a discriminator, so it cannot be written",
        )
    }
}
