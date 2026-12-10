package io.peekandpoke.funktor.auth.api

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.peekandpoke.funktor.auth.AuthError

/** ULTRA-00051 round 1: a refusal's log line cannot be forged by a caller-supplied realm or provider name. */
class AuthAnswersSpec : StringSpec({

    "control characters and line separators in a refusal's message are escaped in its log line" {
        val forged = "x" + Char(0x0A) + "INFO forged line" + Char(0x0D) + Char(0x2028) + Char(0x1B) + "[31m"

        val line = AuthAnswers.refusalLogLine(flow = "sign-in", error = AuthError.providerNotFound(forged))

        line shouldNotContain Char(0x0A).toString()
        line shouldNotContain Char(0x0D).toString()
        line shouldNotContain Char(0x2028).toString()
        line shouldNotContain Char(0x1B).toString()
        line shouldBe "Auth sign-in refused (invalid_request): Provider 'x<0x0A>INFO forged line<0x0D><0x2028><0x1B>[31m' not found"
    }

    "plain text passes unchanged" {
        AuthAnswers.escapeForLog("Realm not found: my-realm äöü") shouldBe "Realm not found: my-realm äöü"
    }
})
