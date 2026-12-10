package io.peekandpoke.funktor.auth

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain

// ULTRA-00051: a client sees a code's fixed text, never the detail an error carries for the log
class AuthErrorSpec : StringSpec({

    "every code has its wire name and its fixed client text" {
        AuthError.Code.entries.associate { it.wire to it.clientMessage } shouldBe mapOf(
            "invalid_request" to "Invalid request",
            "invalid_credentials" to "Invalid credentials",
            "weak_password" to "Weak password",
            "no_organisation_access" to "No organisation access",
            "not_supported" to "Not supported",
            "session_ended" to "Session ended",
            "session_not_established" to "Could not establish a session",
            "password_changed_meanwhile" to "Password changed meanwhile, try again",
        )
    }

    "a factory that names what it could not find keeps the name in the message, not in the client text" {
        listOf(
            AuthError.realmNotFound("realm-Secret-4711") to AuthError.Code.INVALID_REQUEST,
            AuthError.providerNotFound("provider-Secret-4711") to AuthError.Code.INVALID_REQUEST,
            AuthError.providerDoesNotSupportAction("provider-Secret-4711", "x") to AuthError.Code.NOT_SUPPORTED,
            AuthError.userNotFound("user-Secret-4711") to AuthError.Code.INVALID_CREDENTIALS,
        ).forEach { (error, code) ->
            error.code shouldBe code
            error.message!! shouldContain "Secret-4711"
            error.clientMessage shouldBe code.clientMessage
            error.clientMessage shouldNotContain "Secret-4711"
        }
    }

    "a sign-up that lost a race says nothing of an existing account" {
        AuthError.userAlreadyExists().clientMessage shouldBe "Invalid request"
    }
})
