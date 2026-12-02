package io.peekandpoke.funktor.rest.auth

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.authentication
import io.ktor.server.auth.principal
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import io.peekandpoke.funktor.core.installKontainer
import io.peekandpoke.funktor.rest.FunktorRouteAttributes
import io.peekandpoke.ultra.common.TypedAttributes
import io.peekandpoke.ultra.kontainer.kontainer
import io.peekandpoke.ultra.security.jwt.JwtPayload
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The per-request session check inside [jwtCaller], against a fake check: the verdict is the token text. No
 * database and no real JWT: the custom `validate` turns any token into a caller, which is also the proof that a
 * custom `validate` is covered.
 */
class JwtSessionCheckSpec : StringSpec({

    /** The verdict is the token: "live", "stale", anything else "ended". */
    val fakeCheck = object : JwtSessionCheck {
        override suspend fun check(call: ApplicationCall, payload: JwtPayload): JwtSessionCheck.Verdict =
            when (payload.subject) {
                "live" -> JwtSessionCheck.Verdict.Live
                "stale" -> JwtSessionCheck.Verdict.Stale
                else -> JwtSessionCheck.Verdict.Ended
            }
    }

    /** GETs [path] with [token]; the answer names the principal and the refused verdict. */
    fun probe(path: String, token: String, withCheck: Boolean = true, withKontainer: Boolean = true): String {
        var answer = ""

        testApplication {
            application {
                authentication {
                    jwtCaller("jwt") { t -> Caller.JwtCaller(JwtPayload(JsonObject(mapOf("sub" to JsonPrimitive(t))))) }
                    anonymous("anon")
                }
            }

            routing {
                if (withKontainer) {
                    installKontainer {
                        kontainer { if (withCheck) instance(JwtSessionCheck::class, fakeCheck) }.create()
                    }
                }

                authenticate("jwt", "anon") {
                    val describe: suspend ApplicationCall.() -> Unit = {
                        val who = when (val p = principal<Caller>()) {
                            is Caller.JwtCaller -> "jwt:${p.payload.subject}"
                            else -> "anonymous"
                        }
                        respondText("$who refused=${refusedSession?.code}")
                    }

                    get("/plain") { call.describe() }

                    get("/refresh") { call.describe() }.attributes.put(
                        FunktorRouteAttributes,
                        TypedAttributes { add(JwtSessionCheck.AcceptsStaleSessionKey, true) },
                    )
                }
            }

            answer = client.get(path) { header(HttpHeaders.Authorization, "Bearer $token") }.bodyAsText()
        }

        return answer
    }

    "a live session authenticates" {
        probe("/plain", "live") shouldBe "jwt:live refused=null"
    }

    "an ended session falls through to anonymous, and the call knows why" {
        probe("/plain", "ended") shouldBe "anonymous refused=session_ended"
    }

    "a stale session falls through to anonymous on an ordinary route" {
        probe("/plain", "stale") shouldBe "anonymous refused=session_stale"
    }

    "a stale session still authenticates where the route accepts it (refresh, sign-out)" {
        probe("/refresh", "stale") shouldBe "jwt:stale refused=null"
    }

    "an ended session is refused there too" {
        probe("/refresh", "ended") shouldBe "anonymous refused=session_ended"
    }

    "without a kontainer a token is refused, not trusted" {
        probe("/plain", "live", withKontainer = false) shouldBe "anonymous refused=session_ended"
    }

    "without a check in the kontainer every verified token authenticates" {
        probe("/plain", "ended", withCheck = false) shouldBe "jwt:ended refused=null"
    }
})
