package io.peekandpoke.monko

import com.mongodb.ErrorCategory
import com.mongodb.MongoBulkWriteException
import com.mongodb.MongoException
import org.bson.BSONException

/** Base exception for all Monko errors. A [RuntimeException], as the driver errors it stands in for are. */
open class MonkoException(message: String) : RuntimeException(message)

/**
 * Thrown when MongoDB fails an [operation] on a [collection]: Mongo's error [code] and its [category], e.g.
 * [ErrorCategory.DUPLICATE_KEY] for E11000. [code] is [NO_CODE] for a client-side failure that has none, such as a
 * BSON encoding error.
 *
 * Neither the message nor a cause carries the driver's text, which quotes values: E11000 names the duplicate key,
 * `unknown operator` the operator, which may be a password hash, and the BSON encoder the string it refused
 * (ULTRA-00300).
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
        /** The [code] of an error that carries none. */
        const val NO_CODE: Int = -1

        /**
         * The [MonkoQueryException] for [error], raised by [operation] on [collection]: a [MongoException], a
         * [BSONException] or the driver's [IllegalArgumentException]. Keeps no reference to it.
         */
        fun of(collection: String, operation: String, error: RuntimeException): MonkoQueryException {
            val code = when (error) {
                // A bulk write (insertMany) carries -3 itself; the code of what failed is in its first write error,
                // or in its write concern error when every write went through
                is MongoBulkWriteException ->
                    error.writeErrors.firstOrNull()?.code ?: error.writeConcernError?.code ?: error.code
                is MongoException -> error.code
                is BSONException -> error.errorCode ?: NO_CODE
                else -> NO_CODE
            }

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
