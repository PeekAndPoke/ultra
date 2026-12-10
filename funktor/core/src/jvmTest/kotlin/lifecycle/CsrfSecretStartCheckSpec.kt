package io.peekandpoke.funktor.core.lifecycle

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.peekandpoke.funktor.core.config.AppConfig
import io.peekandpoke.funktor.core.config.funktor.FunktorConfig
import io.peekandpoke.funktor.core.config.ktor.KtorConfig
import io.peekandpoke.ultra.common.model.Redacted
import io.peekandpoke.ultra.security.UltraSecurityConfig

/** ULTRA-00387: outside dev and test the placeholder or a blank csrf secret is a start error. */
class CsrfSecretStartCheckSpec : StringSpec({

    fun errorsOf(environment: String, secret: String? = null): List<AppStartFindings.Finding> {
        val funktor = if (secret == null) {
            FunktorConfig()
        } else {
            FunktorConfig(security = UltraSecurityConfig(Redacted(secret), 300_000L))
        }

        val config = AppConfig.of(
            ktor = KtorConfig(deployment = KtorConfig.Deployment(environment = environment)),
            funktor = funktor,
        )

        return AppStartFindings().also { CsrfSecretStartCheck(config, it).check() }.errors
    }

    "the default of FunktorConfig is the placeholder the check looks for" {
        FunktorConfig().security.csrfSecret.value shouldBe CsrfSecretStartCheck.PLACEHOLDER
    }

    "outside dev and test, the default secret is one error naming the key and the environment" {
        listOf("prod", "live", "staging", "qa", "qa-eu", "").forEach { environment ->
            withClue(environment) {
                errorsOf(environment).single().let {
                    it.source shouldBe CsrfSecretStartCheck.SOURCE
                    it.message shouldContain "'funktor.security.csrfSecret'"
                    it.message shouldContain "'$environment'"
                }
            }
        }
    }

    "outside dev and test, a blank secret is an error too" {
        listOf("", " ", "\t").forEach { secret ->
            withClue("'$secret'") {
                errorsOf("prod", secret).single().message shouldContain "is blank"
            }
        }
    }

    "dev and test start with the default secret" {
        listOf("dev", "DEV", "test", "Test").forEach { withClue(it) { errorsOf(it).shouldBeEmpty() } }
    }

    "a set secret starts anywhere" {
        listOf("prod", "qa", "dev", "test").forEach {
            withClue(it) { errorsOf(it, "a-long-random-secret").shouldBeEmpty() }
        }
    }
})
