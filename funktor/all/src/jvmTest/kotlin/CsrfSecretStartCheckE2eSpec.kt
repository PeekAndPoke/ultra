package io.peekandpoke.funktor

import io.kotest.assertions.throwables.shouldThrowAny
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.string.shouldStartWith
import io.ktor.http.HttpMethod
import io.peekandpoke.funktor.core.AppKontainers
import io.peekandpoke.funktor.core.config.ktor.KtorConfig
import io.peekandpoke.funktor.core.funktorApp
import io.peekandpoke.funktor.core.lifecycle.AppStartException
import io.peekandpoke.funktor.core.lifecycle.AppStartFindings
import io.peekandpoke.funktor.core.lifecycle.CsrfSecretStartCheck
import io.peekandpoke.funktor.core.model.InsightsConfig
import io.peekandpoke.funktor.messaging.MessagingStartCheck
import io.peekandpoke.funktor.testing.AppSpec
import io.peekandpoke.ultra.common.model.Redacted
import io.peekandpoke.ultra.security.UltraSecurityConfig

//  ULTRA-00387: outside dev and test the placeholder (or a blank) csrf secret stops the start  ////////////////////////

/** The suite's app in [environment] with [secret] as csrf secret; null keeps the suite's own (a set one). */
private fun csrfSecretApp(environment: String, secret: String?) = funktorApp<FunktorAllTestConfig>(
    kontainers = { config ->
        AppKontainers(
            createBlueprint(
                config.copy(
                    ktor = config.ktor.copy(deployment = KtorConfig.Deployment(environment = environment)),
                    funktor = config.funktor.copy(
                        // insights is on in the test config and refused outside development: off, so csrf is the one
                        // error
                        insights = InsightsConfig(enabled = false),
                        security = when (secret) {
                            null -> config.funktor.security
                            else -> UltraSecurityConfig(Redacted(secret), 300_000L)
                        },
                    ),
                )
            )
        )
    },
)

/** Starts the app with a first request; it fails, and this returns the message of its [AppStartException]. */
private suspend fun AppSpec<FunktorAllTestConfig>.csrfFailedStartMessage(): String {
    val thrown = shouldThrowAny {
        testApp(host = "api.funktor.local").anonymous {
            request(HttpMethod.Get, "/") {}
        }
    }

    val startError = generateSequence(thrown) { it.cause }.filterIsInstance<AppStartException>().firstOrNull()

    withClue("the start failed with an AppStartException, not with something else: $thrown") {
        startError.shouldNotBeNull()
    }

    return startError!!.message.shouldNotBeNull()
}

/** Starts the app with a first request, and checks that no start check reported an error. */
private suspend fun AppSpec<FunktorAllTestConfig>.shouldStart() {
    testApp(host = "api.funktor.local").anonymous {
        request(HttpMethod.Get, "/") {}
    }

    kontainer.get(AppStartFindings::class).errors.shouldBeEmpty()
}

private fun String.shouldBeTheOneCsrfError(environment: String) {
    this shouldStartWith "The app cannot start, 1 error(s) found at start:\n  - [${CsrfSecretStartCheck.SOURCE}] "
    this shouldContain "'${CsrfSecretStartCheck.CONFIG_KEY}'"
    this shouldContain "'$environment'"
}

/** prod with the default secret: the app does not start, and the one error names the key. */
class CsrfSecretProdDefaultE2eSpec :
    AppSpec<FunktorAllTestConfig>(csrfSecretApp("prod", CsrfSecretStartCheck.PLACEHOLDER)) {
    init {
        "an app in prod with the placeholder csrf secret does not start, and names the key" {
            csrfFailedStartMessage().let {
                it.shouldBeTheOneCsrfError("prod")
                it shouldContain "the placeholder"
            }
        }
    }
}

/** prod with a blank secret: the app does not start. */
class CsrfSecretProdBlankE2eSpec : AppSpec<FunktorAllTestConfig>(csrfSecretApp("prod", "")) {
    init {
        "an app in prod with a blank csrf secret does not start, and names the key" {
            csrfFailedStartMessage().let {
                it.shouldBeTheOneCsrfError("prod")
                it shouldContain "is blank"
            }
        }
    }
}

/** qa with the default secret: qa is not dev for this check (QUESTION in ULTRA-00387). */
class CsrfSecretQaDefaultE2eSpec :
    AppSpec<FunktorAllTestConfig>(csrfSecretApp("qa", CsrfSecretStartCheck.PLACEHOLDER)) {
    init {
        "an app in qa with the placeholder csrf secret does not start" {
            csrfFailedStartMessage().shouldBeTheOneCsrfError("qa")
        }
    }
}

/**
 * dev with the default secret: no csrf finding. The suite's app does not start as dev at all (the messaging check of
 * ULTRA-00124 wants a `MailingDevConfig`), so this reads the start's error instead of a started app.
 */
class CsrfSecretDevDefaultE2eSpec :
    AppSpec<FunktorAllTestConfig>(csrfSecretApp("dev", CsrfSecretStartCheck.PLACEHOLDER)) {
    init {
        "an app in dev with the placeholder csrf secret reports no csrf error" {
            csrfFailedStartMessage().let {
                it shouldNotContain "[${CsrfSecretStartCheck.SOURCE}]"
                it shouldContain "[${MessagingStartCheck.SOURCE}]"
            }
        }
    }
}

/** test with the default secret: the app starts. */
class CsrfSecretTestDefaultE2eSpec :
    AppSpec<FunktorAllTestConfig>(csrfSecretApp("test", CsrfSecretStartCheck.PLACEHOLDER)) {
    init {
        "an app in test with the placeholder csrf secret starts" {
            shouldStart()
        }
    }
}

/** prod with a set secret (the suite's): the app starts. */
class CsrfSecretProdSetE2eSpec : AppSpec<FunktorAllTestConfig>(csrfSecretApp("prod", null)) {
    init {
        "an app in prod with a set csrf secret starts" {
            shouldStart()
        }
    }
}
