package io.peekandpoke.funktor

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.ktor.http.HttpStatusCode
import io.peekandpoke.funktor.auth.AuthSystem
import io.peekandpoke.funktor.auth.SessionClaims
import io.peekandpoke.funktor.auth.api.AuthApiFeature
import io.peekandpoke.funktor.auth.api.AuthApiFeature.RealmParam
import io.peekandpoke.funktor.auth.domain.AuthRecord
import io.peekandpoke.funktor.auth.domain.TokenHash
import io.peekandpoke.funktor.auth.model.AuthActivateAccountRequest
import io.peekandpoke.funktor.auth.model.AuthActivateAccountResponse
import io.peekandpoke.funktor.auth.model.AuthRecoverAccountRequest
import io.peekandpoke.funktor.auth.model.AuthRecoverAccountResponse
import io.peekandpoke.funktor.auth.model.AuthSetPasswordRequest
import io.peekandpoke.funktor.auth.model.AuthSignInRequest
import io.peekandpoke.funktor.auth.model.AuthSignInResponse
import io.peekandpoke.funktor.auth.model.bearerToken
import io.peekandpoke.funktor.auth.provider.EmailAndPasswordAuth
import io.peekandpoke.funktor.core.App
import io.peekandpoke.funktor.testing.AppSpec
import io.peekandpoke.ultra.datetime.Kronos
import io.peekandpoke.ultra.model.Message
import io.peekandpoke.ultra.security.jwt.JwtGenerator
import io.peekandpoke.ultra.security.user.EmailAddress
import io.peekandpoke.ultra.security.user.UserId
import io.peekandpoke.ultra.vault.Stored
import io.peekandpoke.ultra.vault.value
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds

class PasswordRaceKarangoE2eSpec : PasswordRaceE2eSpec(sessionKarangoApp) {
    override val users: HardeningUsers by service(HardeningKaUsersRepo::class)
}

class PasswordRaceMonkoE2eSpec : PasswordRaceE2eSpec(sessionMonkoApp) {
    override val users: HardeningUsers by service(HardeningMoUsersRepo::class)
}

/**
 * ULTRA-00378: a password reset raced by an authenticated password change, through the real API on both backends. The
 * attacker knows the old password and holds a session; the victim resets. Deterministic: the attacker's request is
 * paused inside the provider (`PasswordGate`) while the reset runs to the end. The reset must win: the attacker's
 * password is not usable, the attacker's session is ended, and the victim's sessions after the reset survive.
 */
abstract class PasswordRaceE2eSpec(app: App.Definition<FunktorAllTestConfig>) : AppSpec<FunktorAllTestConfig>(app) {

    abstract val users: HardeningUsers

    private val api by service(AuthApiFeature::class)
    private val authSystem by service(AuthSystem::class)
    private val jwt by service(JwtGenerator::class)
    private val kronos get() = kontainer.get(Kronos::class) as Kronos.Mutable

    private val records get() = authSystem.deps.storage.authRecords
    private val realm = SessionE2eRealm.PLAIN
    private val provider = EmailAndPasswordAuth.ID

    private val oldPassword = "Race-old-1234!"
    private val attackerPassword = "Race-attacker-1234!"
    private val resetPassword = "Race-reset-1234!"

    private var counter = 0

    private fun app() = testApp(host = "api.funktor.local")

    /** An active user whose password is [oldPassword]. */
    private suspend fun newUser(tag: String): Stored<TestUser> {
        val email = "$tag-${System.currentTimeMillis()}-${++counter}@race.test"
        val user = users.create(TestUser(name = tag, email = EmailAddress.of(email)))

        records.create(
            AuthRecord.Password(
                realm = realm, ownerId = UserId(user._id), token = authSystem.deps.passwordHasher.hashAsString(oldPassword),
            )
        )

        return user
    }

    /** Signs [user] in with [password]: the token, or null when the sign-in is refused. */
    private suspend fun signIn(user: Stored<TestUser>, password: String): String? =
        signInAnswer(user, password).token

    /** A sign-in's answer: status, messages, and the token when it succeeded. */
    data class SignInAnswer(val status: HttpStatusCode, val messages: List<Message>, val token: String?)

    private suspend fun signInAnswer(user: Stored<TestUser>, password: String): SignInAnswer {
        var answer: SignInAnswer? = null

        with(app()) {
            anonymous {
                api.authLogin.signIn(
                    RealmParam(realm),
                    body = AuthSignInRequest.EmailAndPassword(
                        provider = provider, email = user.value.email.value, password = password,
                    ),
                ) {
                    val token = if (status == HttpStatusCode.OK) {
                        apiResponseData<AuthSignInResponse>().shouldBeInstanceOf<AuthSignInResponse.Success>().bearerToken
                    } else {
                        null
                    }
                    answer = SignInAnswer(status, app().run { apiResponse<Any?>() }.messages.orEmpty(), token)
                }
            }
        }

        return answer.shouldNotBeNull()
    }

    /** The session rows of [user] in the realm, read from the database. */
    private suspend fun sessionRowsOf(user: Stored<TestUser>) =
        records.adapter.findAllByOwner(realm, AuthRecord.Session.identifier, UserId(user._id))

    /** A pending account holding a sign-up password ([oldPassword]) and an activation link; the link's raw token. */
    private suspend fun pendingUser(tag: String): Pair<Stored<TestUser>, String> {
        val email = "$tag-${System.currentTimeMillis()}-${++counter}@race.test"
        val user = users.create(TestUser(name = tag, email = EmailAddress.of(email)))
        val owner = UserId(user._id)
        val link = "a-race-activation-token-${System.nanoTime()}-${++counter}"
        records.create(AuthRecord.PendingActivation(realm = realm, ownerId = owner))
        // A password left by a sign-up before email first: the account holds one while pending
        records.create(
            AuthRecord.Password(realm = realm, ownerId = owner, token = authSystem.deps.passwordHasher.hashAsString(oldPassword))
        )
        records.create(
            AuthRecord.EmailVerificationToken(
                realm = realm, ownerId = owner,
                expiresAt = kronos.instantNow().plus(1.days).toEpochSeconds(), tokenHash = TokenHash.of(link),
            )
        )

        return user to link
    }

    /** Activates through the link [token] with [password]; the answer. */
    private suspend fun activate(token: String, password: String): AuthActivateAccountResponse {
        var answer: AuthActivateAccountResponse? = null

        with(app()) {
            anonymous {
                api.authLogin.activateAccount(
                    RealmParam(realm),
                    body = AuthActivateAccountRequest(
                        provider = provider, token = token, password = password, displayName = "Activated",
                    ),
                ) {
                    answer = apiResponseData<AuthActivateAccountResponse>()
                }
            }
        }

        return answer.shouldNotBeNull()
    }

    /** The answer to a password change through [token]: status and the envelope's message texts. */
    private suspend fun setPassword(token: String, user: Stored<TestUser>, current: String, new: String): Answer {
        var answer: Answer? = null

        with(app()) {
            authenticate(token) {
                api.authUser.setPassword(
                    RealmParam(realm),
                    body = AuthSetPasswordRequest(
                        provider = provider, userId = UserId(user._id), currentPassword = current, newPassword = new,
                    ),
                ) {
                    answer = Answer(status, app().run { apiResponse<Any?>() }.messages.orEmpty())
                }
            }
        }

        return answer.shouldNotBeNull()
    }

    /** Completes a password reset of [user] to [password] with a fresh link; asserts its success is [succeeds]. */
    private suspend fun reset(user: Stored<TestUser>, password: String, succeeds: Boolean = true) {
        val raw = "a-race-reset-token-${System.nanoTime()}-${++counter}"

        records.create(
            AuthRecord.PasswordRecoveryToken(
                realm = realm, ownerId = UserId(user._id),
                expiresAt = kronos.instantNow().plus(1.days).toEpochSeconds(), tokenHash = TokenHash.of(raw),
            )
        )

        with(app()) {
            anonymous {
                api.authLogin.recoverAccountSetPasswordWithToken(
                    RealmParam(realm),
                    body = AuthRecoverAccountRequest.SetPasswordWithToken(provider = provider, token = raw, password = password),
                ) {
                    status shouldBe HttpStatusCode.OK
                    apiResponseData<AuthRecoverAccountResponse.SetPasswordWithToken>().shouldNotBeNull().success shouldBe succeeds
                }
            }
        }
    }

    /** True when the session behind [token] is still live (stored and not ended by a password change). */
    private suspend fun isLive(token: String): Boolean {
        var live: Boolean? = null

        with(app()) {
            authenticate(token) {
                request(route = api.authUser.getMyApiAccess) { live = status == HttpStatusCode.OK }
            }
        }

        return live.shouldNotBeNull()
    }

    private fun claimsOf(token: String): SessionClaims = SessionClaims.of(jwt.verify(token)).shouldNotBeNull()

    data class Answer(val status: HttpStatusCode, val messages: List<Message>)

    /** What a won reset leaves behind, whichever request lost. */
    private suspend fun expectTheResetWon(user: Stored<TestUser>, attacker: String, victim: String) {
        withClue("the attacker's password is not usable") { signIn(user, attackerPassword) shouldBe null }
        withClue("neither is the old one") { signIn(user, oldPassword) shouldBe null }
        withClue("the reset's password is") { signIn(user, resetPassword).shouldNotBeNull() }
        withClue("the attacker's session is ended") { isLive(attacker) shouldBe false }
        withClue("the victim's session after the reset survives") { isLive(victim) shouldBe true }
    }

    init {
        afterEach {
            PasswordGate.reset()
            SessionGate.onActivated = {}
        }

        "A reset overtaken by a password change between its read and its write re-reads and wins all the same" {
            val user = newUser("race-reverse")
            val attacker = signIn(user, oldPassword).shouldNotBeNull()

            val gate = PasswordGate().also { PasswordGate.beforeGenerationStep = it }

            coroutineScope {
                // The victim's reset has read the generation and is about to step it; now the attacker changes it
                val resetting = async { reset(user, resetPassword) }
                withTimeout(30.seconds) { gate.reached.await() }

                val answer = setPassword(attacker, user, current = oldPassword, new = attackerPassword)
                withClue("the change landed first, so it succeeded") { answer.status shouldBe HttpStatusCode.OK }
                withClue("and its own session was kept") { isLive(attacker) shouldBe true }

                gate.release.complete(Unit)
                resetting.await()

                val victim = signIn(user, resetPassword).shouldNotBeNull()

                expectTheResetWon(user, attacker, victim)

                withClue("the reset stepped once more after the change's step: it re-read and tried again") {
                    authSystem.getRealm(realm).authGenerationOf(UserId(user._id)) shouldBe 2L
                }
            }
        }

        "A reset losing a pending account to its activation takes nothing: the activation's password is current" {
            val (user, link) = pendingUser("race-activate")

            val gate = PasswordGate().also { PasswordGate.afterPasswordWrite = it }

            coroutineScope {
                // The reset has written its record (inert), not yet claimed the account; the activation wins it
                val resetting = async { reset(user, resetPassword, succeeds = false) }
                withTimeout(30.seconds) { gate.reached.await() }

                withClue("a pending account is not adopted: the reset names nothing before it claimed the account") {
                    records.generationOf(realm, UserId(user._id)) shouldBe null
                }

                activate(link, attackerPassword).success shouldBe true

                gate.release.complete(Unit)
                resetting.await()
            }

            withClue("the activation's password is the current one") { signIn(user, attackerPassword).shouldNotBeNull() }
            withClue("the sign-up password is gone") { signIn(user, oldPassword) shouldBe null }
            withClue("the losing reset's is not usable") { signIn(user, resetPassword) shouldBe null }
        }

        "An activation's session carries the generation its own step reached: a reset right after it ends it" {
            val (user, link) = pendingUser("race-activate-session")

            // After the provider activated (and stepped), before the realm signs the user in: a reset elsewhere
            SessionGate.onActivated = { userId ->
                if (userId == UserId(user._id)) {
                    SessionGate.onActivated = {}
                    val plain = authSystem.getRealm(realm)
                    val generation = plain.bumpAuthGeneration(userId, password = null)
                    plain.endSessionsOf(userId, keep = null, generation = generation)
                }
            }

            val answer = activate(link, resetPassword)

            answer.success shouldBe true
            withClue("no session survives the reset that came after the activation's step") {
                answer.signIn shouldBe null
                sessionRowsOf(user) shouldBe emptyList()
            }
        }

        "A sign-in that read the generation before its check, overtaken by a reset after the check, gets no session" {
            val user = newUser("race-signin")

            // The second read of the current password is the sign-in's re-check: it pauses after it, check passed
            val gate = PasswordGate().also {
                PasswordGate.passwordReadsToSkip = 1
                PasswordGate.afterPasswordRead = it
            }

            coroutineScope {
                val signingIn = async { signInAnswer(user, oldPassword) }
                withTimeout(30.seconds) { gate.reached.await() }

                reset(user, resetPassword)

                gate.release.complete(Unit)
                val answer = signingIn.await()

                withClue("the late sign-in is refused") {
                    answer.token shouldBe null
                    answer.status shouldBe HttpStatusCode.Forbidden
                    // A public route: one fixed text, no code (ULTRA-00051)
                    answer.messages.map { it.text } shouldBe listOf("Sign-in failed")
                }
                withClue("and leaves no session row") { sessionRowsOf(user) shouldBe emptyList() }
            }
        }

        "setPasswordOf makes the password current and ends every session; a Password record created directly does not" {
            val user = newUser("set-by-code")
            val owner = UserId(user._id)
            val setByCode = "Set-by-code-1234!"

            reset(user, resetPassword)
            val session = signIn(user, resetPassword).shouldNotBeNull()

            withClue("A password record created directly stays inert: the generation names the current one") {
                records.create(
                    AuthRecord.Password(
                        realm = realm, ownerId = owner, token = authSystem.deps.passwordHasher.hashAsString(attackerPassword),
                    )
                )
                signIn(user, attackerPassword) shouldBe null
                signIn(user, resetPassword).shouldNotBeNull()
            }

            authSystem.getRealm(realm).setPasswordOf(owner, setByCode) shouldBe 2L

            signIn(user, setByCode).shouldNotBeNull()
            signIn(user, resetPassword) shouldBe null
            signIn(user, attackerPassword) shouldBe null
            withClue("every session of the user ended, as by a reset") { isLive(session) shouldBe false }
        }

        "setPasswordOf on a user stored before generations: the new password is current, the old one and its sessions end" {
            val user = newUser("set-by-code-legacy")
            val session = signIn(user, oldPassword).shouldNotBeNull()

            authSystem.getRealm(realm).setPasswordOf(UserId(user._id), resetPassword) shouldBe 1L

            signIn(user, resetPassword).shouldNotBeNull()
            signIn(user, oldPassword) shouldBe null
            isLive(session) shouldBe false
        }

        "A session from before any generation (generation 0) works, and the first reset ends it" {
            val user = newUser("race-legacy")
            val old = signIn(user, oldPassword).shouldNotBeNull()

            withClue("No generation record yet: the newest password record counts, the session is live at 0") {
                records.generationOf(realm, UserId(user._id)) shouldBe null
                records.adapter.findByTokenHash(realm, AuthRecord.Session.identifier, TokenHash.of(claimsOf(old).sessionId))
                    .shouldNotBeNull().value.shouldBeInstanceOf<AuthRecord.Session>().generation shouldBe 0L
                isLive(old) shouldBe true
            }

            reset(user, resetPassword)

            isLive(old) shouldBe false
            signIn(user, oldPassword) shouldBe null
            signIn(user, resetPassword).shouldNotBeNull()
        }

        "A password change that checked the old password before a reset loses: a clean error, the reset wins" {
            val user = newUser("race-read")
            val attacker = signIn(user, oldPassword).shouldNotBeNull()

            val gate = PasswordGate().also { PasswordGate.afterPasswordRead = it }

            coroutineScope {
                val change = async { setPassword(attacker, user, current = oldPassword, new = attackerPassword) }

                // The attacker's request has read (and will check) the old password; now the victim resets
                withTimeout(30.seconds) { gate.reached.await() }
                reset(user, resetPassword)
                val victim = signIn(user, resetPassword).shouldNotBeNull()

                gate.release.complete(Unit)
                val answer = change.await()

                expectTheResetWon(user, attacker, victim)

                withClue("the late change is refused with a clear message") {
                    answer.status shouldBe HttpStatusCode.BadRequest
                    answer.messages.map { it.type to it.text } shouldBe listOf(
                        Message.Type.info to "Password changed meanwhile, try again",
                        Message.Type.error to "password_changed_meanwhile",
                    )
                }
            }
        }

        "A password change whose step fails after a reset won ends only the sessions behind the reset: the victim's live" {
            val user = newUser("race-step-fails")
            val attacker = signIn(user, oldPassword).shouldNotBeNull()

            val gate = PasswordGate(fail = true).also { PasswordGate.beforeGenerationStep = it }

            coroutineScope {
                val change = async { setPassword(attacker, user, current = oldPassword, new = attackerPassword) }

                // The attacker's step is about to be written; the victim resets and signs in; then the step fails
                withTimeout(30.seconds) { gate.reached.await() }
                reset(user, resetPassword)
                val victim = signIn(user, resetPassword).shouldNotBeNull()

                gate.release.complete(Unit)
                withClue("the failed change is not a success") { change.await().status shouldNotBe HttpStatusCode.OK }

                expectTheResetWon(user, attacker, victim)
            }
        }

        "A password change whose sessions end after a reset won ends those behind ITS step only: the victim's live" {
            val user = newUser("race-step-then-reset")
            val attacker = signIn(user, oldPassword).shouldNotBeNull()

            val gate = PasswordGate().also { PasswordGate.afterGenerationStep = it }

            coroutineScope {
                val change = async { setPassword(attacker, user, current = oldPassword, new = attackerPassword) }

                // The attacker's step won; before it ends the sessions, the victim resets and signs in
                withTimeout(30.seconds) { gate.reached.await() }
                reset(user, resetPassword)
                val victim = signIn(user, resetPassword).shouldNotBeNull()

                gate.release.complete(Unit)
                change.await()

                expectTheResetWon(user, attacker, victim)
            }
        }

        "An activation's clean-up keeps a password written after its own, which a later step names" {
            val (user, link) = pendingUser("cleanup-later-record")
            val owner = UserId(user._id)
            val setByCode = "Set-by-code-1234!"

            val activated = PasswordGate().also { PasswordGate.afterGenerationStep = it }

            coroutineScope {
                // The activation won and stepped; its clean-up has not run yet
                val activating = async { activate(link, resetPassword) }
                withTimeout(30.seconds) { activated.reached.await() }

                // A password set by code is written now (after the activation's), its step still to come
                val written = PasswordGate().also { PasswordGate.beforeGenerationStep = it }
                val setting = async { authSystem.getRealm(realm).setPasswordOf(owner, setByCode) }
                withTimeout(30.seconds) { written.reached.await() }

                activated.release.complete(Unit)
                activating.await().success shouldBe true

                written.release.complete(Unit)
                setting.await()
            }

            val answer = signInAnswer(user, setByCode)
            withClue("the password set by code is current and usable: $answer, ${records.generationOf(realm, owner)}") {
                answer.token.shouldNotBeNull()
            }
            withClue("the activation's is not") { signIn(user, resetPassword) shouldBe null }
            withClue("the sign-up password is gone") { signIn(user, oldPassword) shouldBe null }
        }

        "An activation's clean-up keeps an older password that a later step made current" {
            val (user, link) = pendingUser("cleanup-current-record")
            val owner = UserId(user._id)
            val setByCode = "Set-by-code-1234!"

            val written = PasswordGate().also { PasswordGate.beforeGenerationStep = it }

            coroutineScope {
                // A password set by code is written first (older than the activation's), its step still to come
                val setting = async { authSystem.getRealm(realm).setPasswordOf(owner, setByCode) }
                withTimeout(30.seconds) { written.reached.await() }

                // The activation writes, wins and steps; its clean-up has not run yet
                val activated = PasswordGate().also { PasswordGate.afterGenerationStep = it }
                val activating = async { activate(link, resetPassword) }
                withTimeout(30.seconds) { activated.reached.await() }

                // The code's step lands after the activation's: its older record is current now
                written.release.complete(Unit)
                setting.await()

                activated.release.complete(Unit)
                activating.await().success shouldBe true
            }

            withClue("the password set by code is current and usable") { signIn(user, setByCode).shouldNotBeNull() }
            withClue("the activation's is not") { signIn(user, resetPassword) shouldBe null }
        }

        "setPasswordOf whose step fails still ends the user's sessions, and rethrows" {
            val user = newUser("set-by-code-fails")
            val session = signIn(user, oldPassword).shouldNotBeNull()

            PasswordGate(fail = true).also { it.release.complete(Unit) }.also { PasswordGate.beforeGenerationStep = it }

            shouldThrow<IllegalStateException> { authSystem.getRealm(realm).setPasswordOf(UserId(user._id), resetPassword) }

            withClue("the step may still land: the sessions it would end, end") { isLive(session) shouldBe false }
            val answer = signInAnswer(user, oldPassword)
            withClue("it did not land here: the old password is still current: $answer") { answer.token.shouldNotBeNull() }
        }

        "A password change whose step fails does not carry its session past the next reset" {
            val user = newUser("failed-step-then-reset")
            val session = signIn(user, oldPassword).shouldNotBeNull()

            PasswordGate(fail = true).also { it.release.complete(Unit) }.also { PasswordGate.beforeGenerationStep = it }

            withClue("the change fails: its step never landed") {
                setPassword(session, user, current = oldPassword, new = attackerPassword).status shouldNotBe HttpStatusCode.OK
            }

            withClue("the failed change spares the caller's own session") { isLive(session) shouldBe true }

            reset(user, resetPassword)

            withClue("the reset ends the caller's session: the failed change did not re-stamp it") {
                isLive(session) shouldBe false
            }
        }

        "A password change failing after a reset's step, before its session end, does not save its session" {
            val user = newUser("failed-step-in-reset")
            val session = signIn(user, oldPassword).shouldNotBeNull()

            val failing = PasswordGate(fail = true).also { PasswordGate.beforeGenerationStep = it }

            coroutineScope {
                val change = async { setPassword(session, user, current = oldPassword, new = attackerPassword) }
                withTimeout(30.seconds) { failing.reached.await() }

                // The reset steps, then pauses before it ends the sessions: the caller's row still exists
                val stepped = PasswordGate().also { PasswordGate.afterGenerationStep = it }
                val resetting = async { reset(user, resetPassword) }
                withTimeout(30.seconds) { stepped.reached.await() }

                // The change's step fails now; its handler ends sessions while the row is still there
                failing.release.complete(Unit)
                change.await().status shouldNotBe HttpStatusCode.OK

                stepped.release.complete(Unit)
                resetting.await()
            }

            withClue("the reset ends the caller's session") { isLive(session) shouldBe false }
            withClue("the reset's password is current") { signIn(user, resetPassword).shouldNotBeNull() }
        }

        "A password change failing after a reset that landed past its check ends no session of the reset" {
            val user = newUser("failed-write-after-reset")
            val attacker = signIn(user, oldPassword).shouldNotBeNull()

            val checked = PasswordGate().also { PasswordGate.afterPasswordRead = it }

            coroutineScope {
                // The change read the generation and the old password; a reset lands and the victim signs in
                val change = async { setPassword(attacker, user, current = oldPassword, new = attackerPassword) }
                withTimeout(30.seconds) { checked.reached.await() }

                reset(user, resetPassword)
                val victim = signIn(user, resetPassword).shouldNotBeNull()

                // Then the change's record write fails
                PasswordGate(fail = true).also { it.release.complete(Unit) }.also { PasswordGate.afterPasswordWrite = it }
                checked.release.complete(Unit)
                change.await().status shouldNotBe HttpStatusCode.OK

                expectTheResetWon(user, attacker, victim)
            }
        }

        "A password change whose step landed but answered a failure spares its session for exactly that step" {
            val user = newUser("landed-step-fails")
            val session = signIn(user, oldPassword).shouldNotBeNull()

            PasswordGate(fail = true).also { it.release.complete(Unit) }.also { PasswordGate.afterGenerationStep = it }

            withClue("the caller sees a failure, though the step landed") {
                setPassword(session, user, current = oldPassword, new = attackerPassword).status shouldNotBe HttpStatusCode.OK
                authSystem.getRealm(realm).authGenerationOf(UserId(user._id)) shouldBe 1L
            }

            withClue("the generation record's keep spares the caller for that one step") { isLive(session) shouldBe true }

            reset(user, resetPassword)

            withClue("and the next step ends it") { isLive(session) shouldBe false }
        }

        "A password change whose record was written before a reset loses too: the reset wins" {
            val user = newUser("race-write")
            val attacker = signIn(user, oldPassword).shouldNotBeNull()

            val gate = PasswordGate().also { PasswordGate.afterPasswordWrite = it }

            coroutineScope {
                val change = async { setPassword(attacker, user, current = oldPassword, new = attackerPassword) }

                // The attacker's new password record is in the database; now the victim resets
                withTimeout(30.seconds) { gate.reached.await() }
                reset(user, resetPassword)
                val victim = signIn(user, resetPassword).shouldNotBeNull()

                gate.release.complete(Unit)
                val answer = change.await()

                expectTheResetWon(user, attacker, victim)

                withClue("the late change is refused with a clear message") {
                    answer.status shouldBe HttpStatusCode.BadRequest
                    answer.messages.map { it.type to it.text } shouldBe listOf(
                        Message.Type.info to "Password changed meanwhile, try again",
                        Message.Type.error to "password_changed_meanwhile",
                    )
                }
                withClue("the victim's session row is still stored") {
                    val claims = claimsOf(victim)
                    records.adapter.findByTokenHash(realm, AuthRecord.Session.identifier, TokenHash.of(claims.sessionId))
                        .shouldNotBeNull()
                }
            }
        }
    }
}
