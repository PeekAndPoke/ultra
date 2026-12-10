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
import io.peekandpoke.ultra.model.Message
import io.peekandpoke.ultra.security.user.EmailAddress
import io.peekandpoke.ultra.security.user.UserId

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

    /** An active account at [email], with [password]: signed up and activated through the link. */
    private suspend fun activeAccount(email: String): String {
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
