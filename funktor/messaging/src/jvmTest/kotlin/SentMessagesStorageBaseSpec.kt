package io.peekandpoke.funktor.messaging

import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.peekandpoke.funktor.messaging.api.EmailAttachment
import io.peekandpoke.funktor.messaging.api.EmailBody
import io.peekandpoke.funktor.messaging.api.EmailDestination
import io.peekandpoke.funktor.messaging.api.EmailResult
import io.peekandpoke.funktor.messaging.api.SentMessageModel
import io.peekandpoke.funktor.messaging.storage.SentMessagesStorage
import io.peekandpoke.funktor.messaging.storage.storeFailedBeforeSend
import io.peekandpoke.ultra.kontainer.Kontainer
import io.peekandpoke.ultra.kontainer.KontainerBuilder
import io.peekandpoke.ultra.model.PagedSearchFilter
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.milliseconds

abstract class SentMessagesStorageBaseSpec : FreeSpec() {

    abstract fun KontainerBuilder.configureKontainer()

    abstract fun FunktorMessagingBuilder.configureMessaging()

    /** Removes `content.sourceName` from the stored document [key], as a record written before the field existed. */
    abstract suspend fun Kontainer.stripSourceName(key: String)

    suspend fun createKontainer(): Kontainer {
        return createMessagingTestContainer(
            configureKontainer = { configureKontainer() },
            configureMessaging = { configureMessaging() },
        )
    }

    private fun emailContent(
        subject: String,
        to: List<String>,
        source: String = "test@example.com",
        sourceName: String? = null,
    ) = SentMessageModel.Content.EmailContent(
        subject = subject,
        destination = EmailDestination(toAddresses = to),
        source = source,
        body = EmailBody.Text(content = "Test body for $subject"),
        result = EmailResult.ofMessageId("msg-$subject"),
        sourceName = sourceName,
    )

    init {
        "Storing and retrieving a sent email" {
            val kontainer = createKontainer()
            val storage = kontainer.get(SentMessagesStorage::class)
            storage.clear()

            val content = emailContent(subject = "Hello", to = listOf("user@example.com"))

            storage.storeSentEmail(
                result = EmailResult.ofMessageId("msg-1"),
                refs = setOf("ref-1"),
                tags = setOf("tag-1"),
                content = content,
                attachments = emptyList(),
            )

            val found = storage.findByRefs(refs = setOf("ref-1"))
            val items = found.toList()

            items shouldHaveSize 1
            items[0].resolve().refs shouldBe setOf("ref-1")
            items[0].resolve().tags shouldBe setOf("tag-1")
            items[0].resolve().content shouldBe content
        }

        "A mail that failed before any provider is stored as a failed record (ULTRA-00391)" {
            val kontainer = createKontainer()
            val storage = kontainer.get(SentMessagesStorage::class)
            storage.clear()

            storage.storeFailedBeforeSend(
                destination = EmailDestination.to("user@example.com"),
                source = "noreply@example.com",
                refs = setOf("user-1"),
                tags = setOf("password-reset"),
                reason = "Rendering the 'password-reset' email failed",
            )

            val stored = storage.findByRefs(refs = setOf("user-1")).toList().single().resolve()

            stored.tags shouldBe setOf("password-reset")
            (stored.content as SentMessageModel.Content.EmailContent).let {
                it.subject shouldBe "n/a"
                it.destination.toAddresses shouldBe listOf("user@example.com")
                it.source shouldBe "noreply@example.com"
                it.result.success shouldBe false
                it.result.error shouldBe mapOf("message" to "Rendering the 'password-reset' email failed")
            }
        }

        "Finding sent messages by ref" {
            val kontainer = createKontainer()
            val storage = kontainer.get(SentMessagesStorage::class)
            storage.clear()

            storage.storeSentEmail(
                result = EmailResult.ofMessageId("msg-1"),
                refs = setOf("ref-A"),
                tags = emptySet(),
                content = emailContent(subject = "Email A", to = listOf("a@example.com")),
                attachments = emptyList(),
            )

            delay(1.milliseconds)

            storage.storeSentEmail(
                result = EmailResult.ofMessageId("msg-2"),
                refs = setOf("ref-B"),
                tags = emptySet(),
                content = emailContent(subject = "Email B", to = listOf("b@example.com")),
                attachments = emptyList(),
            )

            delay(1.milliseconds)

            storage.storeSentEmail(
                result = EmailResult.ofMessageId("msg-3"),
                refs = setOf("ref-A", "ref-C"),
                tags = emptySet(),
                content = emailContent(subject = "Email C", to = listOf("c@example.com")),
                attachments = emptyList(),
            )

            val foundA = storage.findByRefs(refs = setOf("ref-A")).toList()
            foundA shouldHaveSize 2

            val foundB = storage.findByRefs(refs = setOf("ref-B")).toList()
            foundB shouldHaveSize 1

            val foundC = storage.findByRefs(refs = setOf("ref-C")).toList()
            foundC shouldHaveSize 1

            val foundAorB = storage.findByRefs(refs = setOf("ref-A", "ref-B")).toList()
            foundAorB shouldHaveSize 3

            val foundNone = storage.findByRefs(refs = setOf("ref-UNKNOWN")).toList()
            foundNone shouldHaveSize 0

            val foundEmpty = storage.findByRefs(refs = emptySet()).toList()
            foundEmpty shouldHaveSize 0
        }

        "Finding sent messages with pagination" {
            val kontainer = createKontainer()
            val storage = kontainer.get(SentMessagesStorage::class)
            storage.clear()

            // Insert 5 messages
            repeat(5) { i ->
                storage.storeSentEmail(
                    result = EmailResult.ofMessageId("msg-$i"),
                    refs = setOf("ref-page"),
                    tags = emptySet(),
                    content = emailContent(subject = "Email $i", to = listOf("page@example.com")),
                    attachments = emptyList(),
                )
                delay(2.milliseconds)
            }

            val page1 = storage.findByRefs(
                refs = setOf("ref-page"),
                filter = PagedSearchFilter(search = "", page = 1, epp = 2),
            ).toList()
            page1 shouldHaveSize 2

            val page2 = storage.findByRefs(
                refs = setOf("ref-page"),
                filter = PagedSearchFilter(search = "", page = 2, epp = 2),
            ).toList()
            page2 shouldHaveSize 2

            val page3 = storage.findByRefs(
                refs = setOf("ref-page"),
                filter = PagedSearchFilter(search = "", page = 3, epp = 2),
            ).toList()
            page3 shouldHaveSize 1
        }

        "Attachments are persisted and round-trip correctly" {
            val kontainer = createKontainer()
            val storage = kontainer.get(SentMessagesStorage::class)
            storage.clear()

            val attachments = listOf(
                EmailAttachment(
                    mimeType = "application/pdf",
                    filename = "invoice.pdf",
                    dataBase64 = "UERGLWRhdGE=",
                ),
                EmailAttachment(
                    mimeType = "image/png",
                    filename = "logo.png",
                    dataBase64 = "UE5HLWRhdGE=",
                ),
            )

            storage.storeSentEmail(
                result = EmailResult.ofMessageId("msg-att"),
                refs = setOf("ref-att"),
                tags = emptySet(),
                content = emailContent(subject = "With Attachments", to = listOf("recipient@example.com")),
                attachments = attachments,
            )

            val stored = storage.findByRefs(refs = setOf("ref-att")).toList()
            stored shouldHaveSize 1
            stored[0].resolve().attachments shouldBe attachments
        }

        "The sourceName round-trips, and none reads back as null (ULTRA-00124 item 3)" {
            val kontainer = createKontainer()
            val storage = kontainer.get(SentMessagesStorage::class)
            storage.clear()

            val named = emailContent(subject = "Named", to = listOf("n@example.com"), sourceName = "Acme Support")
            val bare = emailContent(subject = "Bare", to = listOf("b@example.com"))

            listOf("ref-named" to named, "ref-bare" to bare).forEach { (ref, content) ->
                storage.storeSentEmail(
                    result = content.result,
                    refs = setOf(ref),
                    tags = emptySet(),
                    content = content,
                    attachments = emptyList(),
                )
            }

            val readNamed = storage.findByRefs(refs = setOf("ref-named")).toList().single().resolve().content
            val readBare = storage.findByRefs(refs = setOf("ref-bare")).toList().single().resolve().content

            readNamed shouldBe named
            (readNamed as SentMessageModel.Content.EmailContent).sourceName shouldBe "Acme Support"
            (readBare as SentMessageModel.Content.EmailContent).sourceName shouldBe null
        }

        "A record stored before sourceName existed reads with none (ULTRA-00124 item 3)" {
            val kontainer = createKontainer()
            val storage = kontainer.get(SentMessagesStorage::class)
            storage.clear()

            storage.storeSentEmail(
                result = EmailResult.ofMessageId("msg-old"),
                refs = setOf("ref-old"),
                tags = emptySet(),
                content = emailContent(subject = "Old", to = listOf("o@example.com"), sourceName = "Was Set"),
                attachments = emptyList(),
            )

            val key = storage.findByRefs(refs = setOf("ref-old")).toList().single()._key
            kontainer.stripSourceName(key)

            val content = storage.findByRefs(refs = setOf("ref-old")).toList().single().resolve().content

            (content as SentMessageModel.Content.EmailContent).subject shouldBe "Old"
            content.sourceName shouldBe null
        }
    }
}
