package io.peekandpoke.funktor.auth

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.peekandpoke.funktor.auth.api.AuthApiClient
import io.peekandpoke.funktor.auth.model.AuthRealmModel
import io.peekandpoke.funktor.auth.model.AuthSignInRequest
import io.peekandpoke.funktor.auth.model.AuthSignInResponse
import io.peekandpoke.funktor.auth.model.PasswordPolicy
import io.peekandpoke.funktor.auth.model.RealmId
import io.peekandpoke.funktor.auth.pages.AuthFrontend
import io.peekandpoke.funktor.auth.pages.AuthFrontendConfig
import io.peekandpoke.kraft.routing.Static
import io.peekandpoke.ultra.remote.ApiClient
import io.peekandpoke.ultra.remote.ApiResponse
import io.peekandpoke.ultra.remote.api
import io.peekandpoke.ultra.security.user.UserId
import io.peekandpoke.ultra.security.user.UserPermissions
import kotlinx.browser.localStorage
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * The Kraft answer to a refused session (ULTRA-00136), in a real browser against a fake server (a ktor MockEngine):
 * `session_stale` refreshes once and sends the request again, `session_ended` signs out.
 */
class AuthSessionPluginSpec : StringSpec({

    val codec = Json { ignoreUnknownKeys = true }

    val realmModel = AuthRealmModel(id = RealmId("test"), providers = emptyList(), passwordPolicy = PasswordPolicy.default)

    fun success(token: String, user: String? = "users/u1") = AuthSignInResponse.Success(
        session = AuthSignInResponse.Session.Bearer(token),
        permissions = UserPermissions(),
        userId = user?.let { UserId(it) },
        realm = realmModel,
        user = JsonObject(emptyMap()),
    )

    fun refused(code: String) = """
        {"status":{"value":401,"description":"Unauthorized"},"data":null,
         "messages":[{"type":"error","text":"$code"},{"type":"error","text":"Access is not authorized."}]}
    """.trimIndent()

    /**
     * Protected `/thing`: a [live] token gets 200, a [stale] one a stale 401, any other an ended 401. Sign-in hands
     * out [signInToken], refresh [refreshTo] (or a 403 when null).
     */
    class Server(
        val live: MutableSet<String>,
        val stale: MutableSet<String>,
        var signInToken: String,
        var refreshTo: String?,
        val refreshDelayMs: Long = 0,
    ) {
        var signInUser: String? = "users/u1"

        /** Runs when the refresh request arrives, before it is answered. */
        var onRefresh: suspend () -> Unit = {}
        /** Runs when a protected request arrives, before it is answered: lets a spec change the session meanwhile. */
        var onThing: suspend (token: String) -> Unit = {}
        val thingTokens = mutableListOf<String>()
        var refreshes = 0
    }

    fun clientOf(server: Server, auth: () -> AuthState<JsonObject>) = HttpClient(
        MockEngine { request ->
            val token = request.headers[HttpHeaders.Authorization]?.removePrefix("Bearer ").orEmpty()
            val json = headersOf(HttpHeaders.ContentType, "application/json")

            when (request.url.encodedPath) {
                "/auth/test/signin" -> respond(
                    codec.encodeToString(AuthSignInResponse.serializer().api(), ApiResponse.ok(success(server.signInToken, server.signInUser))),
                    HttpStatusCode.OK, json,
                )

                "/auth/test/refresh-token" -> {
                    server.refreshes++
                    server.onRefresh()
                    delay(server.refreshDelayMs)
                    when (val to = server.refreshTo) {
                        null -> respond(
                            codec.encodeToString(AuthSignInResponse.serializer().api(), ApiResponse.forbidden()),
                            HttpStatusCode.Forbidden, json,
                        )

                        else -> respond(
                            codec.encodeToString(AuthSignInResponse.serializer().api(), ApiResponse.ok(success(to))),
                            HttpStatusCode.OK, json,
                        )
                    }
                }

                else -> {
                    server.thingTokens += token
                    server.onThing(token)
                    when (token) {
                        in server.live -> respond("\"hello $token\"", HttpStatusCode.OK, json)
                        in server.stale -> respond(refused("session_stale"), HttpStatusCode.Unauthorized, json)
                        else -> respond(refused("session_ended"), HttpStatusCode.Unauthorized, json)
                    }
                }
            }
        }
    ) {
        install(FunktorAuthSession) { authState = auth }
    }

    class Setup(val state: AuthState<JsonObject>, val client: HttpClient, var ended: Int = 0)

    /** The custom expiry handler of [setupWith]: counts, and signs out only when [logoutOnEnd]. */
    var logoutOnEnd = true

    suspend fun setup(server: Server): Setup {
        localStorage.removeItem("auth")
        logoutOnEnd = true

        lateinit var setup: Setup
        lateinit var state: AuthState<JsonObject>
        val client = clientOf(server) { state }

        state = AuthState(
            userSerializer = JsonObject.serializer(),
            frontend = AuthFrontend.default(config = AuthFrontendConfig(redirectAfterLogin = Static("/")())),
            api = AuthApiClient(
                realm = RealmId("test"),
                config = ApiClient.Config(baseUrl = "http://auth.test", codec = codec, client = client),
            ),
            router = { error("this spec does not navigate") },
            sessionConfig = AuthSessionConfig(
                enabled = false,
                onSessionExpired = { setup.ended++; if (logoutOnEnd) setup.state.logout() },
            ),
        )
        setup = Setup(state, client)

        state.login(AuthSignInRequest.EmailAndPassword(provider = "p", email = "a@b.c", password = "x"))

        return setup
    }

    suspend fun Setup.getThing() = client.get("http://auth.test/thing") {
        state().bearerToken?.let { header(HttpHeaders.Authorization, "Bearer $it") }
    }

    "stale: refreshes once and sends the request again with the new token" {
        val server = Server(live = mutableSetOf("new"), stale = mutableSetOf("old"), signInToken = "old", refreshTo = "new")
        val s = setup(server)

        val response = s.getThing()

        response.status shouldBe HttpStatusCode.OK
        response.bodyAsText() shouldBe "\"hello new\""
        server.refreshes shouldBe 1
        server.thingTokens shouldBe listOf("old", "new")
        s.state().bearerToken shouldBe "new"
        s.ended shouldBe 0
    }

    "stale: concurrent stale answers share one refresh" {
        val server = Server(
            live = mutableSetOf("new"), stale = mutableSetOf("old"), signInToken = "old", refreshTo = "new",
            refreshDelayMs = 50,
        )
        val s = setup(server)

        val all = coroutineScope { (1..3).map { async { s.getThing() } }.awaitAll() }

        all.map { it.status } shouldBe List(3) { HttpStatusCode.OK }
        server.refreshes shouldBe 1
    }

    "stale twice: the second answer is handed back, no loop" {
        val server = Server(live = mutableSetOf(), stale = mutableSetOf("old", "new"), signInToken = "old", refreshTo = "new")
        val s = setup(server)

        s.getThing().status shouldBe HttpStatusCode.Unauthorized
        server.refreshes shouldBe 1
        server.thingTokens shouldBe listOf("old", "new")
    }

    "stale, and the refresh is refused: the session ends" {
        val server = Server(live = mutableSetOf(), stale = mutableSetOf("old"), signInToken = "old", refreshTo = null)
        val s = setup(server)

        s.getThing().status shouldBe HttpStatusCode.Unauthorized
        s.ended shouldBe 1
        s.state().isLoggedIn shouldBe false
    }

    "ended: signs out" {
        val server = Server(live = mutableSetOf(), stale = mutableSetOf(), signInToken = "gone", refreshTo = "new")
        val s = setup(server)

        s.state().isLoggedIn shouldBe true

        s.getThing().status shouldBe HttpStatusCode.Unauthorized

        s.ended shouldBe 1
        s.state().isLoggedIn shouldBe false
        server.refreshes shouldBe 0
    }

    "a late stale answer (the session moved on meanwhile) is resent with the current token, without a refresh" {
        val server = Server(live = mutableSetOf("new"), stale = mutableSetOf("old"), signInToken = "old", refreshTo = "x")
        val s = setup(server)

        server.onThing = { token ->
            if (token == "old") {
                server.signInToken = "new"
                s.state.login(AuthSignInRequest.EmailAndPassword(provider = "p", email = "a@b.c", password = "x"))
            }
        }

        val response = s.getThing()

        response.status shouldBe HttpStatusCode.OK
        server.refreshes shouldBe 0
        server.thingTokens shouldBe listOf("old", "new")
    }

    "a late stale answer to ANOTHER user's request is not resent with this user's token" {
        val server = Server(live = mutableSetOf("bob"), stale = mutableSetOf("alice"), signInToken = "alice", refreshTo = "x")
        val s = setup(server)

        server.onThing = { token ->
            if (token == "alice") {
                server.signInToken = "bob"
                server.signInUser = "users/bob"
                s.state.login(AuthSignInRequest.EmailAndPassword(provider = "p", email = "b@b.c", password = "x"))
            }
        }

        s.getThing().status shouldBe HttpStatusCode.Unauthorized
        server.thingTokens shouldBe listOf("alice")
        server.refreshes shouldBe 0
    }

    "a custom expiry handler that keeps the session is called once per session, not once per answer" {
        val server = Server(live = mutableSetOf(), stale = mutableSetOf(), signInToken = "gone", refreshTo = null)
        val s = setup(server)
        logoutOnEnd = false

        coroutineScope { (1..3).map { async { s.getThing() } }.awaitAll() }

        s.ended shouldBe 1
    }

    "two sessions without a user id are not the same user: no resend across them" {
        val server = Server(live = mutableSetOf("two"), stale = mutableSetOf("one"), signInToken = "one", refreshTo = "x")
        server.signInUser = null
        val s = setup(server)

        server.onThing = { token ->
            if (token == "one") {
                server.signInToken = "two"
                s.state.login(AuthSignInRequest.EmailAndPassword(provider = "p", email = "b@b.c", password = "x"))
            }
        }

        s.getThing().status shouldBe HttpStatusCode.Unauthorized
        server.thingTokens shouldBe listOf("one")
    }

    "a stale answer whose refresh lost to another refresh is resent with the token that won" {
        val server = Server(
            live = mutableSetOf("winner"), stale = mutableSetOf("old"), signInToken = "old", refreshTo = "loser",
        )
        val s = setup(server)

        // While the stale answer's refresh is on the wire, the session is refreshed another way
        server.onRefresh = {
            server.onRefresh = {}
            server.signInToken = "winner"
            s.state.login(AuthSignInRequest.EmailAndPassword(provider = "p", email = "a@b.c", password = "x"))
        }

        s.getThing().status shouldBe HttpStatusCode.OK
        server.thingTokens shouldBe listOf("old", "winner")
    }

    "a scheduled refresh that comes back after the session changed is dropped" {
        val server = Server(live = mutableSetOf(), stale = mutableSetOf(), signInToken = "old", refreshTo = "late")
        val s = setup(server)

        server.onRefresh = {
            server.onRefresh = {}
            server.signInToken = "fresh"
            s.state.login(AuthSignInRequest.EmailAndPassword(provider = "p", email = "a@b.c", password = "x"))
        }

        s.state.refreshScheduled()

        s.state().bearerToken shouldBe "fresh"
    }

    "a request with another token is left alone" {
        val server = Server(live = mutableSetOf(), stale = mutableSetOf(), signInToken = "mine", refreshTo = "new")
        val s = setup(server)

        s.client.get("http://auth.test/thing") { header(HttpHeaders.Authorization, "Bearer someone-else") }

        s.ended shouldBe 0
        s.state().isLoggedIn shouldBe true
        server.refreshes shouldBe 0
    }

    "the body stays readable for the caller after the plugin read it" {
        val server = Server(live = mutableSetOf(), stale = mutableSetOf(), signInToken = "gone", refreshTo = null)
        val s = setup(server)

        sessionRefusalOf(s.getThing().bodyAsText()) shouldBe "session_ended"
    }
})
