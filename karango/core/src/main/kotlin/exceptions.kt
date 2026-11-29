package io.peekandpoke.karango

import com.arangodb.ArangoDBException
import io.peekandpoke.karango.vault.AqlTypedQuery

/** Base exception for all Karango errors. */
open class KarangoException(
    message: String,
    cause: Throwable? = null,
) : Throwable(message, cause)

/**
 * Thrown when an AQL query fails: the [query], and Arango's [errorNum] and [responseCode] (null when the server never
 * answered, e.g. on a connection failure).
 *
 * Neither the message nor a cause carries the server's error text, which quotes values: a unique constraint
 * violation (1210) on the primary index names the conflicting `_key` (ULTRA-00300). The message holds the AQL only
 * when the query DSL printed it, every value a bind parameter, and the bind parameter NAMES.
 */
class KarangoQueryException(
    val query: AqlTypedQuery<*>,
    val errorNum: Int?,
    val responseCode: Int?,
    message: String,
) : KarangoException(message) {

    companion object {
        /** The [KarangoQueryException] for [error], raised by running [query]. Keeps no reference to [error]. */
        fun of(query: AqlTypedQuery<*>, error: ArangoDBException): KarangoQueryException {
            val errorNum: Int? = error.errorNum
            val responseCode: Int? = error.responseCode

            val reason = when (errorNum) {
                // No answer from the server: the class of the root cause, which carries no value, says what failed.
                null -> "no errorNum, ${generateSequence<Throwable>(error) { it.cause }.last()::class.qualifiedName}"
                else -> "errorNum $errorNum, responseCode $responseCode"
            }

            val text = when (query.queryLanguage) {
                AqlTypedQuery.LANGUAGE -> query.query
                else -> "<raw AQL, not shown: it may hold literal values>"
            }

            return KarangoQueryException(
                query = query,
                errorNum = errorNum,
                responseCode = responseCode,
                message = "Error while querying ($reason):\n\n$text\n" +
                        "with params [${query.vars.keys.joinToString(", ")}]",
            )
        }
    }
}
