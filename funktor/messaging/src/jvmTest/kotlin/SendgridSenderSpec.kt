package io.peekandpoke.funktor.messaging

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.peekandpoke.funktor.messaging.api.EmailAttachment
import io.peekandpoke.funktor.messaging.api.EmailBody
import io.peekandpoke.funktor.messaging.api.EmailDestination
import io.peekandpoke.funktor.messaging.senders.sendgrid.SendgridSender
import io.peekandpoke.ultra.common.toBase64

/** ULTRA-00124 item 6: the SendGrid mapping, built without a request. */
class SendgridSenderSpec : StringSpec({

    fun sender() = SendgridSender(SendgridSender.SendGridClientV3(apiKey = "key", baseUrl = "http://localhost:1"))

    fun email(sourceName: String? = null, vararg attachments: EmailAttachment) = Email(
        source = "sender@corp.test",
        destination = EmailDestination(
            toAddresses = listOf("user@corp.test"),
            ccAddresses = listOf("cc@corp.test"),
            bccAddresses = listOf("bcc@corp.test"),
        ),
        subject = "A subject",
        body = EmailBody.Html("<p>hello</p>"),
        attachments = attachments.toList(),
        sourceName = sourceName,
    )

    "without a sourceName the from has no name" {
        val from = sender().prepare(email()).from

        from.email shouldBe "sender@corp.test"
        from.name.shouldBeNull()
    }

    "the sourceName is sent as the name of the from, not inside the address" {
        val from = sender().prepare(email(sourceName = "Acme Support")).from

        from.email shouldBe "sender@corp.test"
        from.name shouldBe "Acme Support"
    }

    "recipients, subject and content are mapped" {
        val mail = sender().prepare(email())

        val personalization = mail.personalization.single()
        personalization.tos.map { it.email } shouldBe listOf("user@corp.test")
        personalization.ccs.map { it.email } shouldBe listOf("cc@corp.test")
        personalization.bccs.map { it.email } shouldBe listOf("bcc@corp.test")

        mail.subject shouldBe "A subject"
        mail.content.single().let {
            it.type shouldBe "text/html"
            it.value shouldBe "<p>hello</p>"
        }
    }

    "an attachment keeps its file name, its type and its base64 content" {
        val attachment = EmailAttachment(mimeType = "application/pdf", filename = "invoice.pdf", dataBase64 = "PDF".toBase64())

        val sent = sender().prepare(email(null, attachment)).attachments.single()

        sent.filename shouldBe "invoice.pdf"
        sent.type shouldBe "application/pdf"
        sent.content shouldBe "PDF".toBase64()
    }

    "a sourceName with CR or LF is refused before the mail is built" {
        shouldThrow<IllegalArgumentException> { sender().prepare(email(sourceName = "Acme\r\nBcc: evil@corp.test")) }
    }
})
