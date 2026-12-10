package io.peekandpoke.ultra.slumber.builtin.objects

import io.peekandpoke.ultra.reflection.ReifiedKType
import io.peekandpoke.ultra.slumber.Awaker
import io.peekandpoke.ultra.slumber.AwakerException
import io.peekandpoke.ultra.slumber.NonNullAwaker
import io.peekandpoke.ultra.slumber.SlumberConfig
import io.peekandpoke.ultra.slumber.callConstructor
import io.peekandpoke.ultra.slumber.noteReason
import kotlin.reflect.KFunction
import kotlin.reflect.KParameter
import kotlin.reflect.KType
import kotlin.reflect.full.withNullability
import kotlin.reflect.jvm.isAccessible
import kotlin.reflect.jvm.javaConstructor

/**
 * Deserializes a `Map` into a data class instance by matching map keys to primary-constructor parameter names.
 *
 * Anything that is not a `Map` awakes to `null`, which the engine turns into an [AwakerException] (a present value
 * that awakes to null is always an error, ULTRA-00340 decision 1; a [NonNullAwaker] does the same for a null under a
 * non-null type). Keys with no matching parameter are ignored.
 *
 * Per parameter, nullability is that of the REIFIED type, so `Box<String?>` reads a null `T` (P1A-4):
 * - key absent: the default when the parameter has one, else null when nullable, else the parameter is missing;
 * - explicit null: null when nullable, else the default when there is one, else the null is read under the
 *   non-null type (a non-null `JsonElement` gets `JsonNull`, anything else is an error);
 * - any other value: read under the parameter's type; a failure is an [AwakerException], never the default
 *   (strict, ULTRA-00340 decisions 1, 9 and 41).
 *
 * A missing parameter makes the object awake to `null`, i.e. an [AwakerException] naming the missing fields.
 *
 * The primary constructor is called even when it is private: a factory function is bypassed, so invariants belong
 * in `init {}` (ULTRA-00340 decision 6). A constructor that throws (an `init { require(...) }`) is an
 * [AwakerException] at this path with the cause; its message is the reason only for an [IllegalArgumentException] or
 * [IllegalStateException] (ULTRA-00340 decision 42).
 */
interface DataClassAwaker : Awaker {

    companion object {
        /**
         * Creates a [DataClassAwaker] for the given class [type].
         *
         * Throws an [IllegalArgumentException] when the class has no primary constructor (D9).
         */
        operator fun invoke(type: KType): DataClassAwaker = Default(type)
    }

    private class Default(type: KType) : DataClassAwaker {

        /** One constructor parameter with its reified type. */
        private class Param(val param: KParameter, val type: KType) {
            val name: String? = param.name
            val nullable: Boolean = type.isMarkedNullable
            val optional: Boolean = param.isOptional
        }

        /** The awakers of [params] resolved against one [SlumberConfig.Lookup], in parameter order. */
        private class Resolved(val lookup: SlumberConfig.Lookup, val awakers: Array<Awaker?>)

        private val reified = ReifiedKType(type)

        private val ctor: KFunction<Any> = requireNotNull(reified.ctor) {
            "${reified.type} has no primary constructor, so no DataClassAwaker can read it"
        }

        private val params: List<Param> = reified.ctorParams2Types.map { (param, type) -> Param(param, type) }

        /** The child awakers, resolved lazily (recursive types) and once per lookup (P2A-12). */
        @Volatile
        private var resolved: Resolved? = null

        init {
            // Private and internal primary constructors are called too (decision 6).
            ctor.isAccessible = true
            ctor.javaConstructor?.isAccessible = true
        }

        override fun awake(data: Any?, context: Awaker.Context): Any? {

            // Do we have some data that we can work with?
            if (data !is Map<*, *>) {
                return null
            }

            val awakers = awakersFor(context)
            val args = HashMap<KParameter, Any?>(params.size * 2)
            var missing: MutableList<String>? = null

            params.forEachIndexed { idx, p ->
                val name = p.name

                when {
                    // Absent key (an unnamed parameter can never be given): default, null, or missing.
                    name == null || !data.containsKey(name) -> when {
                        p.optional -> Unit
                        p.nullable -> args[p.param] = null
                        else -> (missing ?: mutableListOf<String>().also { missing = it }).add(name ?: "?")
                    }

                    // An explicit null: null, else the default, else read as null (JsonNull, or the NonNull error).
                    data[name] == null -> when {
                        p.nullable -> args[p.param] = null
                        p.optional -> Unit
                        else -> args[p.param] = awakeParam(awakers, idx, null, context.stepInto(name))
                    }

                    // A present value: read it; a failure propagates (strict, decision 1).
                    else -> args[p.param] = awakeParam(awakers, idx, data[name], context.stepInto(name))
                }
            }

            missing?.let {
                val reason = when (it.size) {
                    1 -> "missing field '${it[0]}'"
                    else -> "missing fields ${it.joinToString { name -> "'$name'" }}"
                }

                context.log { "${reified.type}: $reason" }
                context.noteReason(reason)

                return null
            }

            // callBy, not call: parameters left out of the map are exactly the ones taking their defaults.
            return context.callConstructor(ctor, args, data, reified.type)
        }

        /** Awakes [raw] for the parameter at [idx]; a null result is refused unless the type is nullable and [raw] null. */
        private fun awakeParam(awakers: Array<Awaker?>, idx: Int, raw: Any?, context: Awaker.Context): Any? {
            val type = params[idx].type
            val awaker = awakers[idx] ?: context.codec.getAwaker(type).also { awakers[idx] = it }
            // Through the codec: its checks apply to every position (an integer beyond Long, decision 54).
            val value = context.codec.awake(awaker, type, raw, context)

            // A present value never awakes to null (checked above); nor does a null under a non-null type whose
            // awaker is not wrapped (e.g. `Unit`).
            if (value == null && !type.isMarkedNullable) {
                context.reject(input = raw, expectedType = type.withNullability(false))
            }

            return value
        }

        /**
         * The child awakers for the lookup of [context]'s codec; a codec with another lookup gets a fresh array.
         * Racing threads may both fill a slot; the lookup hands both the same awaker.
         */
        private fun awakersFor(context: Awaker.Context): Array<Awaker?> {
            val lookup = context.codec.config.lookup

            resolved?.takeIf { it.lookup === lookup }?.let { return it.awakers }

            return Resolved(lookup, arrayOfNulls(params.size)).also { resolved = it }.awakers
        }
    }
}
