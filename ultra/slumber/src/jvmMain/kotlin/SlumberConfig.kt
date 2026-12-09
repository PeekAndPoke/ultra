package io.peekandpoke.ultra.slumber

import io.peekandpoke.ultra.common.TypedAttributes
import io.peekandpoke.ultra.slumber.builtin.BuiltInModule
import io.peekandpoke.ultra.slumber.builtin.datetime.javatime.JavaTimeModule
import io.peekandpoke.ultra.slumber.builtin.datetime.kotlinx.KotlinxTimeModule
import io.peekandpoke.ultra.slumber.builtin.datetime.mp.MpDateTimeModule
import io.peekandpoke.ultra.slumber.builtin.objects.InstanceOfAwaker
import io.peekandpoke.ultra.slumber.builtin.objects.NoCodecAwaker
import java.util.concurrent.ConcurrentHashMap
import kotlin.reflect.KType

/**
 * Configuration for a [Codec], defining which [SlumberModule]s handle which types.
 *
 * Modules are queried in order: the first module to return a non-null [Awaker] or [Slumberer] wins.
 * Results are cached in [Lookup], which is safe for concurrent use. [appendModules] and [prependModules] start
 * from a fresh [Lookup]; every other derivation (including `copy`) keeps the existing one, so a `copy` that
 * changes [modules] must pass a fresh [Lookup] itself.
 *
 * Equality is [modules] and [attributes]; the [lookup] cache takes no part in it.
 */
data class SlumberConfig(
    val modules: List<SlumberModule> = listOf(),
    val attributes: TypedAttributes = TypedAttributes.empty,
    val lookup: Lookup = Lookup(),
) {
    companion object {
        /** Default config with MpDateTime, KotlinxTime, JavaTime, and BuiltIn modules. */
        val default = SlumberConfig(
            modules = listOf(
                MpDateTimeModule,
                KotlinxTimeModule,
                JavaTimeModule,
                BuiltInModule,
            )
        )
    }

    /**
     * Cache for resolved [Awaker]s and [Slumberer]s per [KType], shared by every config derived through `copy` or
     * [plusAttributes] and safe for concurrent readers and writers. Reset when modules change.
     */
    class Lookup {
        internal val awakers = ConcurrentHashMap<KType, Awaker>()

        /** A type no module can slumber is stored as [NoSlumberer], so it is not resolved again. */
        internal val slumberers = ConcurrentHashMap<KType, Slumberer>()
    }

    /** Marks a type no module can slumber in [Lookup.slumberers]; a map value cannot be null. */
    private object NoSlumberer : Slumberer {
        override fun slumber(data: Any?, context: Slumberer.Context): Any? = error("NoSlumberer is a marker")
    }

    override fun equals(other: Any?): Boolean =
        other is SlumberConfig && other.modules == modules && other.attributes == attributes

    override fun hashCode(): Int = 31 * modules.hashCode() + attributes.hashCode()

    /** Creates a [Codec] backed by this config. */
    fun codec(): Codec = Codec(this)

    /** Appends modules after the existing ones. Keeps the attributes, resets the lookup cache. */
    fun appendModules(vararg module: SlumberModule) = appendModules(module.toList())

    /** Appends modules after the existing ones. Keeps the attributes, resets the lookup cache. */
    fun appendModules(append: List<SlumberModule>) = SlumberConfig(
        modules = this.modules.plus(append),
        attributes = attributes,
        lookup = Lookup(), // We reset the lookup, because the new module could handle types differently
    )

    /** Prepends modules before the existing ones (higher priority). Keeps the attributes, resets the lookup cache. */
    fun prependModules(vararg module: SlumberModule) = prependModules(module.toList())

    /** Prepends modules before the existing ones (higher priority). Keeps the attributes, resets the lookup cache. */
    fun prependModules(prepend: List<SlumberModule>) = SlumberConfig(
        modules = prepend.plus(this.modules),
        attributes = attributes,
        lookup = Lookup(), // We reset the lookup, because the new module could handle types differently
    )

    /**
     * Merges additional [TypedAttributes] into this config, keeping the [Lookup]: attributes reach the codecs through
     * their [Awaker.Context] / [Slumberer.Context] and must not change what a module resolves.
     */
    fun plusAttributes(attributes: TypedAttributes): SlumberConfig = copy(
        attributes = this.attributes.plus(attributes)
    )

    /**
     * Resolves the [Awaker] for [type] by querying modules in order. Results are cached.
     *
     * When no module answers, an interface or abstract class that a raw scalar class implements (`Comparable`,
     * `CharSequence`, `Constable`) gets an [InstanceOfAwaker]; any other type a [NoCodecAwaker], which reads a
     * null as null and throws for a present value (ULTRA-00340 decision 49).
     */
    // TODO(scan): a present value under a type without a codec raises IllegalStateException, not a
    //  [SlumberException] -- a caller catching the library's own exception type misses it. [getSlumberer]
    //  still throws at resolution.
    fun getAwaker(type: KType): Awaker {
        lookup.awakers[type]?.let { return it }

        val awaker = modules.asSequence()
            .mapNotNull { it.getAwaker(type, attributes) }
            .firstOrNull()
        // No module handles it: an abstract supertype of a raw scalar is read with an instance check,
        // anything else reads only a null.
            ?: with(BuiltInModule) {
                type.wrapIfNonNull(InstanceOfAwaker.forType(type) ?: NoCodecAwaker(type))
            }

        // Explicit get and putIfAbsent, never computeIfAbsent: resolving one type may resolve others, and a
        // ConcurrentHashMap refuses a recursive update. Two threads racing on one type both resolve it; the first
        // put wins, so every caller gets the same instance.
        return lookup.awakers.putIfAbsent(type, awaker) ?: awaker
    }

    /**
     * Resolves the [Slumberer] for [type] by querying modules in order. Results are cached, a type no module can
     * slumber included: it throws on every call without asking the modules again.
     */
    fun getSlumberer(type: KType): Slumberer {
        val slumberer = lookup.slumberers[type] ?: run {
            val resolved = modules.asSequence()
                .mapNotNull { it.getSlumberer(type, attributes) }
                .firstOrNull()
                ?: NoSlumberer

            lookup.slumberers.putIfAbsent(type, resolved) ?: resolved
        }

        if (slumberer === NoSlumberer) {
            error("There is no known way to slumber the type '$type'")
        }

        return slumberer
    }
}
