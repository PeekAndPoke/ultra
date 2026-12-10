package io.peekandpoke.funktor.core.lifecycle

import io.ktor.server.application.Application
import io.peekandpoke.funktor.core.config.AppConfig
import io.peekandpoke.funktor.core.config.funktor.FunktorConfig

/**
 * Reports an error when the csrf secret is the placeholder "CHANGE_ME" or blank outside the dev and test environments
 * (ULTRA-00387): tokens signed with a key anyone can read can be forged. qa is not dev here.
 */
class CsrfSecretStartCheck(
    private val appConfig: AppConfig,
    private val findings: AppStartFindings,
) : AppLifeCycleHooks.OnAppStarting {

    companion object {
        /** The source of the findings. */
        const val SOURCE = "CsrfSecret"

        /** The config key of the secret. */
        const val CONFIG_KEY = "funktor.security.csrfSecret"

        /** The default secret of [FunktorConfig]. */
        const val PLACEHOLDER = "CHANGE_ME"

        /** How to set the secret: both keys, or the block falls back to the default (`csrfTtlMillis` has none). */
        const val HOW_TO_SET = "security { csrfSecret = \${?CSRF_SECRET}, csrfTtlMillis = 300000 } under `funktor`"
    }

    override val executionOrder = AppLifeCycleHooks.ExecutionOrder.StartChecks

    override suspend fun onAppStarting(application: Application) = check()

    internal fun check() {
        val ktor = appConfig.ktor
        if (ktor.isLocalDev || ktor.isTest) return

        val secret = appConfig.funktor.security.csrfSecret.value
        if (secret.isNotBlank() && secret != PLACEHOLDER) return

        val what = when {
            secret.isBlank() -> "is blank"
            else -> "is the placeholder '$PLACEHOLDER' (the default: `funktor.security` is missing, incomplete, it " +
                    "needs csrfSecret and csrfTtlMillis, or its env var is unset)"
        }

        findings.error(
            SOURCE,
            "'$CONFIG_KEY' $what in environment '${ktor.deployment.environment}': csrf tokens could be forged. " +
                    "Set a long random secret, e.g. $HOW_TO_SET.",
        )
    }
}
