package io.peekandpoke.funktor.demo.server

import io.kotest.matchers.collections.shouldContainOnly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.peekandpoke.funktor.auth.api.AuthApiFeature
import io.peekandpoke.funktor.auth.api.AuthApiFeature.RealmParam
import io.peekandpoke.funktor.auth.model.AuthSignInRequest
import io.peekandpoke.funktor.auth.model.AuthSignInResponse
import io.peekandpoke.funktor.auth.model.RealmId
import io.peekandpoke.funktor.auth.model.bearerToken
import io.peekandpoke.funktor.saas.storage.OrgsStorage
import io.peekandpoke.funktor.testing.AppSpec

/**
 * Cross-realm matrix (ULTRA-00044). All realms share one JWT signing key, so each realm-only endpoint must refuse a
 * token of every other realm. Realms and their endpoints: operators at the operator console, b2b at the org members,
 * b2b2c at the end-user's own API. The admin realm's super-user is no operator: it is refused at all of them and at
 * the organisations API. Each realm's own endpoint answering 200 proves the endpoints are mounted.
 */
class CrossRealmMatrixTest : AppSpec<FunktorDemoConfig>(testApp) {

    private val authApi by service(AuthApiFeature::class)
    private val orgs by service(OrgsStorage::class)

    private fun signIn(email: String) = AuthSignInRequest.EmailAndPassword(
        provider = "email-password",
        email = email,
        password = "S3cret123!",
    )

    /** realm id to the email of a signed-in user of that realm. */
    private val users = mapOf(
        "operators" to "karsten.john.gerber@googlemail.com",
        "b2b" to "single@b2b.test",
        "b2b2c" to "single@b2b2c.test",
        "admin-user" to "karsten.john.gerber@googlemail.com",
    )

    init {
        installAllFixturesBeforeSpec()

        "each realm-only endpoint answers its own realm and refuses the other realms (401)" {
            val acme = orgs.findBySlug("acme") ?: error("org 'acme' is not seeded")

            /** realm id to the url of the endpoint only that realm may use. */
            val endpoints = mapOf(
                "operators" to "/api/operator/dashboard/stats",
                "b2b" to "/api/b2b/orgs/${acme._key}/members",
                "b2b2c" to "/api/b2b2c/me",
            )

            apiApp {
                val tokens = users.mapValues { (realm, email) ->
                    var token = ""
                    anonymous {
                        authApi.authLogin.signIn(RealmParam(RealmId(realm)), body = signIn(email)) {
                            status shouldBe HttpStatusCode.OK
                            token = apiResponseData<AuthSignInResponse>()
                                .shouldBeInstanceOf<AuthSignInResponse.Success>()
                                .bearerToken
                        }
                    }
                    token
                }

                /** (caller realm, endpoint realm) to the status the endpoint answered. */
                val outcomes = mutableMapOf<Pair<String, String>, HttpStatusCode?>()

                endpoints.forEach { (endpointRealm, url) ->
                    endpoints.keys.forEach { callerRealm ->
                        authenticate(tokens.getValue(callerRealm)) {
                            request(HttpMethod.Get, url) {
                                outcomes[callerRealm to endpointRealm] = status
                            }
                        }
                    }
                }

                outcomes.filterKeys { (caller, endpoint) -> caller == endpoint }.values
                    .shouldContainOnly(HttpStatusCode.OK)

                // The six ordered pairs of distinct realms, each answered 401
                outcomes.filterKeys { (caller, endpoint) -> caller != endpoint }
                    .filterValues { it == HttpStatusCode.Unauthorized }
                    .keys shouldHaveSize 6

                // The admin realm's super-user is no operator and of none of these realms: 401 everywhere
                authenticate(tokens.getValue("admin-user")) {
                    (endpoints.values + "/api/orgs").forEach { url ->
                        request(HttpMethod.Get, url) {
                            status shouldBe HttpStatusCode.Unauthorized
                        }
                    }
                }

                // The operator is
                authenticate(tokens.getValue("operators")) {
                    request(HttpMethod.Get, "/api/orgs") {
                        status shouldBe HttpStatusCode.OK
                    }
                }
            }
        }
    }
}
