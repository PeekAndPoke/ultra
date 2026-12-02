package io.peekandpoke.funktor

import io.kotest.assertions.throwables.shouldThrowAny
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.peekandpoke.funktor.auth.FunktorAuthBuilder
import io.peekandpoke.funktor.auth.SessionStore
import io.peekandpoke.funktor.auth.api.AuthApiFeature
import io.peekandpoke.funktor.core.AppKontainers
import io.peekandpoke.funktor.core.funktorApp
import io.peekandpoke.funktor.core.lifecycle.AppStartException
import io.peekandpoke.funktor.insights.InsightsFileRepository
import io.peekandpoke.funktor.insights.InsightsRepository
import io.peekandpoke.funktor.testing.AppSpec
import io.peekandpoke.karango.config.ArangoDbConfig
import io.peekandpoke.karango.karango
import io.peekandpoke.monko.MongoDbConfig
import io.peekandpoke.monko.monko
import io.peekandpoke.ultra.kontainer.kontainer
import io.peekandpoke.ultra.security.jwt.JwtGenerator
import io.peekandpoke.ultra.security.jwt.JwtUserData
import io.peekandpoke.ultra.security.user.EmailAddress
import io.peekandpoke.ultra.security.user.UserId
import io.peekandpoke.ultra.security.user.UserPermissions

/** An app with funktor auth but no realm, its auth configured by [auth]. */
private fun realmLessApp(auth: FunktorAuthBuilder.() -> Unit) = funktorApp<FunktorAllTestConfig>(
    kontainers = { config ->
        AppKontainers(
            kontainer {
                funktor(
                    config = config,
                    rest = { jwt() },
                    logging = { useKarango() },
                    cluster = { useKarango() },
                    messaging = { useKarango() },
                    saas = { useKarango() },
                    auth = auth,
                )

                karango(config = ArangoDbConfig.forUnitTests)
                monko(config = MongoDbConfig.forUnitTests)

                dynamic(InsightsRepository::class) { InsightsFileRepository(insightsDepotDir) }
            }
        )
    },
)

/** Funktor auth with no session store and no opt-out: the app does not start, realms or not, and says why. */
class SessionsStartCheckE2eSpec : AppSpec<FunktorAllTestConfig>(realmLessApp(auth = {})) {
    init {
        "a realm-less app with no session store chosen does not start, and says why" {
            val thrown = shouldThrowAny {
                testApp(host = "api.funktor.local").anonymous {
                    request(HttpMethod.Get, "/") {}
                }
            }

            val startError = generateSequence(thrown) { it.cause }.filterIsInstance<AppStartException>().firstOrNull()

            withClue("the start failed with an AppStartException: $thrown") { startError.shouldNotBeNull() }

            generateSequence<Throwable>(startError) { it.cause }.joinToString(" | ") { it.message.orEmpty() } shouldContain
                    SessionStore.Unconfigured.MESSAGE
        }
    }
}

/** The same app with `withoutSessions()` starts, and the tokens it mints itself work (no session check). */
class SessionsOptOutE2eSpec : AppSpec<FunktorAllTestConfig>(realmLessApp(auth = { withoutSessions() })) {
    private val api by service(AuthApiFeature::class)
    private val jwt by service(JwtGenerator::class)

    init {
        "a realm-less app that opted out starts, and its own tokens work" {
            val token = jwt.createJwt(
                user = JwtUserData(id = UserId("opt-out"), desc = "x", type = "x", email = EmailAddress("o@x.y")),
                permissions = UserPermissions(isSuperUser = true),
            )

            testApp(host = "api.funktor.local").authenticate(token) {
                request(route = api.authUser.getMyApiAccess) {
                    status shouldBe HttpStatusCode.OK
                }
            }
        }
    }
}
