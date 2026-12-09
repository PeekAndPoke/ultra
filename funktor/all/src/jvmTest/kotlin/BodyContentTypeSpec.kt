package io.peekandpoke.funktor

import io.kotest.matchers.shouldBe
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.request.header
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.utils.EmptyContent
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.withCharset
import io.peekandpoke.funktor.auth.api.AuthApiFeature
import io.peekandpoke.funktor.auth.model.AuthSignInRequest
import io.peekandpoke.funktor.auth.provider.EmailAndPasswordAuth
import io.peekandpoke.ultra.model.EmptyObject
import io.peekandpoke.ultra.remote.ApiClient
import io.peekandpoke.ultra.remote.ApiClient.Config
import io.peekandpoke.ultra.remote.ApiEndpoint
import io.peekandpoke.ultra.remote.ApiResponse
import io.peekandpoke.ultra.remote.api
import io.peekandpoke.ultra.remote.call
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/** The Content-Type the client really sent: a header line, or the one its body content carries. */
private fun HttpResponse.sentContentType(): String? =
    call.request.headers[HttpHeaders.ContentType] ?: call.request.content.contentType?.toString()

/**
 * A body-bearing route must declare `application/json`; since ULTRA-00299 every request but GET, HEAD and OPTIONS
 * must, with a body or without.
 *
 * ### Why this is a CSRF test, not a tidiness test
 *
 * A POST with `text/plain`, `application/x-www-form-urlencoded` or `multipart` is a **simple request**:
 * the browser sends it cross-origin with no CORS preflight, and CORS then only governs whether the
 * *response* is readable. The side effect has already happened. A JSON API is normally immune by
 * accident, because `application/json` always preflights — this one was not, because the body was read
 * as bytes and parsed as JSON whatever the header said.
 *
 * Found while designing (and then dropping) the cookie transport; it is a live hole independent of that.
 * See ULTRA-00185 (rest content type enforcement).
 *
 * **Both directions are asserted deliberately.** A test that only shows JSON still works would pass with
 * the gate deleted.
 */
class BodyContentTypeSpec : FunktorApiSpec() {

    private val api by service(AuthApiFeature::class)

    private val realmParam = AuthApiFeature.RealmParam(realm = TestUserRealm.REALM)

    private val body = AuthSignInRequest.EmailAndPassword(
        provider = EmailAndPasswordAuth.ID,
        email = "content-type@test.com",
        password = "password",
    )

    private val probe by service(ContentTypeProbeFeature::class)

    /** Sends [method] to [url] with no body; [contentType] null sends no Content-Type at all (asserted). */
    private suspend fun bare(
        method: HttpMethod,
        url: String,
        contentType: ContentType?,
        expected: HttpStatusCode,
    ) {
        apiApp {
            anonymous {
                request(method, url, setup = {
                    // The harness declares JSON and sends {} on unsafe methods; take both away again
                    headers.remove(HttpHeaders.ContentType)
                    setBody(EmptyContent)
                    contentType?.let { contentType(it) }
                }) {
                    sentContentType() shouldBe contentType?.toString()
                    status shouldBe expected
                }
            }
        }
    }

    /** The real Kotlin client, `ApiClient` over `RemoteRequestImpl`, pointed at the test app. */
    private class ProbeClient(config: Config) : ApiClient(config) {
        /** A bodiless POST to the plain route, the way `ApiClient` sends one: `{}` as application/json. */
        fun postPlain(): Flow<ApiResponse<String>> = ApiEndpoint.Post(ContentTypeProbeApi.PLAIN_URI)
            .invoke(body = null) { decodeFromString(String.serializer().api(), it) }
    }

    private val kotlinClient by lazy {
        ProbeClient(
            Config(
                baseUrl = "http://localhost",
                codec = Json { ignoreUnknownKeys = true },
                // The test engine answers on localhost; the API is mounted on the `api.*` host
                client = testApp(host = "api.funktor.local").client.config {
                    defaultRequest { header(HttpHeaders.Host, "api.funktor.local") }
                },
            )
        )
    }

    init {

        // ULTRA-00299: the gate is on the METHOD, not on the handler that reads a body
        "Every method but GET, HEAD and OPTIONS needs Content-Type application/json, body or no body" - {

            val plain = ContentTypeProbeApi.PLAIN_URI
            val thing = "/_/e2e/content-type/things/t-1"
            val put = ContentTypeProbeApi.PutThing.uri

            "A bodiless POST without Content-Type is refused with 415" {
                bare(HttpMethod.Post, plain, contentType = null, expected = HttpStatusCode.UnsupportedMediaType)
            }

            "A bodiless POST declaring text/plain is refused with 415" {
                bare(HttpMethod.Post, plain, ContentType.Text.Plain, HttpStatusCode.UnsupportedMediaType)
            }

            "A bodiless POST declaring application/json passes" {
                bare(HttpMethod.Post, plain, ContentType.Application.Json, HttpStatusCode.OK)
            }

            "A bodiless DELETE without Content-Type is refused with 415" {
                bare(HttpMethod.Delete, thing, contentType = null, expected = HttpStatusCode.UnsupportedMediaType)
            }

            "A bodiless DELETE declaring application/json passes" {
                bare(HttpMethod.Delete, thing, ContentType.Application.Json, HttpStatusCode.OK)
            }

            "A bodiless PUT without Content-Type is refused with 415, before the body would be read" {
                bare(HttpMethod.Put, put, contentType = null, expected = HttpStatusCode.UnsupportedMediaType)
            }

            "A PUT with a text/plain body is refused with 415" {
                apiApp {
                    anonymous {
                        request(HttpMethod.Put, put, setup = {
                            contentType(ContentType.Text.Plain)
                            setBody("""{"name":"x"}""")
                        }) {
                            sentContentType()?.substringBefore(";") shouldBe "text/plain"
                            status shouldBe HttpStatusCode.UnsupportedMediaType
                        }
                    }
                }
            }

            "A PUT declaring application/json passes" {
                apiApp {
                    anonymous {
                        request(HttpMethod.Put, put, setup = {
                            contentType(ContentType.Application.Json)
                            setBody("""{"name":"x"}""")
                        }) {
                            status shouldBe HttpStatusCode.OK
                        }
                    }
                }
            }

            "A GET without Content-Type is not affected" {
                bare(HttpMethod.Get, plain, contentType = null, expected = HttpStatusCode.OK)
            }

            // The gate runs after the phase-1 auth rules: an unauthorized caller learns nothing about media types
            "An anonymous text/plain POST to an auth-floored route is 401, not 415" {
                bare(
                    HttpMethod.Post,
                    ContentTypeProbeApi.AUTHED_URI,
                    ContentType.Text.Plain,
                    HttpStatusCode.Unauthorized,
                )
            }

            "A route mounted through the inline handle(route) { } overload is gated too" {
                bare(HttpMethod.Post, ContentTypeProbeApi.INLINE_URI, null, HttpStatusCode.UnsupportedMediaType)
                bare(HttpMethod.Post, ContentTypeProbeApi.INLINE_URI, ContentType.Application.Json, HttpStatusCode.OK)
            }

            "The test harness sends the header on a bodiless POST and DELETE" {
                apiApp {
                    anonymous {
                        request(probe.probe.plainPost) { status shouldBe HttpStatusCode.OK }

                        // The raw request(method, url) as well
                        request(HttpMethod.Post, ContentTypeProbeApi.PLAIN_URI) {
                            sentContentType() shouldBe ContentType.Application.Json.toString()
                            status shouldBe HttpStatusCode.OK
                        }

                        request(probe.probe.deleteThing, ContentTypeProbeId(id = "t-2")) {
                            status shouldBe HttpStatusCode.OK
                        }
                    }
                }
            }

            "The real Kotlin client passes on a bodiless DELETE and an EmptyObject POST" {
                val deleted = kotlinClient.call(ContentTypeProbeApi.DeleteThing("id" to "t-3")).first()

                deleted.status.value shouldBe 200
                deleted.data shouldBe "deleted t-3"

                val posted = kotlinClient.call(ContentTypeProbeApi.PostEmpty(body = EmptyObject.default)).first()

                posted.status.value shouldBe 200
                posted.data shouldBe "posted empty"
            }

            "The real Kotlin client passes on a bodiless POST to a plain route" {
                val posted = kotlinClient.postPlain().first()

                posted.status.value shouldBe 200
                posted.data shouldBe "posted"
            }
        }

        api.authLogin.signIn { route ->

            "A body declaring text/plain is refused with 415 — this is the simple-request shape" {
                apiApp {
                    anonymous {
                        route(realmParam, body = body, setup = { contentType(ContentType.Text.Plain) }) {
                            status shouldBe HttpStatusCode.UnsupportedMediaType
                        }
                    }
                }
            }

            "An ABSENT Content-Type (and no body) is refused, not waved through" {
                apiApp {
                    anonymous {
                        route(
                            realmParam,
                            body = body,
                            // A String body without a header would go out as text/plain; send none at all
                            setup = {
                                headers.remove(HttpHeaders.ContentType)
                                setBody(EmptyContent)
                            },
                        ) {
                            sentContentType() shouldBe null
                            status shouldBe HttpStatusCode.UnsupportedMediaType
                        }
                    }
                }
            }

            "A wildcard */* is refused — this is why the match is explicit, not ContentType.match" {
                apiApp {
                    anonymous {
                        route(realmParam, body = body, setup = { contentType(ContentType.Any) }) {
                            status shouldBe HttpStatusCode.UnsupportedMediaType
                        }
                    }
                }
            }

            "A body declaring form-urlencoded is refused too — the other simple-request shape" {
                apiApp {
                    anonymous {
                        route(
                            realmParam,
                            body = body,
                            setup = { contentType(ContentType.Application.FormUrlEncoded) },
                        ) {
                            status shouldBe HttpStatusCode.UnsupportedMediaType
                        }
                    }
                }
            }

            "A body declaring application/json is accepted — the gate must not reject real clients" {
                apiApp {
                    anonymous {
                        route(realmParam, body = body) {
                            // Whatever the credentials do, it must NOT be a media-type rejection.
                            status shouldBe HttpStatusCode.Forbidden
                        }
                    }
                }
            }

            "application/json with a charset parameter is still accepted" {
                apiApp {
                    anonymous {
                        route(
                            realmParam,
                            body = body,
                            setup = { contentType(ContentType.Application.Json.withCharset(Charsets.UTF_8)) },
                        ) {
                            status shouldBe HttpStatusCode.Forbidden
                        }
                    }
                }
            }
        }
    }
}
