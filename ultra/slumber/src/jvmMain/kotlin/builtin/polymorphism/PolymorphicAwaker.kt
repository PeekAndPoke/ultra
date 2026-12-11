package io.peekandpoke.ultra.slumber.builtin.polymorphism

import io.peekandpoke.ultra.slumber.Awaker
import io.peekandpoke.ultra.slumber.AwakerException
import io.peekandpoke.ultra.slumber.kindOf
import kotlin.reflect.KType

/**
 * Deserializes polymorphic types by reading a [discriminator] field from the data map
 * and dispatching to the corresponding child type.
 *
 * [map] is a fixed identifier allow-list built at construction time (see
 * [PolymorphicParentUtil.createParentAwaker]); the data can only select from it, never name a class. Each entry is
 * the child's type with the declared [type]'s arguments bound into it.
 * [default] is the fallback used when the discriminator is missing or unknown.
 *
 * Refuses with an `AwakerException` that names the discriminator (never the input's value): input that is not a
 * map, a discriminator that is not a String (ULTRA-00340 decision 2), and a missing or unknown identifier without a
 * [default]. This holds for a nullable [type] too (decision 1); only a null input reads as null. A missing or unknown
 * identifier is marked [AwakerException.unknownDiscriminator], as its reason lists the known identifiers.
 */
class PolymorphicAwaker(
    private val discriminator: String,
    private val map: Map<String, KType>,
    private val default: KType?,
    private val type: KType,
) : Awaker {

    private companion object {
        /** The most identifiers an error message lists. */
        const val MAX_LISTED = 10
    }

    /** The known identifiers for a message, at most [MAX_LISTED]. */
    private val known: String = when {
        map.isEmpty() -> "none"
        map.size <= MAX_LISTED -> map.keys.joinToString(", ") { "'$it'" }
        else -> map.keys.take(MAX_LISTED).joinToString(", ") { "'$it'" } + ", ... (${map.size} in all)"
    }

    override fun awake(data: Any?, context: Awaker.Context): Any? {

        if (data == null) {
            return null
        }

        if (data !is Map<*, *>) {
            context.reject(input = data, expectedType = type)
        }

        val target = when (val identifier = data[discriminator]) {
            null -> default ?: unknownDiscriminator {
                context.reject(
                    input = data,
                    expectedType = type,
                    reason = "the discriminator '$discriminator' is missing (known identifiers: $known)",
                )
            }

            is String -> map[identifier] ?: default ?: unknownDiscriminator {
                context.reject(
                    input = data,
                    expectedType = type,
                    reason = "the discriminator '$discriminator' holds an unknown identifier " +
                            "(known identifiers: $known)",
                )
            }

            else -> context.reject(
                input = data,
                expectedType = type,
                reason = "the discriminator '$discriminator' must be a String, got ${kindOf(identifier)}",
            )
        }

        return context.awake(target, data)
    }

    /** Runs [refuse], marking its [AwakerException] as [AwakerException.unknownDiscriminator]. */
    private inline fun unknownDiscriminator(refuse: () -> Nothing): Nothing = try {
        refuse()
    } catch (e: AwakerException) {
        e.unknownDiscriminator = true
        throw e
    }
}
