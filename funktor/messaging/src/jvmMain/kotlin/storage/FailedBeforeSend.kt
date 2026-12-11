package io.peekandpoke.funktor.messaging.storage

import io.peekandpoke.funktor.messaging.api.EmailBody
import io.peekandpoke.funktor.messaging.api.EmailDestination
import io.peekandpoke.funktor.messaging.api.EmailResult
import io.peekandpoke.funktor.messaging.api.SentMessageModel

/**
 * Stores a failed record for a mail that has no provider result to store: a refused recipient, a template that threw,
 * a sender that threw. So it shows next to the failed sends (ULTRA-00391). Subject and body are "n/a": the content
 * is not kept.
 *
 * [reason] is stored as it is: it must carry no secret and no address.
 */
suspend fun SentMessagesStorage.storeFailedBeforeSend(
    destination: EmailDestination,
    source: String,
    refs: Set<String>,
    tags: Set<String>,
    reason: String,
) {
    val result = EmailResult(success = false, error = mapOf("message" to reason))

    storeSentEmail(
        result = result,
        refs = refs,
        tags = tags,
        content = SentMessageModel.Content.EmailContent(
            subject = "n/a",
            destination = destination,
            source = source,
            body = EmailBody.Text("n/a"),
            result = result,
        ),
        attachments = emptyList(),
    )
}
