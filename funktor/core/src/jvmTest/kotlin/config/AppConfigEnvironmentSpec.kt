package io.peekandpoke.funktor.core.config

import com.typesafe.config.ConfigFactory
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.peekandpoke.funktor.core.config.funktor.FunktorConfig
import io.peekandpoke.funktor.core.config.ktor.KtorConfig
import io.peekandpoke.funktor.core.funktorApp
import io.peekandpoke.ultra.common.model.Redacted
import io.peekandpoke.ultra.reflection.kType

data class EnvironmentSpecAppConfig(
    override val ktor: KtorConfig = KtorConfig(),
    override val funktor: FunktorConfig = FunktorConfig(),
    override val keys: Map<String, Redacted<String>> = emptyMap(),
) : AppConfig

/**
 * ULTRA-00052: loading the config is where the app refuses to start on a blank or unresolved environment. `App.run`
 * and the test harness both load through [AppConfig.of].
 */
class AppConfigEnvironmentSpec : StringSpec({

    /** Loads a config file whose `ktor.deployment.environment` is the HOCON value [environment]. */
    fun load(environment: String): EnvironmentSpecAppConfig = AppConfig.of<EnvironmentSpecAppConfig>(
        ConfigFactory.parseString("ktor { deployment { environment = $environment } }").resolve()
    )

    "a blank or unresolved environment refuses to load" {
        listOf("\"\"", "\"  \"", "\"\${ENV}\"", "\"prod-\${REGION}\"").forEach { environment ->
            withClue("environment $environment must refuse to load") {
                val error = shouldThrow<ConfigError> { load(environment) }

                error.message shouldContain "Refusing to start"
            }
        }
    }

    // The overload App.run uses: a map, not a HOCON Config
    "a blank or unresolved environment refuses to load through the map overload" {
        listOf("", "  ", "\${ENV}", "prod-\${REGION}").forEach { environment ->
            withClue("environment '$environment' must refuse to load") {
                val error = shouldThrow<ConfigError> {
                    AppConfig.of(
                        type = kType<EnvironmentSpecAppConfig>(),
                        config = mapOf("ktor" to mapOf("deployment" to mapOf("environment" to environment))),
                    )
                }

                error.message shouldContain "Refusing to start"
            }
        }
    }

    "App.run refuses to start before it builds any kontainer" {
        val app = funktorApp<EnvironmentSpecAppConfig>(kontainers = { error("not reached") })

        val error = shouldThrow<ConfigError> {
            app.run(arrayOf("-port=0", "-P:ktor.deployment.environment=\${ENV}"))
        }

        error.message shouldContain "Refusing to start"
    }

    "a named environment loads, and an unknown one is production" {
        load("\"staging\"").ktor.isProduction shouldBe true
        load("\"prod\"").ktor.isProduction shouldBe true
        load("\"dev\"").ktor.isDevelopment shouldBe true
    }
})
