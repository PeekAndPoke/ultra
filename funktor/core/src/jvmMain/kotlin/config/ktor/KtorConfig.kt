package io.peekandpoke.funktor.core.config.ktor

import io.peekandpoke.funktor.core.config.ConfigError
import io.peekandpoke.ultra.common.model.Redacted


/** Typed representation of the ktor configuration block (deployment, application, security). */
data class KtorConfig(
    val deployment: Deployment = Deployment(),
    val application: Application = Application(),
    val security: Security? = null,
) {
    data class Deployment(
        val environment: String = "prod",
        val host: String = "0.0.0.0",
        val port: Int = 80,
        val sslPort: Int = 8443,
        val autoreload: Boolean = false,
        val watch: List<String> = listOf(),
    )

    data class Application(
        val id: String = "Application",
        val modules: List<String> = listOf(),
    )

    data class Security(
        val keyStore: String? = null,
        val keyAlias: String? = null,
        val keyStorePassword: Redacted<String>? = null,
        val privateKeyPassword: Redacted<String>? = null,
    )

    val isLocalDev: Boolean get() = deployment.environment.lowercase() == "dev"

    val isTest: Boolean get() = deployment.environment.lowercase() == "test"

    /** `qa`, `qa-<name>` or `qa<digits>`, any case. Not a bare prefix: `qatar` or `qaprod` are not QA. */
    val isQa: Boolean get() = qaEnvironment.matches(deployment.environment.lowercase())

    /** The one allow-list: `dev`, `test` and [isQa]. Every other environment name counts as production. */
    val isDevelopment: Boolean get() = isLocalDev || isTest || isQa

    /** Not [isDevelopment]: an unknown name (`staging`, `prd`, a typo) fails closed. */
    val isProduction: Boolean get() = !isDevelopment

    val isNotProduction: Boolean get() = isDevelopment

    /** Throws [ConfigError] when [Deployment.environment] is blank or holds an unresolved `${...}` placeholder. */
    internal fun requireValidEnvironment() {
        val environment = deployment.environment

        if (environment.isBlank() || unresolvedPlaceholder.containsMatchIn(environment)) {
            throw ConfigError(
                "ktor.deployment.environment = '$environment' is blank or an unresolved placeholder. " +
                        "Refusing to start: set it to the name of the environment, e.g. 'prod', 'dev' or 'test'."
            )
        }
    }
}

/** Top level, not a companion: Slumber reflects over [KtorConfig] and cannot read a private companion. */
private val qaEnvironment = Regex("qa(-[a-z0-9-]+|[0-9]+)?")

/** A `${...}` left behind by a template or a HOCON substitution that was never resolved. */
private val unresolvedPlaceholder = Regex("""\$\{[^}]*}""")
