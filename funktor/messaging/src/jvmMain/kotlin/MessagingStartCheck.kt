package io.peekandpoke.funktor.messaging

import io.ktor.server.application.Application
import io.peekandpoke.funktor.core.config.ktor.KtorConfig
import io.peekandpoke.funktor.core.lifecycle.AppLifeCycleHooks
import io.peekandpoke.funktor.core.lifecycle.AppStartFindings
import io.peekandpoke.ultra.common.isEmail

/**
 * Reports to [AppStartFindings] when mail would go nowhere, or to the wrong people, without a sign (ULTRA-00124).
 *
 * - Errors: no provider outside test and dev ([NO_SENDER]); dev without a [MailingDevConfig]
 *   ([DEV_WITHOUT_DEV_CONFIG], [DEV_WITHOUT_DEV_CONFIG_NO_SENDER]).
 * - Warnings: test mode, which captures mail in memory ([TEST_MODE]), so a test config deployed by mistake shows; a
 *   dev config in dev that neither disables nor redirects ([DEV_CONFIG_DELIVERS]); a dev config outside dev and test
 *   ([DEV_CONFIG_OUTSIDE_DEV]).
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

        /** Dev without a [MailingDevConfig], with a provider. */
        const val DEV_WITHOUT_DEV_CONFIG: String =
            "funktor messaging runs in dev without a MailingDevConfig, so mail from this box goes to the real " +
                    "recipients. Pass one that disables or redirects mail with funktorMessaging { useSender(devConfig " +
                    "= MailingDevConfig(disableEmails = true)) { ... } } (is the dev overrides file missing?), or " +
                    "allow it deliberately with funktorMessaging { allowDevWithoutDevConfig() }."

        /** Dev without a [MailingDevConfig] and without a provider. */
        const val DEV_WITHOUT_DEV_CONFIG_NO_SENDER: String =
            "funktor messaging runs in dev without a MailingDevConfig and without a mail provider, so every mail " +
                    "is discarded while reporting success. Configure both with funktorMessaging { useSender(devConfig " +
                    "= ...) { ... } }, or allow it deliberately with funktorMessaging { allowDevWithoutDevConfig() }."

        /** Dev with a [MailingDevConfig] that neither disables mail nor redirects it to a valid address. */
        const val DEV_CONFIG_DELIVERS: String =
            "funktor messaging runs in dev with a MailingDevConfig that neither disables mail nor redirects it to a " +
                    "valid address, so mail from this box goes to the real recipients. Set disableEmails = true, or " +
                    "destination to your own inbox."

        /** A [MailingDevConfig] outside dev and test. */
        const val DEV_CONFIG_OUTSIDE_DEV: String =
            "funktor messaging has a MailingDevConfig outside dev and test, so mail here is prefixed, and discarded " +
                    "or redirected as it says. Pass no devConfig to useSender in this environment."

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

            ktor.isLocalDev -> checkDev(builder.devConfig)

            else -> {
                if (!builder.senderConfigured) findings.error(SOURCE, NO_SENDER)
                if (builder.devConfig != null) findings.warning(SOURCE, DEV_CONFIG_OUTSIDE_DEV)
            }
        }
    }

    private fun checkDev(devConfig: MailingDevConfig?) {
        when {
            devConfig == null -> when {
                builder.devWithoutDevConfigAllowed -> Unit
                builder.senderConfigured -> findings.error(SOURCE, DEV_WITHOUT_DEV_CONFIG)
                else -> findings.error(SOURCE, DEV_WITHOUT_DEV_CONFIG_NO_SENDER)
            }

            // the same rule as the redirect itself (MailingOverrides.developmentMode)
            !devConfig.disableEmails && devConfig.destination?.isEmail() != true ->
                findings.warning(SOURCE, DEV_CONFIG_DELIVERS)
        }
    }
}
