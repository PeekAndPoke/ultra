package io.peekandpoke.funktor.auth.emails

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.peekandpoke.funktor.auth.AccountRetirement
import io.peekandpoke.funktor.auth.AuthRealm
import io.peekandpoke.funktor.auth.AuthSystem
import io.peekandpoke.funktor.auth.MinimalTestRealm
import io.peekandpoke.funktor.auth.MinimalTestUser
import io.peekandpoke.funktor.auth.NullStorageTestDeps
import io.peekandpoke.funktor.messaging.Email
import io.peekandpoke.funktor.messaging.Mailing
import io.peekandpoke.funktor.messaging.MessagingServices
import io.peekandpoke.funktor.messaging.api.EmailAttachment
import io.peekandpoke.funktor.messaging.api.EmailDestination
import io.peekandpoke.funktor.messaging.api.EmailResult
import io.peekandpoke.funktor.messaging.api.SentMessageModel
import io.peekandpoke.funktor.messaging.storage.SentMessagesStorage
import io.peekandpoke.ultra.i18n.Locale
import io.peekandpoke.ultra.security.user.EmailAddress
import io.peekandpoke.ultra.security.user.UserId
import io.peekandpoke.ultra.vault.Stored
import kotlin.coroutines.cancellation.CancellationException

/**
 * A mail that never reached a provider still leaves a failed sent-message record (ULTRA-00391, decision 4), so "no
 * auth mail is lost without a log entry and a stored failed record" holds before the provider too.
 */
/** A [Mailing] whose every send throws [error]. */
private fun throwingMailing(error: Throwable) = object : Mailing {
    override suspend fun send(email: Email): EmailResult = throw error
}

class DefaultMessagingFailedRecordSpec : StringSpec({

    data class Recorded(
        val result: EmailResult,
        val refs: Set<String>,
        val tags: Set<String>,
        val content: SentMessageModel.Content.EmailContent,
    )

    /** A realm's messaging whose sent messages land in the answered list; reaching a provider fails the test. */
    fun messagingWith(
        templates: AuthEmailTemplates = AuthEmailTemplates(),
        failingStore: Throwable? = null,
        mailing: Mailing = throwingMailing(AssertionError("nothing may reach the provider")),
    ): Pair<AuthRealm.DefaultMessaging<MinimalTestUser>, List<Recorded>> {
        val stored = mutableListOf<Recorded>()

        val storage = object : SentMessagesStorage by SentMessagesStorage.Null() {
            override suspend fun storeSentEmail(
                result: EmailResult,
                refs: Set<String>,
                tags: Set<String>,
                content: SentMessageModel.Content.EmailContent,
                attachments: List<EmailAttachment>,
            ) {
                failingStore?.let { throw it }

                stored += Recorded(result, refs, tags, content)
            }
        }

        val deps = object : AuthSystem.Deps by NullStorageTestDeps() {
            override val messaging = MessagingServices(
                mailing = lazy { mailing },
                sentMessages = lazy { storage },
            )
        }

        val messaging = AuthRealm.DefaultMessaging(
            senderEmail = "sender@test.com",
            senderName = "Sender",
            applicationName = "Demo App",
            realm = MinimalTestRealm(getDeps = { deps }),
            templates = templates,
        )

        return messaging to stored
    }

    val throwing = object : PasswordChangedEmailTemplate() {
        override val fallbackLocale = Locale("en")
        override val renderers: Map<Locale, (Params, Locale) -> Email> =
            mapOf(Locale("en") to { _, _ -> error("a broken template for user@test.com") })
    }

    val user = Stored(_id = "users/1", value = MinimalTestUser(email = EmailAddress.of("user@test.com")))

    "a template that throws stores a failed record under the user's refs and the mail's tag, without the error" {
        val (messaging, stored) = messagingWith(templates = AuthEmailTemplates(passwordChanged = throwing))

        messaging.sendPasswordChangedEmail(user).success shouldBe false

        stored.single().let {
            it.result.success shouldBe false
            it.refs shouldBe setOf("users/1", "user@test.com")
            it.tags shouldBe setOf("password-changed")
            it.content.destination shouldBe EmailDestination.to("user@test.com")
            it.content.source shouldBe "sender@test.com"
            it.result.error shouldBe mapOf("message" to "Rendering the email failed")
        }
    }

    // Round 3: on the worker only its own stop and a JVM in trouble escape
    "a template or a sender that asserts or meets a foreign cancellation is a failed mail with a record, not an escape" {
        fun templateThrowing(e: Throwable) = object : PasswordChangedEmailTemplate() {
            override val fallbackLocale = Locale("en")
            override val renderers: Map<Locale, (Params, Locale) -> Email> = mapOf(Locale("en") to { _, _ -> throw e })
        }

        listOf(
            "Rendering the email failed" to messagingWith(
                templates = AuthEmailTemplates(passwordChanged = templateThrowing(AssertionError("https://a.b/reset/live-token"))),
            ),
            "Rendering the email failed" to messagingWith(
                templates = AuthEmailTemplates(passwordChanged = templateThrowing(CancellationException("not the worker's"))),
            ),
            "Sending the email failed" to messagingWith(mailing = throwingMailing(AssertionError("live-token"))),
            "Sending the email failed" to messagingWith(mailing = throwingMailing(CancellationException("not the worker's"))),
        ).forEach { (reason, built) ->
            val (messaging, stored) = built

            messaging.sendPasswordChangedEmail(user).success shouldBe false

            stored.single().result.error shouldBe mapOf("message" to reason)
        }
    }

    "a JVM in trouble escapes a template" {
        val (messaging, stored) = messagingWith(
            templates = AuthEmailTemplates(
                passwordChanged = object : PasswordChangedEmailTemplate() {
                    override val fallbackLocale = Locale("en")
                    override val renderers: Map<Locale, (Params, Locale) -> Email> =
                        mapOf(Locale("en") to { _, _ -> throw StackOverflowError() })
                },
            ),
        )

        shouldThrow<StackOverflowError> { messaging.sendPasswordChangedEmail(user) }
        stored.shouldBeEmpty()
    }

    "a mail to a retired account stores a failed record too" {
        val (messaging, stored) = messagingWith()
        val retired = AccountRetirement.of(UserId("users/1")).rename(EmailAddress.of("user@test.com"))

        messaging.sendSignUpAttemptEmail(user.modify { it.copy(email = retired) }).success shouldBe false

        stored.single().let {
            it.tags shouldBe setOf("sign-up-attempt")
            it.result.error shouldBe mapOf("message" to "The account is retired")
        }
    }

    "a failing store is logged, and the mail still answers failed" {
        // KarangoException, for one, is a Throwable but no Exception
        listOf(IllegalStateException("store down"), object : Throwable("store down") {}).forEach { failure ->
            val (messaging, stored) = messagingWith(
                templates = AuthEmailTemplates(passwordChanged = throwing),
                failingStore = failure,
            )

            messaging.sendPasswordChangedEmail(user).success shouldBe false
            stored.shouldBeEmpty()
        }
    }

    "a sender that throws stores a failed record too: it never reaches the storing hook" {
        val (messaging, stored) = messagingWith(mailing = throwingMailing(IllegalStateException("smtp down")))

        messaging.sendPasswordChangedEmail(user).success shouldBe false

        stored.single().let {
            it.tags shouldBe setOf("password-changed")
            it.result.error shouldBe mapOf("message" to "Sending the email failed")
        }
    }
})
