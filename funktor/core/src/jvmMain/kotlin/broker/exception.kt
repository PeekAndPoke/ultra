package io.peekandpoke.funktor.core.broker

import io.peekandpoke.ultra.common.HasClientMessage

/** Base exception for parameter conversion errors. */
open class ConverterException(message: String, cause: Throwable? = null) : Throwable(message, cause)

/**
 * Thrown when there is no param converter for a specific type
 */
class NoConverterFoundException(message: String) : ConverterException(message)

/**
 * Thrown when a converter encounters an input that it cannot handle: a 400.
 *
 * The answer shows [clientMessage], never [message]. [expected] names the format the input should have had.
 */
class CouldNotConvertException(
    message: String,
    cause: Throwable? = null,
    override val clientMessage: String = DEFAULT_CLIENT_MESSAGE,
    val expected: String? = null,
) : ConverterException(message, cause), HasClientMessage {

    companion object {
        /** Shown when the thrower named neither the parameter nor the format. */
        const val DEFAULT_CLIENT_MESSAGE = "A request parameter could not be parsed"

        /** A converter's failure: the input is not [expected], e.g. "an ISO-8601 time like 13:45:00". */
        fun expecting(expected: String, cause: Throwable? = null) = CouldNotConvertException(
            message = "Expected $expected",
            cause = cause,
            clientMessage = "Expected $expected",
            expected = expected,
        )

        /**
         * Names the route or query parameter [name] whose conversion failed with [cause]: with what it expected, else
         * with the cause's own client message when it declared one.
         */
        fun forParameter(name: String, cause: CouldNotConvertException) = CouldNotConvertException(
            message = "Parameter '$name': ${cause.message}",
            cause = cause,
            clientMessage = when {
                cause.expected != null -> "Parameter '$name' must be ${cause.expected}"
                cause.clientMessage != DEFAULT_CLIENT_MESSAGE -> "Parameter '$name': ${cause.clientMessage}"
                else -> "Parameter '$name' could not be parsed"
            },
            expected = cause.expected,
        )
    }
}

/**
 * Thrown when a routes param object cannot be handled by the outgoing converter
 */
class InvalidRouteParamsException(message: String) : ConverterException(message)
