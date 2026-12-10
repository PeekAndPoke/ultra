package io.peekandpoke.ultra.slumber

import io.peekandpoke.ultra.common.TypedAttributes
import kotlin.reflect.KClass
import kotlin.reflect.KType

/**
 * Deserializes ("awakens") raw data into typed Kotlin objects.
 *
 * Implementations handle specific types (primitives, data classes, collections, etc.).
 * The [Context] carries codec references, path tracking, the depth budget and diagnostic logging.
 */
interface Awaker {

    /**
     * Context passed during deserialization: the codec, the current path, the depth budget and the logs.
     *
     * [Codec] creates one per call ([Codec.createAwakerContext]) and awakes the input once. Each step costs one
     * small object; the path is rendered only when an error or a log line needs it.
     */
    interface Context {

        /** The codec this context belongs to; used for all recursive awake calls. */
        val codec: Codec

        /** The type the whole operation started from, or null when unknown. */
        val rootType: KType?

        /** Attributes of the owning [Codec]; how modules such as Vault reach per-codec services. */
        val attributes: TypedAttributes

        /** The current path, e.g. `root.user.addresses[2].zip`, map keys quoted and capped. */
        val path: String

        /** Diagnostics collected so far, capped at 100 lines. */
        val logs: List<String>

        /** The number of steps from the root, i.e. the containers enclosing the current value. */
        val depth: Int get() = 0

        /** The most steps from the root that are allowed ([SlumberConfig.maxDepth]). */
        val maxDepth: Int get() = SlumberConfig.DEFAULT_MAX_DEPTH

        /**
         * Returns a context one level deeper, at the field or step [step].
         *
         * Throws a non-recoverable [AwakerException] beyond [maxDepth].
         */
        fun stepInto(step: String): Context

        /** Returns a context one level deeper, at the list element [index]. */
        fun stepIntoIndex(index: Int): Context = stepInto(index.toString())

        /** Returns a context one level deeper, at the KEY of the map entry [key]. */
        fun stepIntoMapKey(key: Any?): Context = stepInto("$key[KEY]")

        /** Returns a context one level deeper, at the VALUE of the map entry [key]. */
        fun stepIntoMapValue(key: Any?): Context = stepInto("$key[VAL]")

        /** Recursively awakens a value; the type arguments of [type] are approximated. */
        fun <T : Any> awake(type: KClass<T>, data: Any?): T? = codec.awake(type, data, this)

        /** Recursively awakens a value using the codec. */
        fun awake(type: KType, data: Any?): Any? = codec.awake(type, data, this)

        /** Logs a diagnostic message; it lands on [AwakerException.logs], never in the message. */
        fun log(provider: () -> String) {
            // default does nothing
        }

        /**
         * Throws an [AwakerException] for [input] at this path: `Cannot read <path>: <reason>`.
         *
         * Without a [reason] it says what was expected ([expectedType]) and what came (the input's kind, never its
         * value, ULTRA-00300). [recoverable] only marks the exception; nothing swallows a failure (decision 1).
         */
        @Throws(AwakerException::class)
        fun reject(
            input: Any?,
            expectedType: KType?,
            reason: String? = null,
            cause: Throwable? = null,
            recoverable: Boolean = true,
        ): Nothing {
            val why = reason ?: defaultReason(input, expectedType)
            val where = path

            throw AwakerException(
                message = "Cannot read $where: $why",
                logs = logs,
                rootType = rootType,
                input = input,
                recoverable = recoverable,
                path = where,
                expectedType = expectedType,
                reason = why,
                cause = cause,
            )
        }

        /** Throws an [AwakerException] for a null where a value was required; see [reject]. */
        // TODO(scan): the `context` parameter is never read; the body uses the receiver throughout (B9, F8).
        @Throws(AwakerException::class)
        fun reportNullError(input: Any?, context: Context): Nothing = reject(input = input, expectedType = null)
    }

    /** Deserializes [data] using [context]. Returns null when the data cannot be handled. */
    fun awake(data: Any?, context: Context): Any?
}
