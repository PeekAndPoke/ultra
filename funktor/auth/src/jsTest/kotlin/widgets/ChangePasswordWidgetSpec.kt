package io.peekandpoke.funktor.auth.widgets

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.peekandpoke.funktor.auth.AuthSessionConfig
import io.peekandpoke.funktor.auth.AuthState
import io.peekandpoke.funktor.auth.api.AuthApiClient
import io.peekandpoke.funktor.auth.model.AuthProviderModel
import io.peekandpoke.funktor.auth.model.AuthRealmModel
import io.peekandpoke.funktor.auth.model.AuthSetPasswordResponse
import io.peekandpoke.funktor.auth.model.AuthSignInRequest
import io.peekandpoke.funktor.auth.model.AuthSignInResponse
import io.peekandpoke.funktor.auth.model.PasswordPolicy
import io.peekandpoke.funktor.auth.model.RealmId
import io.peekandpoke.funktor.auth.pages.AuthFrontend
import io.peekandpoke.funktor.auth.pages.AuthFrontendConfig
import io.peekandpoke.kraft.routing.Static
import io.peekandpoke.kraft.testing.KQuery
import io.peekandpoke.kraft.testing.TestBed
import io.peekandpoke.kraft.testing.click
import io.peekandpoke.kraft.testing.containsText
import io.peekandpoke.kraft.testing.selectCss
import io.peekandpoke.kraft.testing.typeText
import io.peekandpoke.ultra.datetime.MpInstant
import io.peekandpoke.ultra.remote.ApiClient
import io.peekandpoke.ultra.remote.ApiResponse
import io.peekandpoke.ultra.remote.api
import io.peekandpoke.ultra.security.user.UserId
import io.peekandpoke.ultra.security.user.UserPermissions
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.w3c.dom.Element

/**
 * The change-password widget against a fake auth server: a refusal shows what the server said, so a user whose
 * password was changed meanwhile (ULTRA-00378) or who typed the wrong current one knows why.
 */
class ChangePasswordWidgetSpec : StringSpec({

    val codec = Json { ignoreUnknownKeys = true }

    val provider = AuthProviderModel(
        id = "email-password",
        type = AuthProviderModel.TYPE_EMAIL_PASSWORD,
        capabilities = setOf(AuthProviderModel.Capability.SignIn),
        config = JsonObject(emptyMap()),
    )

    val realm = AuthRealmModel(id = RealmId("test"), providers = listOf(provider), passwordPolicy = PasswordPolicy.default)

    val signedIn = AuthSignInResponse.Success(
        session = AuthSignInResponse.Session.Bearer("any.token.here"),
        permissions = UserPermissions(),
        expiresAt = MpInstant.fromEpochSeconds(4_000_000_000L),
        userId = UserId("users/u1"),
        realm = realm,
        user = JsonObject(emptyMap()),
        org = null,
    )

    /** A logged-in state whose server answers the password change with [answer]. */
    suspend fun stateAnswering(answer: ApiResponse<AuthSetPasswordResponse>): AuthState<JsonObject> {
        val client = HttpClient(
            MockEngine { request ->
                val body = when (request.url.encodedPath) {
                    "/auth/test/signin" ->
                        codec.encodeToString(AuthSignInResponse.serializer().api(), ApiResponse.ok(signedIn))

                    "/auth/test/update" ->
                        codec.encodeToString(AuthSetPasswordResponse.serializer().api(), answer)

                    else -> error("unexpected request ${request.url.encodedPath}")
                }

                respond(
                    content = body,
                    status = HttpStatusCode.fromValue(if (request.url.encodedPath == "/auth/test/update") answer.status.value else 200),
                    headers = headersOf(HttpHeaders.ContentType, "application/json"),
                )
            }
        )

        return AuthState(
            userSerializer = JsonObject.serializer(),
            frontend = AuthFrontend.default(config = AuthFrontendConfig(redirectAfterLogin = Static("/")())),
            api = AuthApiClient(
                realm = RealmId("test"),
                config = ApiClient.Config(baseUrl = "http://auth.test", codec = codec, client = client),
            ),
            router = { error("this spec does not navigate") },
            sessionConfig = AuthSessionConfig(enabled = false),
        ).also {
            it.login(AuthSignInRequest.EmailAndPassword(provider = provider.id, email = "a@b.c", password = "x"))
            it().isLoggedIn shouldBe true
        }
    }

    suspend fun KQuery<Element>.awaitText(text: String) {
        repeat(40) {
            if (containsText(text)) return
            delay(50)
        }
        withClue("expected '$text', the widget shows: ${firstOrNull()?.textContent}") { containsText(text) shouldBe true }
    }

    suspend fun KQuery<Element>.submit() {
        val fields = selectCss("input[type=password]")
        fields.nth(0).typeText("Current-password-1!")
        fields.nth(1).typeText("Strong-password-123!")
        delay(50)
        KQuery(selectCss(".button").filter { it.textContent?.contains("Update Password") == true }).click()
    }

    listOf("Password changed meanwhile, try again", "Invalid credentials").forEach { said ->
        "a refused change shows the server's message: $said" {
            val state = stateAnswering(ApiResponse.badRequest<AuthSetPasswordResponse>().withInfo(said))

            TestBed.preact({ ChangePasswordWidget(state = state) }) { root ->
                root.submit()
                root.awaitText(said)

                withClue("the form stays, so the user can try again") {
                    root.selectCss("input[type=password]").size shouldBe 2
                }
            }
        }
    }

    "a change the server accepted says so, with no failure" {
        val state = stateAnswering(ApiResponse.ok(AuthSetPasswordResponse(success = true)))

        TestBed.preact({ ChangePasswordWidget(state = state) }) { root ->
            root.submit()
            root.awaitText("Password updated successfully.")
        }
    }
})
