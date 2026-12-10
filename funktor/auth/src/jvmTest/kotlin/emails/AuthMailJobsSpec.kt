package io.peekandpoke.funktor.auth.emails

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.peekandpoke.funktor.core.lifecycle.AppStartFindings
import io.peekandpoke.funktor.core.lifecycle.AppStartFindings.Finding

/** The funktor-auth side of queued auth mails (ULTRA-00391). */
class AuthMailJobsSpec : StringSpec({

    "without an AuthMailQueue the app does not start" {
        val findings = AppStartFindings()

        AuthMailQueueStartCheck(AuthMailQueue.Unconfigured, findings).check()

        findings.errors shouldBe listOf(Finding(AuthMailQueueStartCheck.SOURCE, AuthMailQueueStartCheck.NO_QUEUE))
    }

    "with an AuthMailQueue it starts quietly" {
        val findings = AppStartFindings()

        AuthMailQueueStartCheck(AuthMailQueue { }, findings).check()

        findings.errors.shouldBeEmpty()
        findings.warnings.shouldBeEmpty()
    }

    "the unconfigured queue refuses to queue, rather than dropping the mail" {
        shouldThrow<IllegalStateException> {
            AuthMailQueue.Unconfigured.enqueue(AuthMailJob.PasswordChanged(realm = "r", user = "u"))
        }
    }

    "the logs' description of a mail never carries the address" {
        AuthMailJob.PasswordRecovery(realm = "r", address = "someone@test.local").describe() shouldNotContain "someone"
    }
})
