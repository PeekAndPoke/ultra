package io.peekandpoke.funktor.auth.emails

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldNotContain
import io.peekandpoke.funktor.auth.AuthSystem
import io.peekandpoke.funktor.auth.MinimalTestDeps
import io.peekandpoke.funktor.auth.MinimalTestRealm
import io.peekandpoke.funktor.auth.provider.EmailAndPasswordAuth
import io.peekandpoke.funktor.core.lifecycle.AppStartFindings
import io.peekandpoke.funktor.core.lifecycle.AppStartFindings.Finding
import io.peekandpoke.ultra.log.NullLog

/** The funktor-auth side of queued auth mails (ULTRA-00391). */
class AuthMailJobsSpec : StringSpec({

    /** An auth system of one realm, with an email-and-password provider when [mails]. */
    fun authSystem(mails: Boolean) = lazy {
        val provider = EmailAndPasswordAuth.Factory(lazy { MinimalTestDeps() }, NullLog, lazy { AuthMailQueue { } })(
            frontendUrls = EmailAndPasswordAuth.FrontendUrls(baseUrl = "https://example.com/auth"),
        )

        AuthSystem(
            realms = lazy { listOf(MinimalTestRealm(getProviders = { if (mails) listOf(provider) else emptyList() })) },
            deps = lazy { MinimalTestDeps() },
        )
    }

    "without an AuthMailQueue the app does not start" {
        val findings = AppStartFindings()

        AuthMailQueueStartCheck(AuthMailQueue.Unconfigured, authSystem(mails = true), findings).check()

        findings.errors shouldBe listOf(Finding(AuthMailQueueStartCheck.SOURCE, AuthMailQueueStartCheck.NO_QUEUE))
    }

    "without an email-and-password realm no AuthMailQueue is needed" {
        val findings = AppStartFindings()

        AuthMailQueueStartCheck(AuthMailQueue.Unconfigured, authSystem(mails = false), findings).check()

        findings.errors.shouldBeEmpty()
    }

    "with an AuthMailQueue it starts quietly" {
        val findings = AppStartFindings()

        AuthMailQueueStartCheck(AuthMailQueue { }, authSystem(mails = true), findings).check()

        findings.errors.shouldBeEmpty()
        findings.warnings.shouldBeEmpty()
    }

    "a job for a realm without an email-and-password provider fails its try, naming no address" {
        listOf(
            AuthMailJob.PasswordRecovery(realm = "test-realm", address = "someone@test.local"),
            AuthMailJob.PasswordRecovery(realm = "no-such-realm", address = "someone@test.local"),
        ).forEach { job ->
            val sender = AuthMailSender(if (job.realm == "test-realm") authSystem(mails = false) else authSystem(mails = true))

            shouldThrow<AuthMailRealmUnknownException> { sender.perform(job) }.message shouldNotContain "someone"
        }
    }

    "the unconfigured queue refuses to queue, rather than dropping the mail" {
        shouldThrow<IllegalStateException> {
            AuthMailQueue.Unconfigured.enqueue(AuthMailJob.PasswordChanged(realm = "r", user = "u"))
        }
    }

    "one waiting job per mail and recipient: the key is a digest of the exact data, never the address" {
        val one = AuthMailJob.PasswordRecovery(realm = "r", address = "a@test.local")

        one.waitingKey() shouldBe AuthMailJob.PasswordRecovery(realm = "r", address = "a@test.local").waitingKey()
        one.waitingKey().shouldNotBeNull() shouldNotContain "a@test.local"

        // Strings with equal 32-bit hashes ("Aa" and "BB") still get different keys
        "Aa".hashCode() shouldBe "BB".hashCode()
        AuthMailJob.PasswordRecovery(realm = "r", address = "Aa@test.local").waitingKey() shouldNotBe
                AuthMailJob.PasswordRecovery(realm = "r", address = "BB@test.local").waitingKey()

        // Parts cannot run into each other, and the kinds do not share keys
        AuthMailJob.PasswordChanged(realm = "ab", user = "c").waitingKey() shouldNotBe
                AuthMailJob.PasswordChanged(realm = "a", user = "bc").waitingKey()
        AuthMailJob.PasswordChanged(realm = "r", user = "u").waitingKey() shouldNotBe
                AuthMailJob.SignUpAttemptNotice(realm = "r", user = "u").waitingKey()

        // An activation job is one per reserved slot already
        AuthMailJob.Activation(realm = "r", user = "u", marker = "m", resends = 0).waitingKey() shouldBe null
    }

    "the logs' description of a mail never carries the address" {
        AuthMailJob.PasswordRecovery(realm = "r", address = "someone@test.local").describe() shouldNotContain "someone"
    }
})
