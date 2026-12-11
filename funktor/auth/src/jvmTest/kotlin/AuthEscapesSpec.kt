package io.peekandpoke.funktor.auth

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** The two escape rules of auth code, one case per arm (ULTRA-00391 gate round 3). */
class AuthEscapesSpec : StringSpec({

    suspend fun aTimeout(): TimeoutCancellationException =
        try {
            withTimeout(1.milliseconds) { delay(1.seconds) }
            error("no timeout")
        } catch (e: TimeoutCancellationException) {
            e
        }

    "on the request path: a cancellation, a JVM in trouble and an assertion escape; a timeout and the rest do not" {
        AuthEscapes.onRequest(CancellationException("the call ends")) shouldBe true
        AuthEscapes.onRequest(StackOverflowError()) shouldBe true
        AuthEscapes.onRequest(AssertionError("a test's")) shouldBe true

        AuthEscapes.onRequest(aTimeout()) shouldBe false
        AuthEscapes.onRequest(IllegalStateException("down")) shouldBe false
        AuthEscapes.onRequest(NotImplementedError()) shouldBe false
    }

    "on the worker: only a JVM in trouble and the worker's own stop escape" {
        AuthEscapes.onWorker(StackOverflowError()) shouldBe true

        AuthEscapes.onWorker(AssertionError("a template's")) shouldBe false
        AuthEscapes.onWorker(CancellationException("not the worker's")) shouldBe false
        AuthEscapes.onWorker(aTimeout()) shouldBe false
        AuthEscapes.onWorker(IllegalStateException("down")) shouldBe false

        var escapes: Boolean? = null

        async {
            currentCoroutineContext().cancel()
            escapes = AuthEscapes.onWorker(IllegalStateException("anything, once the worker stops"))
        }.join()

        escapes shouldBe true
    }
})
