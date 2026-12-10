package io.peekandpoke.funktor.core.lifecycle

import io.ktor.server.application.Application
import io.peekandpoke.funktor.core.config.AppConfig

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

        /** The default secret of `FunktorConfig`. */
        const val PLACEHOLDER = "CHANGE_ME"
    }

    override val executionOrder = AppLifeCycleHooks.ExecutionOrder.StartChecks

    override suspend fun onAppStarting(application: Application) = check()

    internal fun check() {
        val ktor = appConfig.ktor
        if (ktor.isLocalDev || ktor.isTest) return

        val secret = appConfig.funktor.security.csrfSecret.value
        if (secret.isNotBlank() && secret != PLACEHOLDER) return

        findings.error(
            SOURCE,
            "'$CONFIG_KEY' is ${if (secret.isBlank()) "blank" else "the placeholder '$PLACEHOLDER'"} in environment " +
                    "'${ktor.deployment.environment}': csrf tokens could be forged. Set it to a long random secret " +
                    "(e.g. `csrfSecret = \${?CSRF_SECRET}` under `funktor.security` in the app's config).",
        )
    }
}
