package io.peekandpoke.funktor

import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.string.shouldStartWith
import io.kotest.matchers.types.shouldBeInstanceOf
import io.ktor.http.HttpStatusCode
import io.peekandpoke.funktor.auth.AuthSystem
import io.peekandpoke.funktor.auth.api.AuthApiFeature
import io.peekandpoke.funktor.auth.api.AuthApiFeature.RealmParam
import io.peekandpoke.funktor.auth.domain.AuthRecord
import io.peekandpoke.funktor.auth.model.AuthActivateAccountRequest
import io.peekandpoke.funktor.auth.model.AuthRecoverAccountRequest
import io.peekandpoke.funktor.auth.model.AuthSetPasswordRequest
import io.peekandpoke.funktor.auth.model.AuthSignInRequest
import io.peekandpoke.funktor.auth.model.AuthSignInResponse
import io.peekandpoke.funktor.auth.model.AuthSignUpRequest
import io.peekandpoke.funktor.auth.model.RealmId
import io.peekandpoke.funktor.auth.model.bearerToken
import io.peekandpoke.funktor.auth.provider.EmailAndPasswordAuth
import io.peekandpoke.funktor.core.App
import io.peekandpoke.funktor.messaging.senders.CapturedEmails
import io.peekandpoke.funktor.messaging.senders.hrefs
import io.peekandpoke.funktor.testing.AppSpec
import io.peekandpoke.ultra.common.decodeUriComponent
import io.peekandpoke.ultra.datetime.Kronos
import io.peekandpoke.ultra.model.Message
import io.peekandpoke.ultra.security.user.EmailAddress
import io.peekandpoke.ultra.security.user.UserId
import io.peekandpoke.ultra.vault.value
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

class AuthEnumerationKarangoE2eSpec : AuthEnumerationE2eSpec(activationHardeningKarangoApp) {
    override val users: HardeningUsers by service(HardeningKaUsersRepo::class)
}

class AuthEnumerationMonkoE2eSpec : AuthEnumerationE2eSpec(activationHardeningMonkoApp) {
    override val users: HardeningUsers by service(HardeningMoUsersRepo::class)
}

/**
 * What the auth API tells a caller about accounts and internals (ULTRA-00051), through the real API on BOTH
 * backends. An active address signs up like a fresh one (its owner gets a notice); a public refusal says one fixed
 * text per flow, never the reason, a realm or a provider name; an authenticated refusal says the code.
 */
abstract class AuthEnumerationE2eSpec(app: App.Definition<FunktorAllTestConfig>) :
    AppSpec<FunktorAllTestConfig>(app) {

    abstract val users: HardeningUsers

    private val api by service(AuthApiFeature::class)
    private val authSystem by service(AuthSystem::class)
    private val emails by service(CapturedEmails::class)
    private val records get() = authSystem.deps.storage.authRecords
    private val kronos get() = kontainer.get(Kronos::class) as Kronos.Mutable
    private val tokenConfig get() = authSystem.getRealm(ActivationHardeningRealm.REALM).tokenConfig

    private val realmParam = RealmParam(realm = ActivationHardeningRealm.REALM)
    private val provider = EmailAndPasswordAuth.ID
    private val password = "Enumeration1234!"
    private val activationLinkPrefix = "https://example.com/auth/$provider/activate/"

    /** In a realm, provider or address: no answer may repeat it. */
    private val marker = "en0-marker-${System.nanoTime()}"

    private var counter = 0

    private fun freshEmail(tag: String) = "$tag-${System.currentTimeMillis()}-${++counter}@enumeration.test"

    /** An answer as a client sees it: status, data, messages. */
    data class Answer(val status: HttpStatusCode, val data: Any?, val messages: List<Pair<Message.Type, String>>)

    private suspend fun signUp(email: String, realm: RealmParam = realmParam): Answer {
        var answer: Answer? = null

        apiApp {
            anonymous {
                val body = AuthSignUpRequest.EmailAndPassword(provider = provider, email = email)

                api.authLogin.signUp(realm, body = body) {
                    val response = apiResponse<Any?>()
                    answer = Answer(status, response.data, response.messages.orEmpty().map { it.type to it.text })
                }
            }
        }

        return answer.shouldNotBeNull()
    }

    private suspend fun signIn(
        email: String,
        password: String,
        realm: RealmParam = realmParam,
        provider: String = this.provider,
    ): Pair<Answer, String?> {
        var answer: Pair<Answer, String?>? = null

        apiApp {
            anonymous {
                api.authLogin.signIn(
                    realm,
                    body = AuthSignInRequest.EmailAndPassword(provider = provider, email = email, password = password),
                ) {
                    val response = apiResponse<Any?>()
                    val token = when (status) {
                        HttpStatusCode.OK ->
                            apiResponseData<AuthSignInResponse>()
                                .shouldBeInstanceOf<AuthSignInResponse.Success>().bearerToken

                        else -> null
                    }
                    answer = Answer(status, null, response.messages.orEmpty().map { it.type to it.text }) to token
                }
            }
        }

        return answer.shouldNotBeNull()
    }

    /**
     * An active account at [email], with [password]: signed up and activated through the link, [ago] in the past.
     *
     * Activation seeds the owner notices with the pending schedule (ULTRA-00051 round 3), so an account activated
     * just now is inside its first delay. Activated more than `pendingAccountLifetime` ago, its first notice starts a
     * new cycle at once, as a fresh address mails at once.
     */
    private suspend fun activeAccount(email: String, ago: Duration = tokenConfig.pendingAccountLifetime + 1.minutes): String {
        kronos.mutate { advanceBy(-ago) }

        try {
            return activeAccountNow(email)
        } finally {
            kronos.set(Kronos.systemUtc)
        }
    }

    private suspend fun activeAccountNow(email: String): String {
        emails.clear()
        signUp(email).status shouldBe HttpStatusCode.OK

        val token = emails.lastTo(email).shouldNotBeNull().hrefs().first()
            .also { it shouldStartWith activationLinkPrefix }
            .removePrefix(activationLinkPrefix)
            .decodeUriComponent()

        apiApp {
            anonymous {
                api.authLogin.activateAccount(
                    realmParam,
                    body = AuthActivateAccountRequest(
                        provider = provider, token = token, password = password, displayName = "Test User",
                    ),
                ) {
                    status shouldBe HttpStatusCode.OK
                }
            }
        }

        return users.byEmail(EmailAddress.of(email)).shouldNotBeNull()._id
    }

    private suspend fun isPending(id: String) = authSystem.deps.storage.authRecords.findLatestRecordBy(
        AuthRecord.PendingActivation, ActivationHardeningRealm.REALM, UserId(id),
    ) != null

    private val signInFailed = listOf(Message.Type.info to "Sign-in failed")

    init {
        "Sign-up with the address of an ACTIVE account" - {
            "answers exactly like a fresh sign-up" {
                val active = freshEmail("active")
                activeAccount(active)

                val fresh = signUp(freshEmail("fresh"))
                val again = signUp(active)

                fresh.status shouldBe HttpStatusCode.OK
                again shouldBe fresh
            }

            "mails its owner one notice, without a link, and leaves the account as it was" {
                val active = freshEmail("active")
                val id = activeAccount(active)
                emails.clear()

                signUp(active).status shouldBe HttpStatusCode.OK

                val mails = emails.capturedTo(active)
                mails shouldHaveSize 1
                mails.single().subject shouldContain "Someone tried to sign up with your address"
                mails.single().hrefs().shouldBeEmpty()

                withClue("still active, the password unchanged") {
                    isPending(id) shouldBe false
                    signIn(active, password).second.shouldNotBeNull()
                }
            }

            "mails one notice within the account's delay, however often, and answers every time alike" {
                // Round 1: anyone may sign an address up, so an unthrottled notice was a mail faucet, and two sign-ups in
                // a row told an active address (two mails) from a pending one (the second within its delay: none).
                val active = freshEmail("active")
                val id = activeAccount(active)
                val fresh = signUp(freshEmail("fresh"))
                emails.clear()

                repeat(3) { signUp(active) shouldBe fresh }

                emails.capturedTo(active) shouldHaveSize 1

                val record = withClue("the slot is stored per owner, as written") {
                    records.findSignUpAttemptNotice(ActivationHardeningRealm.REALM, UserId(id)).shouldNotBeNull()
                        .also { it.value.resends shouldBe it.value.cycleFirst }
                }

                withClue("past the first delay the next notice goes out, and the slot moves on") {
                    try {
                        kronos.mutate { advanceBy(tokenConfig.activationResendDelay(0) + 1.minutes) }

                        signUp(active) shouldBe fresh
                        emails.capturedTo(active) shouldHaveSize 2
                        records.findSignUpAttemptNotice(ActivationHardeningRealm.REALM, UserId(id)).shouldNotBeNull()
                            .value.resends shouldBe record.value.resends + 1
                    } finally {
                        kronos.set(Kronos.systemUtc)
                    }
                }
            }
        }

        "An ACTIVE address and one with NO account mail at the same calls, across the pending-account lifetime" {
            // Round 2: the notice delays grew forever while an expired pending address starts again. The calls climb
            // the delays, then two calls after the lifetime 6 minutes apart: without the restart the active address
            // is still at a long delay and the second call sends nothing.
            val active = freshEmail("active")
            activeAccount(active)
            val none = freshEmail("none")
            val lifetime = tokenConfig.pendingAccountLifetime
            emails.clear()

            // The sixth step, one minute after the fifth, is inside the new cycle's second delay on both sides
            val steps = listOf(
                0.minutes, 6.minutes, 16.minutes, lifetime - 22.minutes + 1.minutes, 6.minutes, 1.minutes,
            )
            val mailed = mutableListOf<Pair<Boolean, Boolean>>()

            try {
                steps.forEach { step ->
                    kronos.mutate { advanceBy(step) }

                    val before = emails.capturedTo(none).size to emails.capturedTo(active).size
                    signUp(none).status shouldBe HttpStatusCode.OK
                    signUp(active).status shouldBe HttpStatusCode.OK

                    mailed += (emails.capturedTo(none).size > before.first) to
                            (emails.capturedTo(active).size > before.second)
                }
            } finally {
                kronos.set(Kronos.systemUtc)
            }

            withClue("per call: (no account mailed, active mailed)") {
                mailed.map { it.second } shouldBe mailed.map { it.first }
                mailed.map { it.first } shouldBe listOf(true, true, true, true, true, false)
            }
        }

        "An address ACTIVATED inside a re-send delay stays silent like a pending one (maintainer, Accept + seed activation)" {
            // Activation seeds the owner notices from the pending marker, so the schedule goes on where it was.
            val activated = freshEmail("activated")
            val pending = freshEmail("pending")
            emails.clear()
            val mailed = mutableListOf<Pair<Boolean, Boolean>>()

            suspend fun probe() {
                val before = emails.capturedTo(pending).size to emails.capturedTo(activated).size
                signUp(pending).status shouldBe HttpStatusCode.OK
                signUp(activated).status shouldBe HttpStatusCode.OK
                mailed += (emails.capturedTo(pending).size > before.first) to
                        (emails.capturedTo(activated).size > before.second)
            }

            try {
                probe() // both sign up: one mail each
                kronos.mutate { advanceBy(6.minutes) }
                probe() // past the first delay: one re-send each

                // Activated through the newest link, inside the second delay (15 minutes)
                kronos.mutate { advanceBy(2.minutes) }
                val token = emails.lastTo(activated).shouldNotBeNull().hrefs().first()
                    .removePrefix(activationLinkPrefix).decodeUriComponent()
                apiApp {
                    anonymous {
                        api.authLogin.activateAccount(
                            realmParam,
                            body = AuthActivateAccountRequest(
                                provider = provider, token = token, password = password, displayName = "Test User",
                            ),
                        ) { status shouldBe HttpStatusCode.OK }
                    }
                }

                kronos.mutate { advanceBy(2.minutes) }
                probe() // inside the delay: silent on both sides
                kronos.mutate { advanceBy(12.minutes) }
                probe() // past it: one mail each, a re-send and a notice
            } finally {
                kronos.set(Kronos.systemUtc)
            }

            withClue("per probe: (pending mailed, activated mailed)") {
                mailed shouldBe listOf(true to true, true to true, false to false, true to true)
            }
        }

        "A burst of sign-ups of one FRESH address answers 200 to every one, and creates one account" {
            // Round 1: the losers of the unique index got 400 while an existing address always gets 200.
            val email = freshEmail("burst")
            emails.clear()

            var answers: List<Answer> = emptyList()

            // Every request passes the existence check before any creates: all but one lose at the unique index
            SignUpGate.arm(parties = 12)

            try {
                apiApp {
                    anonymous {
                        answers = coroutineScope {
                            (1..12).map {
                                async {
                                    var answer: Answer? = null
                                    api.authLogin.signUp(
                                        realmParam,
                                        body = AuthSignUpRequest.EmailAndPassword(provider = provider, email = email),
                                    ) {
                                        val response = apiResponse<Any?>()
                                        val messages = response.messages.orEmpty().map { it.type to it.text }
                                        answer = Answer(status, response.data, messages)
                                    }
                                    answer.shouldNotBeNull()
                                }
                            }.awaitAll()
                        }
                    }
                }
            } finally {
                SignUpGate.disarm()
            }

            answers shouldHaveSize 12

            answers.map { it.status }.toSet() shouldBe setOf(HttpStatusCode.OK)
            answers.toSet() shouldHaveSize 1

            withClue("one account, one mail: the activation link, no stray notice") {
                users.byEmail(EmailAddress.of(email)).shouldNotBeNull()
                val mails = emails.capturedTo(email)
                mails shouldHaveSize 1
                mails.single().hrefs().first() shouldStartWith activationLinkPrefix
            }
        }

        "Public sign-in" - {
            "an unknown address and a wrong password answer alike: one fixed text" {
                val active = freshEmail("active")
                activeAccount(active)

                val unknown = signIn(freshEmail("unknown"), password).first
                val wrong = signIn(active, "Wrong-$password").first

                unknown.status shouldBe HttpStatusCode.Forbidden
                unknown.messages shouldBe signInFailed
                wrong shouldBe unknown
            }

            "names no realm and no provider it could not find" {
                val unknownRealm = RealmParam(realm = RealmId("realm-$marker"))
                val noRealm = signIn(freshEmail("x"), password, realm = unknownRealm).first
                val noProvider = signIn(freshEmail("x"), password, provider = "provider-$marker").first

                listOf(noRealm, noProvider).forEach { answer ->
                    answer.messages shouldBe signInFailed
                    answer.messages.joinToString { it.second } shouldNotContain marker
                }
            }
        }

        "Public password reset names no provider it could not find" {
            var messages: List<Pair<Message.Type, String>>? = null

            apiApp {
                anonymous {
                    api.authLogin.recoverAccountSetPasswordWithToken(
                        realmParam,
                        body = AuthRecoverAccountRequest.SetPasswordWithToken(
                            provider = "provider-$marker", token = "t", password = password,
                        ),
                    ) {
                        status shouldBe HttpStatusCode.BadRequest
                        messages = apiResponse<Any?>().messages.orEmpty().map { it.type to it.text }
                    }
                }
            }

            messages shouldBe listOf(Message.Type.info to "Password reset failed")
        }

        "An authenticated password change that is refused says the code" {
            val active = freshEmail("active")
            val id = activeAccount(active)
            val token = signIn(active, password).second.shouldNotBeNull()
            var messages: List<Pair<Message.Type, String>>? = null

            apiApp {
                authenticate(token) {
                    api.authUser.setPassword(
                        realmParam,
                        body = AuthSetPasswordRequest(
                            provider = provider, userId = UserId(id), currentPassword = "Wrong-$password",
                            newPassword = "New-$password",
                        ),
                    ) {
                        status shouldBe HttpStatusCode.BadRequest
                        messages = apiResponse<Any?>().messages.orEmpty().map { it.type to it.text }
                    }
                }
            }

            messages shouldBe listOf(
                Message.Type.info to "Invalid credentials",
                Message.Type.error to "invalid_credentials",
            )
        }
    }
}
