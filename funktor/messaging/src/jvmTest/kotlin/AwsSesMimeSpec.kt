package io.peekandpoke.funktor.messaging

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.peekandpoke.funktor.messaging.api.EmailAttachment
import io.peekandpoke.funktor.messaging.api.EmailBody
import io.peekandpoke.funktor.messaging.api.EmailDestination
import io.peekandpoke.funktor.messaging.senders.aws.AwsSesSender
import io.peekandpoke.ultra.common.toBase64
import jakarta.mail.Message
import jakarta.mail.internet.InternetAddress
import jakarta.mail.internet.MimeMultipart
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.ses.SesAsyncClient
import java.io.ByteArrayOutputStream

/**
 * Covers the jakarta.mail wiring of the SES sender.
 *
 * The library moved from the `javax.mail` namespace to `jakarta.mail` with the 2.x bump, and the
 * only other test in this area asserts the sender is never CONSTRUCTED in test mode — so nothing
 * exercised the MIME building itself. Building a message needs no AWS call, only a client instance.
 */
class AwsSesMimeSpec : StringSpec({

    // region and credentials are required to CONSTRUCT the client; building a MIME message makes
    // no call, so dummy values are enough
    fun sender() = AwsSesSender(
        client = SesAsyncClient.builder()
            .region(Region.US_EAST_1)
            .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("k", "s")))
            .build()
    )

    fun emailWith(vararg attachments: EmailAttachment, sourceName: String? = null) = Email(
        source = "sender@corp.test",
        destination = EmailDestination(
            toAddresses = listOf("user@corp.test"),
            ccAddresses = listOf("cc@corp.test"),
            bccAddresses = listOf("bcc@corp.test"),
        ),
        subject = "A subject",
        body = EmailBody.Text("hello"),
        attachments = attachments.toList(),
        sourceName = sourceName,
    )

    val attachment = EmailAttachment(mimeType = "application/pdf", filename = "invoice.pdf", dataBase64 = "PDF".toBase64())

    fun sourceOfSimpleRequest(email: Email): String =
        sender().prepareWithoutAttachments(email) { text { it.data("hello") } }.source()

    "builds a multipart message carrying the attachment" {
        val attachment = EmailAttachment(
            mimeType = "text/plain",
            filename = "notes.txt",
            dataBase64 = "hello world".toBase64(),
        )

        val message = sender().prepareWithAttachments(emailWith(attachment))

        message.subject shouldBe "A subject"

        val rendered = ByteArrayOutputStream().also { message.writeTo(it) }.toString()

        rendered shouldContain "notes.txt"
        rendered shouldContain "multipart/mixed"
        rendered shouldContain "user@corp.test"
    }

    "names the attachment when its payload is not valid base64" {
        val broken = EmailAttachment(
            mimeType = "text/plain",
            filename = "broken.txt",
            dataBase64 = "not base64!",
        )

        val ex = runCatching { sender().prepareWithAttachments(emailWith(broken)) }.exceptionOrNull()

        ex!!.message!! shouldContain "broken.txt"
    }

    "the raw message has the recipients, the body part and the attachment" {
        // writeTo does this on the real path; the part headers (Content-Type) are only set by it
        val message = sender().prepareWithAttachments(emailWith(attachment)).also { it.saveChanges() }

        message.getRecipients(Message.RecipientType.TO).map { it.toString() } shouldBe listOf("user@corp.test")
        message.getRecipients(Message.RecipientType.CC).map { it.toString() } shouldBe listOf("cc@corp.test")
        message.getRecipients(Message.RecipientType.BCC).map { it.toString() } shouldBe listOf("bcc@corp.test")

        val mixed = message.content as MimeMultipart
        mixed.count shouldBe 2

        val alternative = mixed.getBodyPart(0).content as MimeMultipart
        alternative.getBodyPart(0).contentType shouldContain "text/plain"
        alternative.getBodyPart(0).content shouldBe "hello"

        val file = mixed.getBodyPart(1)
        file.fileName shouldBe "invoice.pdf"
        file.contentType shouldContain "application/pdf"
        file.inputStream.readBytes().decodeToString() shouldBe "PDF"
    }

    "without a sourceName the From header is the bare address" {
        sender().prepareWithAttachments(emailWith(attachment)).from.single().toString() shouldBe "sender@corp.test"
        sourceOfSimpleRequest(emailWith()) shouldBe "sender@corp.test"
    }

    "the sourceName reaches the From header of the raw message" {
        val from = sender().prepareWithAttachments(emailWith(attachment, sourceName = "Acme Support")).from.single()

        (from as InternetAddress).personal shouldBe "Acme Support"
        from.address shouldBe "sender@corp.test"
    }

    "the sourceName reaches the Source of the simple request" {
        sourceOfSimpleRequest(emailWith(sourceName = "Acme Support")) shouldBe "Acme Support <sender@corp.test>"
    }

    "a source that carries its own name gets the sourceName instead, not nested (ULTRA-00124 review s2)" {
        val named = emailWith(attachment, sourceName = "Acme Support").copy(source = "Acme <noreply@acme.test>")

        sourceOfSimpleRequest(named.copy(attachments = emptyList())) shouldBe "Acme Support <noreply@acme.test>"

        val from = sender().prepareWithAttachments(named).from.single()
        (from as InternetAddress).personal shouldBe "Acme Support"
        from.address shouldBe "noreply@acme.test"
    }

    "a source that does not parse fails the send on both paths, without throwing (ULTRA-00124 review r3-1)" {
        listOf("", "not an address <", "a@b@c").forEach { source ->
            val simple = emailWith(sourceName = "Acme Support").copy(source = source)
            val raw = emailWith(attachment, sourceName = "Acme Support").copy(source = source)

            withClue("simple, source '$source'") { sender().send(simple).success shouldBe false }
            withClue("raw, source '$source'") { sender().send(raw).success shouldBe false }
        }
    }

    "a sourceName that is not ASCII is MIME-encoded, a name with a comma is quoted" {
        val encoded = sourceOfSimpleRequest(emailWith(sourceName = "Zoë Müller"))

        encoded shouldNotContain "ë"
        InternetAddress(encoded).personal shouldBe "Zoë Müller"

        sourceOfSimpleRequest(emailWith(sourceName = "Support, Acme")) shouldBe "\"Support, Acme\" <sender@corp.test>"
    }

    "a sourceName with CR, LF or another control character is refused before any request is built" {
        listOf("Acme\r\nBcc: evil@corp.test", "Acme\nX", "Acme${Char(0)}").forEach { name ->
            // the simple request and the raw message both start from the Email, which refuses it
            shouldThrow<IllegalArgumentException> { sourceOfSimpleRequest(emailWith(sourceName = name)) }
            shouldThrow<IllegalArgumentException> { sender().prepareWithAttachments(emailWith(attachment, sourceName = name)) }
            shouldThrow<IllegalArgumentException> { emailWith().copy(sourceName = name) }
        }
    }
})
