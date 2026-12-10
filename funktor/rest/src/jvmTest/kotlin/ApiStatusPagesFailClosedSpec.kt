package io.peekandpoke.funktor.rest

import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldMatch
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import io.peekandpoke.funktor.core.installKontainer
import io.peekandpoke.funktor.rest.ApiStatusPages.installApiStatusPages
import io.peekandpoke.funktor.rest.codec.RestCodec
import io.peekandpoke.funktor.rest.codec.SlumberRestCodec
import io.peekandpoke.ultra.kontainer.kontainer
import io.peekandpoke.ultra.security.user.User
import io.peekandpoke.ultra.security.user.UserPermissions
import io.peekandpoke.ultra.security.user.UserProvider
import io.peekandpoke.ultra.security.user.UserRecord
import io.peekandpoke.ultra.slumber.SlumberConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The superuser gate of the error answers fails closed (ULTRA-00053, round 1): a [UserProvider] that throws, or none
 * in the call kontainer, is "not a superuser". The answer is still the generic one with its id, and nothing throws.
 */
class ApiStatusPagesFailClosedSpec : FreeSpec({

    data class Answer(val status: HttpStatusCode, val body: String) {
        val json: JsonObject get() = Json.parseToJsonElement(body).jsonObject

        val texts: List<String>
            get() = (json["messages"] as? JsonArray).orEmpty().map { it.jsonObject["text"]!!.jsonPrimitive.content }

        val errorId: String? get() = (json["errorId"] as? JsonPrimitive)?.takeIf { it.isString }?.content
    }

    /** GETs [path] from an app whose call kontainer holds [userProvider] (none when null). */
    fun probe(path: String, userProvider: UserProvider?): Answer {
        var answer: Answer? = null

        testApplication {
            routing {
                installKontainer {
                    kontainer {
                        instance(RestCodec::class, SlumberRestCodec(SlumberConfig.default))
                        if (userProvider != null) instance(UserProvider::class, userProvider)
                    }.create()
                }

                installApiStatusPages()

                get("/fail") { error("Secret-Marker-4711") }

                get("/unauthorized") {
                    call.apiRespondUnauthorized<Any>(HttpMethod.Get, "/unauthorized", failedRules = emptyList())
                }
            }

            val response = client.get(path)
            answer = Answer(response.status, response.bodyAsText())
        }

        return answer!!
    }

    val callers = listOf(
        "a UserProvider that throws" to UserProvider.lazy { error("boom") },
        "no UserProvider in the call kontainer" to null,
    )

    callers.forEach { (name, provider) ->
        name - {
            "a 500 is the generic answer with an error id, and no trace" {
                val answer = probe("/fail", provider)

                answer.status shouldBe HttpStatusCode.InternalServerError
                answer.texts shouldBe listOf(
                    "The request '/fail' cause an internal server error",
                    "An internal error occurred. Please quote the error id when reporting it.",
                )
                answer.errorId!! shouldMatch Regex("^[0-9a-f]{12}$")
                answer.body shouldNotContain "Secret-Marker-4711"
                answer.body shouldNotContain "IllegalStateException"
            }

            "a 401 names no failed auth rules" {
                val answer = probe("/unauthorized", provider)

                answer.status shouldBe HttpStatusCode.Unauthorized
                answer.texts shouldBe listOf("Access to the resource 'GET /unauthorized' is not authorized.")
                answer.body shouldNotContain "Failed auth rules"
                answer.errorId shouldBe null
            }
        }
    }

    // The control: the same app shows the diagnostics to a superuser, so the cases above test the gate
    "a superuser caller (control)" - {
        val superUser = UserProvider.static(
            User(record = UserRecord.anonymous, permissions = UserPermissions(isSuperUser = true))
        )

        "a 500 carries the trace" {
            val answer = probe("/fail", superUser)

            answer.status shouldBe HttpStatusCode.InternalServerError
            answer.body shouldContain "IllegalStateException"
            answer.body shouldContain "Secret-Marker-4711"
        }

        "a 401 names the failed auth rules" {
            probe("/unauthorized", superUser).body shouldContain "Failed auth rules"
        }
    }
})
