package io.peekandpoke.funktor

import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.setBody
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.client.statement.bodyAsText
import io.ktor.server.routing.host
import io.ktor.server.routing.routing
import io.peekandpoke.funktor.core.installKontainer
import io.peekandpoke.funktor.rest.ApiStatusPages.installApiStatusPages
import io.peekandpoke.funktor.rest.auth.currentUserProvider
import io.peekandpoke.funktor.rest.handle
import io.peekandpoke.funktor.core.AppKontainers
import io.peekandpoke.funktor.core.broker.typedRouteRenderer
import io.peekandpoke.funktor.core.funktorApp
import io.peekandpoke.funktor.rest.ApiFeature
import io.peekandpoke.funktor.rest.ApiRoute
import io.peekandpoke.funktor.rest.ApiRoutes
import io.peekandpoke.funktor.testing.AppSpec
import io.peekandpoke.ultra.remote.ApiResponse
import io.peekandpoke.ultra.security.csrf.CsrfProtection
import io.peekandpoke.ultra.security.csrf.StatelessCsrfProtection
import io.peekandpoke.ultra.security.user.UserProvider
import io.peekandpoke.ultra.security.user.UserRecord

//  Routes that echo what the server received  ///////////////////////////////////////////////////////////////

data class RouteEncodingEchoParams(val name: String, val q: String = "")

data class RouteEncodingCsrfParams(val name: String)

class RouteEncodingE2eApi : ApiRoutes("route-encoding-e2e", authFloor = { public() }) {
    /** Answers the path value and the query value as the server received them. */
    val echo = route {
        get<RouteEncodingEchoParams, ApiResponse<List<String>>>("/e2e/route-encoding/echo/{name}").handle {
            ApiResponse.ok(listOf(it.name, it.q))
        }
    }

    /** Carries a csrf token in the path. */
    val csrf = route {
        get<RouteEncodingCsrfParams, ApiResponse<String>>("/e2e/route-encoding/csrf/{csrf}/{name}").handle {
            ApiResponse.ok(it.name)
        }
    }

    /** A `{csrf}` route without params: [ApiRoute.Plain]. */
    val plainCsrf = route {
        post<ApiResponse<String>>("/e2e/route-encoding/plain-csrf/{csrf}").handle {
            ApiResponse.ok("plain")
        }
    }

    /** A `{csrf}` route with a body and without params: [ApiRoute.WithBody]. */
    val bodyCsrf = route {
        post<String, ApiResponse<String>>("/e2e/route-encoding/body-csrf/{csrf}").handle { body ->
            ApiResponse.ok(body)
        }
    }

    /** A route without params and without `{csrf}`. */
    val plain = route {
        get<ApiResponse<String>>("/e2e/route-encoding/plain").handle {
            ApiResponse.ok("plain")
        }
    }

    /** [plainCsrf] with its type, which [route] does not keep. */
    val plainCsrfTyped get() = plainCsrf as ApiRoute.Plain<*>

    /** [bodyCsrf] with its type, which [route] does not keep. */
    val bodyCsrfTyped get() = bodyCsrf as ApiRoute.WithBody<*, *>

    /** [echo] with its params type, which [route] does not keep. */
    @Suppress("UNCHECKED_CAST")
    val echoTyped get() = echo as ApiRoute.WithParams<RouteEncodingEchoParams, ApiResponse<List<String>>>

    /** [csrf] with its params type, which [route] does not keep. */
    @Suppress("UNCHECKED_CAST")
    val csrfTyped get() = csrf as ApiRoute.WithParams<RouteEncodingCsrfParams, ApiResponse<String>>
}

class RouteEncodingE2eFeature : ApiFeature {
    val api = RouteEncodingE2eApi()
    override val name = "route-encoding-e2e"
    override val description = "ULTRA-00165: route values are encoded once and decoded once"
    override fun getRouteGroups() = listOf(api)
}

/**
 * Real tokens, with characters a path cannot carry raw appended.
 *
 * [StatelessCsrfProtection] tokens are base64 of ASCII text and so never hold '/' or '+'; another
 * [CsrfProtection] may.
 */
class PathHostileCsrfProtection(userProvider: UserProvider) : CsrfProtection {
    private val inner = StatelessCsrfProtection(
        csrfSecret = "route-encoding-e2e-secret",
        csrfTtlMillis = 300_000L,
        userProvider = userProvider,
    )

    override fun createToken(salt: String): String = inner.createToken(salt) + SUFFIX

    override fun validateToken(salt: String, token: String): Boolean =
        token.endsWith(SUFFIX) && inner.validateToken(salt, token.removeSuffix(SUFFIX))

    companion object {
        const val SUFFIX = "/+ %?#%41"
    }
}

/** Mounted through the inline `handle(ApiRoute.Plain, body)`, which no [ApiFeature] reaches. */
private val inlineCsrfProbe = ApiRoutes.RouteBuilder().get<String>("/e2e/route-encoding/inline-csrf/{csrf}")

/** The host [inlineCsrfProbe] answers on. */
private const val PROBE_HOST = "probe.funktor.local"

private val routeEncodingTestApp = funktorApp<FunktorAllTestConfig>(
    kontainers = { config ->
        AppKontainers(
            createBlueprint(config).extend {
                singleton(RouteEncodingE2eFeature::class)
                dynamic(CsrfProtection::class) { userProvider: UserProvider -> PathHostileCsrfProtection(userProvider) }
            }
        )
    },
)

/**
 * ULTRA-00165: `TypedRouteRenderer` encodes a value once, the server decodes it once, and the `{csrf}` placeholder
 * survives characters a path cannot carry raw.
 */
class RouteEncodingE2eSpec : AppSpec<FunktorAllTestConfig>(routeEncodingTestApp) {

    private val feature by service(RouteEncodingE2eFeature::class)

    /**
     * Renders as a request of the anonymous test caller would: a csrf token is bound to the caller's user and ip.
     */
    private val callerRenderer by lazy {
        kontainer.clone {
            with<UserProvider> { UserProvider.static(record = UserRecord.Anonymous(clientIp = "localhost")) }
        }.typedRouteRenderer
    }

    /** Mounts [inlineCsrfProbe] on [PROBE_HOST] of the running app, the way the test server mounts the API. */
    private val probeMounted by lazy {
        val app = testBed.value.app

        engine.application.routing {
            host(PROBE_HOST) {
                installKontainer { call -> app.kontainers.create { with { call.currentUserProvider() } } }
                installApiStatusPages()
                handle(inlineCsrfProbe) { "inline" }
            }
        }
    }

    private val reserved = listOf(
        "2026-07-30T10:15:30Z",
        "a+b c",
        "100%",
        "%3A",
        "x/y?z&w=v#f",
        "ü€",
    )

    init {
        "A rendered query value is encoded exactly once" {
            val url = kontainer.typedRouteRenderer.render(
                feature.api.echoTyped.route(RouteEncodingEchoParams(name = "n", q = "2026-07-30T10:15:30Z"))
            )

            url shouldBe "/e2e/route-encoding/echo/n?q=2026-07-30T10%3A15%3A30Z"
            Url(url).parameters["q"] shouldBe "2026-07-30T10:15:30Z"
        }

        "Rendered path and query values with reserved characters arrive unchanged" {
            apiApp {
                anonymous {
                    reserved.forEach { value ->
                        val url = kontainer.typedRouteRenderer.render(
                            feature.api.echoTyped.route(RouteEncodingEchoParams(name = value, q = value))
                        )

                        request(HttpMethod.Get, url) {
                            withClue(value) {
                                status shouldBe HttpStatusCode.OK
                                apiResponse<List<String>>().data shouldBe listOf(value, value)
                            }
                        }
                    }
                }
            }
        }

        "A query value encoded once by a plain client arrives unchanged" {
            apiApp {
                anonymous {
                    reserved.forEach { value ->
                        request(HttpMethod.Get, "/e2e/route-encoding/echo/n", setup = { parameter("q", value) }) {
                            withClue(value) {
                                status shouldBe HttpStatusCode.OK
                                apiResponse<List<String>>().data shouldBe listOf("n", value)
                            }
                        }
                    }
                }
            }
        }

        "A raw '+' in a path segment arrives as '+'" {
            apiApp {
                anonymous {
                    request(HttpMethod.Get, "/e2e/route-encoding/echo/a+b") {
                        status shouldBe HttpStatusCode.OK
                        apiResponse<List<String>>().data shouldBe listOf("a+b", "")
                    }
                }
            }
        }

        "A csrf route whose value holds reserved characters is accepted with its valid token" {
            apiApp {
                anonymous {
                    val name = "a+b c%/"
                    val url = callerRenderer.render(feature.api.csrfTyped.route(RouteEncodingCsrfParams(name = name)))

                    request(HttpMethod.Get, url) {
                        status shouldBe HttpStatusCode.OK
                        apiResponse<String>().data shouldBe name
                    }
                }
            }
        }

        "A csrf route without params checks its token: invalid 404, valid 200" {
            val valid = callerRenderer.render(feature.api.plainCsrfTyped.route())

            apiApp {
                anonymous {
                    request(HttpMethod.Post, "/e2e/route-encoding/plain-csrf/AAAA") {
                        status shouldBe HttpStatusCode.NotFound
                    }
                    request(HttpMethod.Post, valid) {
                        status shouldBe HttpStatusCode.OK
                        apiResponse<String>().data shouldBe "plain"
                    }
                }
            }
        }

        "A route mounted through the inline handle(ApiRoute.Plain) checks its token: invalid 404, valid 200" {
            probeMounted
            val valid = callerRenderer.render(inlineCsrfProbe.route())

            testApp(PROBE_HOST).anonymous {
                request(HttpMethod.Get, "/e2e/route-encoding/inline-csrf/AAAA") {
                    status shouldBe HttpStatusCode.NotFound
                }
                request(HttpMethod.Get, valid) {
                    status shouldBe HttpStatusCode.OK
                    bodyAsText() shouldBe "inline"
                }
            }
        }

        "A csrf QUERY parameter is not taken for a token" {
            val valid = callerRenderer.render(feature.api.csrfTyped.route(RouteEncodingCsrfParams(name = "abc")))

            apiApp {
                anonymous {
                    // no {csrf} in the pattern: nothing to check
                    request(HttpMethod.Get, "/e2e/route-encoding/plain?csrf=x") {
                        status shouldBe HttpStatusCode.OK
                    }
                    request(HttpMethod.Get, "/e2e/route-encoding/echo/n?csrf=x") {
                        status shouldBe HttpStatusCode.OK
                    }
                    // a valid token in the path decides, a bogus one in the query does not
                    request(HttpMethod.Get, "$valid?csrf=bogus") {
                        status shouldBe HttpStatusCode.OK
                    }
                    // and a valid one in the query does not rescue a bogus one in the path
                    val token = valid.removePrefix("/e2e/route-encoding/csrf/").removeSuffix("/abc")
                    request(HttpMethod.Get, "/e2e/route-encoding/csrf/AAAA/abc?csrf=$token") {
                        status shouldBe HttpStatusCode.NotFound
                    }
                }
            }
        }

        "A csrf route with a body and without params checks its token: invalid 404, valid 200" {
            val valid = callerRenderer.render(feature.api.bodyCsrfTyped.route())
            val json: HttpRequestBuilder.() -> Unit = {
                setBody("\"b\"")
                header(HttpHeaders.ContentType, "application/json")
            }

            apiApp {
                anonymous {
                    request(HttpMethod.Post, "/e2e/route-encoding/body-csrf/AAAA", setup = json) {
                        status shouldBe HttpStatusCode.NotFound
                    }
                    request(HttpMethod.Post, valid, setup = json) {
                        status shouldBe HttpStatusCode.OK
                    }
                }
            }
        }

        "A rendered csrf token in the path is accepted, whatever characters it holds" {
            apiApp {
                anonymous {
                    repeat(3) { idx ->
                        val name = "name-$idx"
                        val url = callerRenderer.render(
                            feature.api.csrfTyped.route(RouteEncodingCsrfParams(name = name))
                        )

                        request(HttpMethod.Get, url) {
                            status shouldBe HttpStatusCode.OK
                            apiResponse<String>().data shouldBe name
                        }
                    }
                }
            }
        }

        "An invalid csrf token answers 404" {
            val valid = callerRenderer.render(
                feature.api.csrfTyped.route(RouteEncodingCsrfParams(name = "abc"))
            )

            apiApp {
                anonymous {
                    // not a token at all
                    request(HttpMethod.Get, "/e2e/route-encoding/csrf/AAAA/abc") {
                        status shouldBe HttpStatusCode.NotFound
                    }
                    // a valid token, but for other params
                    request(HttpMethod.Get, valid.removeSuffix("/abc") + "/abd") {
                        status shouldBe HttpStatusCode.NotFound
                    }
                    // the valid token itself
                    request(HttpMethod.Get, valid) {
                        status shouldBe HttpStatusCode.OK
                    }
                }
            }
        }
    }
}
