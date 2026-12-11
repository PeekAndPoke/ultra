package io.peekandpoke.funktor.core.lifecycle

import io.ktor.server.application.Application
import io.peekandpoke.funktor.core.config.AppConfig
import io.peekandpoke.funktor.core.config.funktor.FunktorConfig
import io.peekandpoke.ultra.security.UltraSecurityConfig

/**
 * Reports an error when the csrf secret, trimmed, is the placeholder "CHANGE_ME", blank, or the test-only secret of
 * [UltraSecurityConfig], outside the dev and test environments (ULTRA-00387): tokens signed with a key anyone can read
 * can be forged. qa is not dev here.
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

        /**
         * How to set the secret: both keys, or the block refuses to load (strict, ULTRA-00340 decision 1). A bare
         * `${?CSRF_SECRET}` with the variable unset drops the key, so the load fails too. The override idiom keeps
         * the placeholder, which this check refuses outside dev and test; `${CSRF_SECRET}` makes the variable required.
         */
        private const val HOW_TO_SET =
            "security { csrfSecret = \"CHANGE_ME\", csrfSecret = \${?CSRF_SECRET}, csrfTtlMillis = 300000 } " +
                    "under `funktor`, or csrfSecret = \${CSRF_SECRET} to require the variable"
    }

    override val executionOrder = AppLifeCycleHooks.ExecutionOrder.StartChecks

    override suspend fun onAppStarting(application: Application) = check()

    internal fun check() {
        val ktor = appConfig.ktor
        if (ktor.isLocalDev || ktor.isTest) return

        val secret = appConfig.funktor.security.csrfSecret.value.trim()
        val testOnly = UltraSecurityConfig.testOnly.csrfSecret.value

        val what = when (secret) {
            "" -> "is blank"
            testOnly -> "is the test-only secret of UltraSecurityConfig.testOnly"
            FunktorConfig.CSRF_SECRET_PLACEHOLDER -> "is the placeholder '${FunktorConfig.CSRF_SECRET_PLACEHOLDER}' " +
                    "(the default: `funktor.security` is missing, or CSRF_SECRET is unset under the override idiom)"
            else -> return
        }

        findings.error(
            SOURCE,
            "'$CONFIG_KEY' $what in environment '${ktor.deployment.environment}': csrf tokens could be forged. " +
                    "Set a long random secret, e.g. $HOW_TO_SET.",
        )
    }
}
