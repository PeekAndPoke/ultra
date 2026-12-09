package io.peekandpoke.ultra.slumber.builtin.objects

import io.peekandpoke.ultra.cache.Cache
import io.peekandpoke.ultra.cache.FastCache
import io.peekandpoke.ultra.common.slumber.Slumber
import io.peekandpoke.ultra.reflection.ReifiedKType
import io.peekandpoke.ultra.reflection.hasAnyAnnotationOnPropertyDefinedOnSuperTypes
import io.peekandpoke.ultra.reflection.hasAnyAnnotationRecursive
import io.peekandpoke.ultra.slumber.SlumberConfig
import io.peekandpoke.ultra.slumber.Slumberer
import kotlin.reflect.KClass
import kotlin.reflect.KProperty1
import kotlin.reflect.KType
import kotlin.reflect.jvm.isAccessible
import kotlin.reflect.jvm.javaConstructor
import kotlin.reflect.jvm.javaMethod

/**
 * Serializes data class instances into Maps by iterating over constructor properties plus any
 * property carrying [Slumber.Field].
 *
 * `null` input slumbers to `null`; a surrounding `NonNullSlumberer` turns that into a
 * `SlumbererException` for a non-nullable declared type. Every call builds a new map: nothing is cached.
 */
interface DataClassSlumberer : Slumberer {

    companion object {
        /** Creates a [DataClassSlumberer] for the given [type]. */
        operator fun invoke(type: KType): DataClassSlumberer = Default(type)

        /** Does nothing: Slumber no longer caches slumbered values (ULTRA-00340 decision 17). */
        @Deprecated("Slumber no longer caches slumbered values; this returns the config unchanged. Remove the call.")
        @Suppress("UNUSED_PARAMETER")
        fun SlumberConfig.withSlumberCache(
            builder: FastCache.Builder<Any?, Any?>.() -> Unit,
        ): SlumberConfig = this

        /** Does nothing: Slumber no longer caches slumbered values (ULTRA-00340 decision 17). */
        @Deprecated("Slumber no longer caches slumbered values; this returns the config unchanged. Remove the call.")
        @Suppress("UNUSED_PARAMETER")
        fun SlumberConfig.withSlumberCache(
            excludedClasses: Set<KClass<*>>,
            builder: FastCache.Builder<Any?, Any?>.() -> Unit,
        ): SlumberConfig = this

        /** Does nothing: Slumber no longer caches slumbered values (ULTRA-00340 decision 17). */
        @Deprecated("Slumber no longer caches slumbered values; this returns the config unchanged. Remove the call.")
        @Suppress("UNUSED_PARAMETER", "DEPRECATION")
        fun SlumberConfig.withSlumberCache(cache: SlumberCache): SlumberConfig = this
    }

    /**
     * Unused by Slumber since ULTRA-00340 decision 17: no slumberer reads it. Kept until its last caller is gone.
     *
     * A cache wrapper that delegates to [wrapped] and refuses instances of [excludedClasses] (the exact runtime
     * class, not subtypes) and `null`.
     */
    @Deprecated("Slumber no longer caches slumbered values; nothing reads this cache. Remove it.")
    class SlumberCache(
        val wrapped: Cache<Any?, Any?>,
        val excludedClasses: Set<KClass<*>> = emptySet(),
    ) : Cache<Any?, Any?> {
        override val keys: Set<Any?> get() = wrapped.keys
        override val values: List<Any?> get() = wrapped.values
        override val entries: Map<Any?, Any?> get() = wrapped.entries
        override val size: Int get() = wrapped.size

        override fun clear() {
            wrapped.clear()
        }

        override fun get(key: Any?): Any? = if (isExcluded(key)) null else wrapped.get(key)

        override fun has(key: Any?): Boolean = !isExcluded(key) && wrapped.has(key)

        override fun put(key: Any?, value: Any?) {
            if (!isExcluded(key)) {
                wrapped.put(key, value)
            }
        }

        override fun getOrPut(key: Any?, producer: () -> Any?): Any? =
            if (isExcluded(key)) producer() else wrapped.getOrPut(key, producer)

        override fun remove(key: Any?): Any? = if (isExcluded(key)) null else wrapped.remove(key)

        private fun isExcluded(key: Any?): Boolean = key == null || key::class in excludedClasses
    }

    private class Default(type: KType) : DataClassSlumberer {
        /** Raw cls of the rootType */
        val reified = ReifiedKType(type)

        /** Gets the primary Ctor */
        val primaryCtor = reified.ctor

        /** The fields written, see [slumberFields]. */
        val allSlumberFields = slumberFields(reified)

        init {
            // We need to make all constructors accessible.
            // This is necessary so that overloaded constructors with default values can be called correctly.
            // We need to also make the java underlying java methods accessible, as the Kotlin impl is sometimes buggy.
            primaryCtor?.isAccessible = true
            primaryCtor?.javaMethod?.isAccessible = true
            primaryCtor?.javaConstructor?.isAccessible = true

            reified.cls.constructors.forEach {
                it.isAccessible = true
                it.javaMethod?.isAccessible = true
                it.javaConstructor?.isAccessible = true
            }
        }

        // Steps into every field, so a nested failure names its path (P2A-11) and the depth limit counts objects.
        override fun slumber(data: Any?, context: Slumberer.Context): Map<String, Any?>? {
            if (data == null) {
                return null
            }

            val result = mutableMapOf<String, Any?>()

            allSlumberFields.forEach { (prop, _) ->
                // The declared type is dropped here: context.slumber dispatches on the RUNTIME class.
                result[prop.name] = context.stepInto(prop.name).slumber(prop.get(data))
            }

            return result
        }
    }
}

/** The fields a [DataClassSlumberer] writes: ctor-backed properties plus every property with [Slumber.Field]. */
internal fun slumberFields(reified: ReifiedKType): List<Pair<KProperty1<Any, *>, KType>> = reified.ctorFields2Types
    .plus(
        reified.allPropertiesToTypes.filter { (prop, _) ->
            // Include all fields for serialization that have the @Slumber.Field directly
            prop.hasAnyAnnotationRecursive { it is Slumber.Field } ||
                    // Also include fields that have the @Slumber.Field defined in a parent
                    prop.hasAnyAnnotationOnPropertyDefinedOnSuperTypes(reified.cls) { it is Slumber.Field }
        }
    )
    .distinctBy { (prop, _) -> prop }
