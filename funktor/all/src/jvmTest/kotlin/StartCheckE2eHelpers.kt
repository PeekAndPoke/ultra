package io.peekandpoke.funktor

import io.kotest.assertions.throwables.shouldThrowAny
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.string.shouldStartWith
import io.ktor.http.HttpMethod
import io.peekandpoke.funktor.core.lifecycle.AppStartException
import io.peekandpoke.funktor.testing.AppSpec

/** Starts the app with a first request; it fails, and this returns the message of its [AppStartException]. */
internal suspend fun AppSpec<FunktorAllTestConfig>.failedStartMessage(): String {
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

/** One error from [source], and nothing else. */
internal fun String.shouldNameOneErrorFrom(source: String) {
    this shouldStartWith "The app cannot start, 1 error(s) found at start:\n  - [$source] "
}
