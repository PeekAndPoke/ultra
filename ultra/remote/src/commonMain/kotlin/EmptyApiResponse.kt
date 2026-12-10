package io.peekandpoke.ultra.remote

import io.peekandpoke.ultra.model.Message
import kotlinx.serialization.Serializable

/**
 * This class is used by the interceptors to extract the messages.
 */
@Serializable
data class EmptyApiResponse(
    /** The status code */
    val status: HttpStatusCode,
    /** Messages to be sent along */
    val messages: List<Message>? = null,
    /** Insights head */
    val insights: ApiResponse.Insights? = null,
    /** The id of an error answer's log entry, see [ApiResponse.errorId] */
    val errorId: String? = null,
)
