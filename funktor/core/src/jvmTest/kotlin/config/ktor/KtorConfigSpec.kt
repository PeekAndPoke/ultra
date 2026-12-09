package io.peekandpoke.funktor.core.config.ktor

import io.kotest.assertions.throwables.shouldNotThrowAny
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.peekandpoke.funktor.core.config.ConfigError

// The environment classification decides whether error responses expose full stack traces
// (see ApiStatusPages.withCause) and whether fixtures may wipe repos, so a mis-classified environment
// leaks internals to clients or deletes data.
class KtorConfigSpec : StringSpec({

    fun configFor(environment: String) = KtorConfig(
        deployment = KtorConfig.Deployment(environment = environment)
    )

    "production environments must be recognised, in any casing" {
        listOf("live", "prod", "production", "Prod", "PROD", "Production", "LIVE").forEach { env ->
            withClue("environment '$env' must be production") {
                configFor(env).isProduction shouldBe true
                configFor(env).isNotProduction shouldBe false
            }
        }
    }

    "the default environment must be treated as production" {
        // The default is "prod" — if that were not classified as production, a default-configured
        // app would serve full stack traces to clients
        KtorConfig().isProduction shouldBe true
    }

    "development environments must not be treated as production" {
        listOf("dev", "test", "qa", "qa-2").forEach { env ->
            withClue("environment '$env' must not be production") {
                configFor(env).isProduction shouldBe false
                configFor(env).isNotProduction shouldBe true
            }
        }
    }

    // ULTRA-00052: production is everything outside the development allow-list, so a name nobody listed fails closed
    "unknown environments must be treated as production" {
        listOf(
            "staging", "prd", "preprod", "production-eu", "production-mirror", "prod-clone", "not-live",
            " prod ", "dev ", "testing", "qatar", "\${ENV}", "",
        ).forEach { env ->
            withClue("environment '$env' is not on the development allow-list, so it is production") {
                configFor(env).isProduction shouldBe true
                configFor(env).isNotProduction shouldBe false
            }
        }
    }

    "a blank environment or an unresolved placeholder refuses to start" {
        listOf("", " ", "\t", "\${ENV}", "\${?DEPLOY_ENV}", "prod-\${REGION}").forEach { env ->
            withClue("environment '$env' must be refused") {
                val error = shouldThrow<ConfigError> { configFor(env).requireValidEnvironment() }

                error.message shouldContain "Refusing to start"
            }
        }
    }

    "a named environment, known or not, is accepted" {
        listOf("prod", "dev", "test", "qa-eu", "staging", "prd", "\$ENV", "{ENV}").forEach { env ->
            withClue("environment '$env' must be accepted") {
                shouldNotThrowAny { configFor(env).requireValidEnvironment() }
            }
        }
    }

    "development environments must be recognised" {
        listOf("dev", "DEV", "test", "qa", "QA", "qa-eu", "qa-eu-2", "qa2", "QA17").forEach { env ->
            withClue("environment '$env' must be development") {
                configFor(env).isDevelopment shouldBe true
            }
        }
    }

    "qa is qa, qa-<name> or qa<digits>, not any name that starts with qa" {
        listOf("qatar", "qaprod", "qa-", "qa_eu", "qa eu", "qa2x", "qa-eu ", "qa-prod.mirror").forEach { env ->
            withClue("environment '$env' must not be qa") {
                val config = configFor(env)

                config.isQa shouldBe false
                config.isDevelopment shouldBe false
            }
        }
    }

    "production must never also count as development" {
        listOf("live", "prod", "production").forEach { env ->
            withClue("environment '$env' must not be development") {
                val config = configFor(env)

                config.isDevelopment shouldBe false
                config.isLocalDev shouldBe false
                config.isTest shouldBe false
                config.isQa shouldBe false
            }
        }
    }
})
