package io.peekandpoke.funktor.messaging

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.peekandpoke.funktor.core.config.AppConfig
import io.peekandpoke.funktor.core.config.ktor.KtorConfig
import io.peekandpoke.funktor.core.lifecycle.AppLifeCycleHooks
import io.peekandpoke.funktor.core.lifecycle.AppStartFindings
import io.peekandpoke.funktor.core.lifecycle.AppStartFindings.Finding
import io.peekandpoke.funktor.messaging.senders.NullEmailSender
import io.peekandpoke.ultra.kontainer.Kontainer
import io.peekandpoke.ultra.kontainer.kontainer
import io.peekandpoke.ultra.log.ultraLogging

/** ULTRA-00124 item 1: mail that goes nowhere stops the start, and test mode says it captures. */
class MessagingStartCheckSpec : StringSpec({

    fun appKontainer(environment: String, messaging: FunktorMessagingBuilder.() -> Unit = {}): Kontainer {
        val config = AppConfig.of(ktor = KtorConfig(deployment = KtorConfig.Deployment(environment = environment)))

        return kontainer {
            instance(config)
            singleton(AppStartFindings::class)
            ultraLogging()
            funktorMessaging(config, messaging)
        }.create()
    }

    /** Runs the check the way the lifecycle finds it, and returns what it reported. */
    fun findingsOf(environment: String, messaging: FunktorMessagingBuilder.() -> Unit = {}): AppStartFindings {
        val subject = appKontainer(environment, messaging)

        subject.getAll(AppLifeCycleHooks.OnAppStarting::class).filterIsInstance<MessagingStartCheck>().single().check()

        return subject.get(AppStartFindings::class)
    }

    fun error(message: String) = Finding(MessagingStartCheck.SOURCE, message)

    "the check is a start check" {
        appKontainer("prod").get(MessagingStartCheck::class).executionOrder shouldBe
                AppLifeCycleHooks.ExecutionOrder.StartChecks
    }

    "production without a sender is an error" {
        val findings = findingsOf("prod")

        findings.errors shouldBe listOf(error(MessagingStartCheck.NO_SENDER))
        findings.warnings.shouldBeEmpty()
    }

    "any environment outside test and dev without a sender is an error" {
        findingsOf("qa").errors shouldBe listOf(error(MessagingStartCheck.NO_SENDER))
        findingsOf("staging").errors shouldBe listOf(error(MessagingStartCheck.NO_SENDER))
    }

    "production with a sender starts" {
        val findings = findingsOf("prod") { useSender { NullEmailSender() } }

        findings.errors.shouldBeEmpty()
        findings.warnings.shouldBeEmpty()
    }

    "dev without a devConfig is an error, even with a sender" {
        findingsOf("dev") { useSender { NullEmailSender() } }.errors shouldBe
                listOf(error(MessagingStartCheck.DEV_WITHOUT_DEV_CONFIG))
    }

    "dev without a devConfig and without a sender says that mail is discarded" {
        findingsOf("dev").errors shouldBe listOf(error(MessagingStartCheck.DEV_WITHOUT_DEV_CONFIG_NO_SENDER))
    }

    "dev with a devConfig that disables mail starts quietly" {
        val findings = findingsOf("dev") { useSender(devConfig = MailingDevConfig(disableEmails = true)) { NullEmailSender() } }

        findings.errors.shouldBeEmpty()
        findings.warnings.shouldBeEmpty()
    }

    "dev with a devConfig that redirects to a valid address starts quietly" {
        val findings = findingsOf("dev") {
            useSender(devConfig = MailingDevConfig(destination = "me@corp.test")) { NullEmailSender() }
        }

        findings.errors.shouldBeEmpty()
        findings.warnings.shouldBeEmpty()
    }

    "dev with a devConfig that neither disables nor redirects is a warning, not an error" {
        listOf(MailingDevConfig(), MailingDevConfig(destination = ""), MailingDevConfig(destination = "not-an-address"))
            .forEach { devConfig ->
                val findings = findingsOf("dev") { useSender(devConfig = devConfig) { NullEmailSender() } }

                findings.errors.shouldBeEmpty()
                findings.warnings shouldBe listOf(Finding(MessagingStartCheck.SOURCE, MessagingStartCheck.DEV_CONFIG_DELIVERS))
            }
    }

    "a devConfig outside dev and test is a warning" {
        listOf("prod", "qa").forEach { environment ->
            val findings = findingsOf(environment) {
                useSender(devConfig = MailingDevConfig(disableEmails = true)) { NullEmailSender() }
            }

            findings.errors.shouldBeEmpty()
            findings.warnings shouldBe listOf(Finding(MessagingStartCheck.SOURCE, MessagingStartCheck.DEV_CONFIG_OUTSIDE_DEV))
        }
    }

    "dev without a devConfig starts when the app allows it" {
        val findings = findingsOf("dev") {
            useSender { NullEmailSender() }
            allowDevWithoutDevConfig()
        }

        findings.errors.shouldBeEmpty()
        findings.warnings.shouldBeEmpty()
    }

    "test mode is one warning, never an error" {
        val findings = findingsOf("test")

        findings.errors.shouldBeEmpty()
        findings.warnings shouldBe listOf(Finding(MessagingStartCheck.SOURCE, MessagingStartCheck.TEST_MODE))
    }

    "each message names its fix" {
        MessagingStartCheck.NO_SENDER shouldContain "useSender { NullEmailSender() }"
        MessagingStartCheck.DEV_WITHOUT_DEV_CONFIG shouldContain "allowDevWithoutDevConfig()"
        MessagingStartCheck.DEV_WITHOUT_DEV_CONFIG_NO_SENDER shouldContain "allowDevWithoutDevConfig()"
        MessagingStartCheck.DEV_CONFIG_DELIVERS shouldContain "disableEmails = true"
        MessagingStartCheck.DEV_CONFIG_OUTSIDE_DEV shouldContain "no devConfig"
        MessagingStartCheck.TEST_MODE shouldContain "ktor.deployment.environment"
    }
})
