package io.peekandpoke.ultra.slumber

import io.peekandpoke.ultra.common.TypedAttributes

/**
 * Serializes ("slumbers") typed Kotlin objects into raw data (Maps, Lists, primitives).
 *
 * Implementations handle specific types. The [Context] carries codec references, path tracking and the depth
 * budget.
 */
interface Slumberer {

    /**
     * Context passed during serialization: the codec, the current path and the depth budget.
     *
     * [Codec] creates one per call ([Codec.createSlumbererContext]) and slumbers the value once.
     */
    interface Context {

        /** The codec this context belongs to; used for all recursive slumber calls. */
        val codec: Codec

        /** Attributes of the owning [Codec]; how modules such as Vault reach per-codec services. */
        val attributes: TypedAttributes

        /** The current path, e.g. `root.user.addresses[2].zip`, map keys quoted and capped. */
        val path: String

        /** The number of steps from the root, i.e. the containers enclosing the current value. */
        val depth: Int get() = 0

        /** The most steps from the root that are allowed ([SlumberConfig.maxDepth]). */
        val maxDepth: Int get() = SlumberConfig.DEFAULT_MAX_DEPTH

        /**
         * Returns a context one level deeper, at the field or step [step].
         *
         * Throws a [SlumbererException] beyond [maxDepth], which also ends a cycle in the object graph.
         */
        fun stepInto(step: String): Context

        /** Returns a context one level deeper, at the list element [index]. */
        fun stepIntoIndex(index: Int): Context = stepInto(index.toString())

        /** Returns a context one level deeper, at the KEY of the map entry [key]. */
        fun stepIntoMapKey(key: Any?): Context = stepInto("$key[KEY]")

        /** Returns a context one level deeper, at the VALUE of the map entry [key]. */
        fun stepIntoMapValue(key: Any?): Context = stepInto("$key[VAL]")

        /** Recursively slumbers a value, picking the slumberer from the RUNTIME class of [data]. */
        fun slumber(data: Any?): Any? = codec.slumber(data, this)

        /**
         * Throws a [SlumbererException] for [input] at this path: `Cannot write <path>: <reason>`. Control and bidi
         * characters in the reason become `?`.
         */
        @Throws(SlumbererException::class)
        fun reject(input: Any?, reason: String, cause: Throwable? = null): Nothing {
            val where = path
            val why = safeText(reason)

            throw SlumbererException(
                message = "Cannot write $where: $why",
                input = input,
                path = where,
                reason = why,
                cause = cause,
            )
        }

        /** Throws a [SlumbererException] for a value that could not be slumbered; see [reject]. */
        @Throws(SlumbererException::class)
        fun reportNullError(input: Any?): Nothing = reject(input, defaultReason(input, null))
    }

    /** Serializes [data] into raw data (Maps, Lists, primitives) using the given [context]. */
    fun slumber(data: Any?, context: Context): Any?
}
