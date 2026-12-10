package io.peekandpoke.funktor.auth.provider

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.shouldBe
import io.peekandpoke.funktor.auth.AuthError
import io.peekandpoke.funktor.auth.AuthRandom
import io.peekandpoke.funktor.auth.AuthSystem
import io.peekandpoke.funktor.auth.MinimalTestRealm
import io.peekandpoke.funktor.auth.emails.AuthMailQueue
import io.peekandpoke.funktor.auth.model.AuthProviderModel
import io.peekandpoke.funktor.auth.model.AuthSignInRequest
import io.peekandpoke.funktor.core.config.AppConfig
import io.peekandpoke.funktor.messaging.MessagingServices
import io.peekandpoke.ultra.datetime.Kronos
import io.peekandpoke.ultra.log.Log
import io.peekandpoke.ultra.log.NullLog
import io.peekandpoke.ultra.security.jwt.JwtGenerator
import io.peekandpoke.ultra.security.password.Argon2PasswordHasher
import io.peekandpoke.ultra.security.password.BcryptPasswordHasher
import io.peekandpoke.ultra.security.password.CompoundPasswordHasher
import io.peekandpoke.ultra.security.password.PBKDF2WithHmacSHA256PasswordHasher
import io.peekandpoke.ultra.security.password.PasswordHasher

/**
 * ULTRA-00051: the dummy hash of an unknown address, through the REAL `EmailAndPasswordAuth.Services(deps, AuthMailQueue.Unconfigured)`: made by
 * the configured hasher's primary leaf (so `CompoundPasswordHasher` runs the real KDF on it) and made once.
 */
class DummyPasswordHashSpec : FreeSpec() {

    /** Counts what reaches one leaf hasher. */
    private class RecordingHasher(private val inner: PasswordHasher) : PasswordHasher {
        var hashes = 0
        var checks = 0

        override val id: String get() = inner.id

        override fun hash(password: String): PasswordHasher.Hash = inner.hash(password).also { hashes++ }

        override fun check(plaintext: String?, hash: PasswordHasher.Hash?): Boolean =
            inner.check(plaintext, hash).also { checks++ }

        override fun needsRehash(hash: PasswordHasher.Hash?): Boolean = inner.needsRehash(hash)
    }

    /** Deps with only a password hasher: an unknown-address sign-in must reach nothing else. */
    private class HasherOnlyDeps(override val passwordHasher: PasswordHasher) : AuthSystem.Deps {
        override val config: AppConfig get() = error("Not needed for test")
        override val kronos: Kronos get() = error("Not needed for test")
        override val messaging: MessagingServices get() = error("Not needed for test")
        override val jwtGenerator: JwtGenerator get() = error("Not needed for test")
        override val storage: AuthSystem.Storage get() = error("Not needed for test")
        override val log: Log = NullLog
        override val random: AuthRandom get() = error("Not needed for test")
    }

    init {
        "an unknown address costs one check on the PRIMARY leaf, against a dummy hash made once" {
            // The leaves of CompoundPasswordHasher.default, in its order, each recorded
            val leaves = listOf(
                Argon2PasswordHasher.id_m65536i2p4o32,
                BcryptPasswordHasher.l13y,
                BcryptPasswordHasher.l12y,
                PBKDF2WithHmacSHA256PasswordHasher.i310000k256,
                PBKDF2WithHmacSHA256PasswordHasher.i65536k256,
            ).map { RecordingHasher(it) }
            val primary = leaves.first()

            withClue("the leaves mirror the default compound: its hashes come from the same primary") {
                PasswordHasher.Hash.fromString(CompoundPasswordHasher.default.hashAsString("x")).id shouldBe primary.id
            }

            // One hasher for the app; `Services` (and the provider) are built per request, as in production
            val deps = HasherOnlyDeps(CompoundPasswordHasher(leaves))
            val services = EmailAndPasswordAuth.Services(deps, AuthMailQueue.Unconfigured)

            fun subjectWith(services: EmailAndPasswordAuth.Services) = EmailAndPasswordAuth(
                capabilities = setOf(AuthProviderModel.Capability.SignIn),
                frontendUrls = EmailAndPasswordAuth.FrontendUrls(baseUrl = "https://a.b.c"),
                log = NullLog,
                services = lazy { services },
            )
            val realm = MinimalTestRealm(onLoadUserByEmail = { null })
            val request = AuthSignInRequest.EmailAndPassword(
                provider = "email-password", email = "nobody@example.com", password = "a-password",
            )

            // Two requests: the second through a SECOND `Services` on the same hasher
            listOf(services, EmailAndPasswordAuth.Services(deps, AuthMailQueue.Unconfigured)).forEach {
                shouldThrow<AuthError> { subjectWith(it).signIn(realm, request) }.code shouldBe
                        AuthError.Code.INVALID_CREDENTIALS
            }

            withClue("each sign-in ran one check, on the primary leaf only") {
                primary.checks shouldBe 2
                leaves.drop(1).sumOf { it.checks } shouldBe 0
            }

            withClue("the dummy hash was made once per hasher, by the primary, across both requests") {
                primary.hashes shouldBe 1
                leaves.drop(1).sumOf { it.hashes } shouldBe 0
            }

            withClue("the dummy hash carries the primary's id, so the compound checks it with the real KDF") {
                PasswordHasher.Hash.fromString(services.dummyPasswordHash()).id shouldBe primary.id
                primary.hashes shouldBe 1
            }
        }
    }
}
