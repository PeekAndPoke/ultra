package io.peekandpoke.funktor.messaging.api

import io.peekandpoke.ultra.datetime.MpInstant
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** API model representing a sent message record. */
@Serializable
data class SentMessageModel(
    val id: String,
    val refs: Set<String>,
    val tags: Set<String>,
    val content: Content,
    val attachments: List<EmailAttachment>,
    val createdAt: MpInstant,
    val updatedAt: MpInstant,
) {
    /** Polymorphic content of a sent message. */
    @Serializable
    sealed class Content {

        abstract fun getMessageId(): String?

        @Serializable
        @SerialName("email")
        data class EmailContent(
            val subject: String,
            val destination: EmailDestination,
            val source: String,
            val body: EmailBody,
            val result: EmailResult,
            /** The display name sent with [source]; `null` for the bare address and in records stored before it existed. */
            val sourceName: String? = null,
        ) : Content() {
            override fun getMessageId(): String? {
                return result.messageId
            }
        }
    }
}
