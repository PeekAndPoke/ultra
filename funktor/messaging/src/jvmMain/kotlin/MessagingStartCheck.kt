package io.peekandpoke.funktor.messaging

import io.ktor.server.application.Application
import io.peekandpoke.funktor.core.config.ktor.KtorConfig
import io.peekandpoke.funktor.core.lifecycle.AppLifeCycleHooks
import io.peekandpoke.funktor.core.lifecycle.AppStartFindings

/**
 * Reports to [AppStartFindings] when mail would go nowhere, or to the wrong people, without a sign (ULTRA-00124).
 *
 * - Errors: no provider outside test and dev ([NO_SENDER]); dev without a [MailingDevConfig] ([DEV_WITHOUT_DEV_CONFIG]).
 * - Warning: test mode, which captures mail in memory ([TEST_MODE]), so a test config deployed by mistake shows.
 */
class MessagingStartCheck internal constructor(
    private val ktor: KtorConfig,
    private val builder: FunktorMessagingBuilder,
    private val findings: AppStartFindings,
) : AppLifeCycleHooks.OnAppStarting {

    companion object {
        /** The source of the findings. */
        const val SOURCE = "Messaging"

        /** No provider outside test and dev. */
        const val NO_SENDER: String =
            "funktor messaging has no mail provider, so every mail would be discarded while reporting success. " +
                    "Configure one with funktorMessaging { useSender { ... } }, or discard mail deliberately with " +
                    "funktorMessaging { useSender { NullEmailSender() } }."

        /** Dev without a [MailingDevConfig]. */
        const val DEV_WITHOUT_DEV_CONFIG: String =
            "funktor messaging runs in dev without a MailingDevConfig, so mail would go to the real recipients. " +
                    "Pass one with funktorMessaging { useSender(devConfig = ...) { ... } } (is the dev overrides " +
                    "file missing?), or allow it deliberately with funktorMessaging { allowDevWithoutDevConfig() }."

        /** Test mode. */
        const val TEST_MODE: String =
            "The environment is 'test': mail is captured in memory by CapturedEmails, never " +
                    "sent, full bodies and live tokens included. If this is not a test run, set " +
                    "ktor.deployment.environment to the real environment."
    }

    override val executionOrder = AppLifeCycleHooks.ExecutionOrder.StartChecks

    override suspend fun onAppStarting(application: Application) = check()

    internal fun check() {
        when {
            ktor.isTest -> findings.warning(SOURCE, TEST_MODE)

            ktor.isLocalDev -> if (builder.devConfig == null && !builder.devWithoutDevConfigAllowed) {
                findings.error(SOURCE, DEV_WITHOUT_DEV_CONFIG)
            }

            else -> if (!builder.senderConfigured) {
                findings.error(SOURCE, NO_SENDER)
            }
        }
    }
}
