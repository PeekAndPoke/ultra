package io.peekandpoke.funktor.core.lifecycle

import com.typesafe.config.ConfigFactory
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import io.peekandpoke.funktor.core.config.AppConfig
import io.peekandpoke.funktor.core.config.ConfigError
import io.peekandpoke.funktor.core.config.funktor.FunktorConfig
import io.peekandpoke.funktor.core.config.ktor.KtorConfig
import io.peekandpoke.ultra.common.model.Redacted
import io.peekandpoke.ultra.security.UltraSecurityConfig
import io.peekandpoke.ultra.slumber.AwakerException

/** An app config awoken from HOCON, as an app's own config type is. */
data class CsrfSecretTestConfig(
    override val ktor: KtorConfig,
    override val funktor: FunktorConfig = FunktorConfig(),
    override val keys: Map<String, Redacted<String>> = emptyMap(),
) : AppConfig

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

    "a security block holding only csrfSecret refuses to load, naming csrfTtlMillis and not the secret" {
        val hocon = ConfigFactory.parseString(
            """
            ktor { deployment { environment = "prod" } }
            funktor { security { csrfSecret = "a-long-random-secret" } }
            """.trimIndent()
        )

        // Strict (ULTRA-00340 decision 1): no default swallows the incomplete block, so it never falls back to the
        // placeholder; the start fails at load, before the start check.
        val error = shouldThrow<ConfigError> { AppConfig.of<CsrfSecretTestConfig>(hocon) }
        val cause = error.cause.shouldBeInstanceOf<AwakerException>()

        cause.message shouldContain "root.funktor.security"
        cause.message shouldContain "csrfTtlMillis"
        error.stackTraceToString() shouldNotContain "a-long-random-secret"
    }

    "with the variable unset, a bare optional substitution refuses to load, the override idiom gives the placeholder" {
        // A name no environment sets; HOW_TO_SET says the same of CSRF_SECRET.
        val unset = "ULTRA_TEST_UNSET_CSRF_SECRET_4711"
        System.getenv(unset) shouldBe null

        fun load(security: String) = AppConfig.of<CsrfSecretTestConfig>(
            ConfigFactory.parseString(
                """
                ktor { deployment { environment = "prod" } }
                funktor { security { $security, csrfTtlMillis = 300000 } }
                """.trimIndent()
            ).resolve()
        )

        shouldThrow<ConfigError> { load("csrfSecret = ${'$'}{?$unset}") }.cause.shouldBeInstanceOf<AwakerException>()
            .message shouldContain "csrfSecret"

        val config = load("csrfSecret = \"CHANGE_ME\", csrfSecret = ${'$'}{?$unset}")
        AppStartFindings().also { CsrfSecretStartCheck(config, it).check() }.errors.single().message shouldContain
                "is the placeholder 'CHANGE_ME' (the default: `funktor.security` is missing, or CSRF_SECRET is unset " +
                "under the override idiom)"
    }

    "the same block with csrfTtlMillis starts in prod" {
        val hocon = ConfigFactory.parseString(
            """
            ktor { deployment { environment = "prod" } }
            funktor { security { csrfSecret = "a-long-random-secret", csrfTtlMillis = 300000 } }
            """.trimIndent()
        )

        val config = AppConfig.of<CsrfSecretTestConfig>(hocon)

        AppStartFindings().also { CsrfSecretStartCheck(config, it).check() }.errors.shouldBeEmpty()
    }

    "outside dev and test, the default secret is one error naming the key and the environment" {
        listOf("prod", "live", "staging", "qa", "qa-eu", "development", "local", "ci", "").forEach { environment ->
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

    "the check runs with the start checks" {
        CsrfSecretStartCheck(AppConfig.of(ktor = KtorConfig()), AppStartFindings()).executionOrder shouldBe
                AppLifeCycleHooks.ExecutionOrder.StartChecks
    }

    "outside dev and test, the literal CHANGE_ME is the placeholder error" {
        errorsOf("prod", "CHANGE_ME").single().message shouldContain "is the placeholder 'CHANGE_ME'"
    }

    "the secret is trimmed: the placeholder with whitespace is the placeholder, whitespace alone is blank" {
        listOf("CHANGE_ME ", " CHANGE_ME", "\tCHANGE_ME\n").forEach { secret ->
            withClue("'$secret'") { errorsOf("prod", secret).single().message shouldContain "is the placeholder" }
        }
        errorsOf("prod", " \n ").single().message shouldContain "is blank"
    }

    "outside dev and test, the test-only secret of UltraSecurityConfig is an error" {
        listOf("prod", "qa").forEach { environment ->
            withClue(environment) {
                errorsOf(environment, "test-only-csrf-secret").single().message shouldContain "is the test-only secret"
            }
        }
        errorsOf("test", "test-only-csrf-secret").shouldBeEmpty()
        errorsOf("dev", "test-only-csrf-secret").shouldBeEmpty()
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
