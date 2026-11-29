package io.peekandpoke.monko

import com.mongodb.ErrorCategory
import com.mongodb.MongoException

/** Base exception for all Monko errors. A [RuntimeException], as the driver errors it stands in for are. */
open class MonkoException(message: String) : RuntimeException(message)

/**
 * Thrown when MongoDB fails an [operation] on a [collection]: Mongo's error [code] and its [category], e.g.
 * [ErrorCategory.DUPLICATE_KEY] for E11000.
 *
 * Neither the message nor a cause carries the driver's text, which quotes values: E11000 names the duplicate key,
 * `unknown operator` the operator, which may be a password hash (ULTRA-00300).
 */
class MonkoQueryException(
    val collection: String,
    val operation: String,
    val code: Int,
    message: String,
) : MonkoException(message) {

    /** What kind of error [code] is. */
    val category: ErrorCategory get() = ErrorCategory.fromErrorCode(code)

    companion object {
        /** The [MonkoQueryException] for [error], raised by [operation] on [collection]. Keeps no reference to it. */
        fun of(collection: String, operation: String, error: MongoException): MonkoQueryException {
            val code = error.code

            return MonkoQueryException(
                collection = collection,
                operation = operation,
                code = code,
                message = "MongoDB failed $operation on '$collection' " +
                        "(${error::class.simpleName}, code $code, ${ErrorCategory.fromErrorCode(code)})",
            )
        }
    }
}
