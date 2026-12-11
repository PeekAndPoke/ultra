package io.peekandpoke.funktor

import io.kotest.assertions.throwables.shouldThrowAny
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.string.shouldContain
import io.ktor.http.HttpMethod
import io.peekandpoke.funktor.auth.emails.AuthMailQueue
import io.peekandpoke.funktor.auth.funktorAuth
import io.peekandpoke.funktor.cluster.funktorCluster
import io.peekandpoke.funktor.core.AppKontainers
import io.peekandpoke.funktor.core.broker.funktorBroker
import io.peekandpoke.funktor.core.funktorApp
import io.peekandpoke.funktor.core.funktorCore
import io.peekandpoke.funktor.core.lifecycle.AppStartException
import io.peekandpoke.funktor.core.lifecycle.AppStartFindings
import io.peekandpoke.funktor.core.model.AppInfo
import io.peekandpoke.funktor.core.model.default
import io.peekandpoke.funktor.logging.funktorLogging
import io.peekandpoke.funktor.messaging.funktorMessaging
import io.peekandpoke.funktor.rest.ApiFeature
import io.peekandpoke.funktor.rest.ApiRoutes
import io.peekandpoke.funktor.rest.funktorRest
import io.peekandpoke.funktor.saas.domain.Organisation
import io.peekandpoke.funktor.saas.funktorSaas
import io.peekandpoke.funktor.saas.isolation.OrgAwareParam
import io.peekandpoke.funktor.testing.AppSpec
import io.peekandpoke.karango.config.ArangoDbConfig
import io.peekandpoke.karango.karango
import io.peekandpoke.ultra.kontainer.kontainer
import io.peekandpoke.ultra.remote.ApiResponse
import io.peekandpoke.ultra.vault.Stored

//  ULTRA-00094 item 1: a non-optional param outside the pattern fails the START, not the construction  /////////////

data class Rsc1MissingParams(val id: String, val shop: String)

class Rsc1MissingFeature : ApiFeature {
    override val name = "rsc1-missing"
    override val description = "A route whose non-optional param 'shop' is not in the pattern"
    override fun getRouteGroups() = listOf(object : ApiRoutes("rsc1-missing", authFloor = { public() }) {
        val get = route {
            get<Rsc1MissingParams, ApiResponse<String>>("/e2e/rsc1/items/{id}").handle { ApiResponse.ok("x") }
        }
    })
}

private val rsc1App = funktorApp<FunktorAllTestConfig>(
    kontainers = { config ->
        AppKontainers(createBlueprint(config).extend { singleton(Rsc1MissingFeature::class) })
    },
)

//  ULTRA-00094 item 6: an OrgAwareParam route without the module that guards it does not start  //////////////////

data class Rsc6OrgParams(override val org: Stored<Organisation>, val id: String) : OrgAwareParam

class Rsc6OrgFeature : ApiFeature {
    override val name = "rsc6-org"
    override val description = "An OrgAwareParam route"
    override fun getRouteGroups() = listOf(object : ApiRoutes("rsc6-org", authFloor = { authenticated() }) {
        val get = route {
            get<Rsc6OrgParams, ApiResponse<String>>("/e2e/rsc6/orgs/{org}/items/{id}").handle { ApiResponse.ok("x") }
        }
    })
}

//  ULTRA-00094 item 6 (S-M5): a body implementing a marker does not start, even with its guard installed  ///////

data class Rsc7OrgBody(override val org: Stored<Organisation>, val name: String) : OrgAwareParam

class Rsc7OrgBodyFeature : ApiFeature {
    override val name = "rsc7-org-body"
    override val description = "A route whose BODY implements OrgAwareParam"
    override fun getRouteGroups() = listOf(object : ApiRoutes("rsc7-org-body", authFloor = { authenticated() }) {
        val post = route {
            post<Rsc7OrgBody, ApiResponse<String>>("/e2e/rsc7/items").handle { ApiResponse.ok("x") }
        }
    })
}

/** The full blueprint, saas included. */
private val rsc7App = funktorApp<FunktorAllTestConfig>(
    kontainers = { config ->
        AppKontainers(createBlueprint(config).extend { singleton(Rsc7OrgBodyFeature::class) })
    },
)

/** The modules of `funktor(...)` composed by hand, saas only when [withSaas]. */
private fun rsc6App(withSaas: Boolean) = funktorApp<FunktorAllTestConfig>(
    kontainers = { config ->
        AppKontainers(
            kontainer {
                funktorCore(config, AppInfo.default())
                funktorAuth { useKarango() }
                funktorBroker()
                funktorRest(config) { jwt() }
                funktorCluster { useKarango() }
                // What funktor(...) wires for auth mails (ULTRA-00391): by hand, funktorAuth needs an AuthMailQueue
                dynamic(AuthMailJobHandler::class)
                dynamic(AuthMailQueue::class, AuthMailJobQueue::class)
                funktorLogging { useKarango() }
                funktorMessaging(config) { useKarango() }
                if (withSaas) funktorSaas { useKarango() }

                karango(config = ArangoDbConfig.forUnitTests)
                module(TestUserModule)
                singleton(Rsc6OrgFeature::class)
            }
        )
    },
)

/** Starts the app with a first request. */
private suspend fun AppSpec<FunktorAllTestConfig>.start() {
    testApp(host = "api.funktor.local").anonymous {
        request(HttpMethod.Get, "/") {}
    }
}

/** The start error of this spec's app, which must be an [AppStartException]. */
internal suspend fun AppSpec<FunktorAllTestConfig>.startError(): String {
    val thrown = shouldThrowAny { start() }
    val startError = generateSequence(thrown) { it.cause }.filterIsInstance<AppStartException>().firstOrNull()

    withClue("the start failed with an AppStartException, not with something else: $thrown") {
        startError.shouldNotBeNull()
    }

    return startError!!.message.shouldNotBeNull()
}

/** A start that failed leaves its test application unusable, so each start gets a spec of its own. */
class UriParamsStartRefusedE2eSpec : AppSpec<FunktorAllTestConfig>(rsc1App) {
    init {
        "a route whose non-optional param is not in the pattern refuses the start, naming the fix" {
            startError() shouldContain "Route 'GET /e2e/rsc1/items/{id}': params 'Rsc1MissingParams' have 'shop' " +
                    "neither in the pattern nor optional. Fix: add {shop} to the pattern or give it a default."
        }
    }
}

class OrgAwareParamWithoutSaasRefusedE2eSpec : AppSpec<FunktorAllTestConfig>(rsc6App(withSaas = false)) {
    init {
        "an OrgAwareParam route in a kontainer without funktorSaas refuses the start" {
            startError() shouldContain "Marker 'OrgAwareParam' (@RequiresRouteGuard) is implemented by the params " +
                    "of 1 route ('GET /e2e/rsc6/orgs/{org}/items/{id}' (params 'Rsc6OrgParams')), but no registered " +
                    "RouteParamsGuard covers it, so this route would go unchecked. Fix: install the module that " +
                    "registers its guard (see the marker's KDoc; for OrgAwareParam: funktorSaas), or declare the " +
                    "marker in your own guard's RouteParamsGuard.covers."
        }
    }
}

class OrgAwareParamWithSaasStartsE2eSpec : AppSpec<FunktorAllTestConfig>(rsc6App(withSaas = true)) {
    init {
        "the same kontainer with funktorSaas starts" {
            start()

            kontainer.get(AppStartFindings::class).errors.shouldBeEmpty()
        }
    }
}

class OrgAwareBodyRefusedE2eSpec : AppSpec<FunktorAllTestConfig>(rsc7App) {
    init {
        "a body implementing OrgAwareParam refuses the start even with funktorSaas" {
            startError() shouldContain "Route 'POST /e2e/rsc7/items': body 'Rsc7OrgBody' implements 'OrgAwareParam' " +
                    "(@RequiresRouteGuard), but markers on a body are never guarded; move it to the params."
        }
    }
}
