package io.peekandpoke.funktor

import io.kotest.assertions.throwables.shouldThrowAny
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.string.shouldContain
import io.ktor.http.HttpMethod
import io.peekandpoke.funktor.core.AppKontainers
import io.peekandpoke.funktor.core.funktorApp
import io.peekandpoke.funktor.core.lifecycle.AppStartException
import io.peekandpoke.funktor.core.lifecycle.AppStartFindings
import io.peekandpoke.funktor.rest.ApiFeature
import io.peekandpoke.funktor.rest.ApiRoutes
import io.peekandpoke.funktor.saas.domain.Organisation
import io.peekandpoke.funktor.saas.isolation.OrgAware
import io.peekandpoke.funktor.saas.isolation.OrgAwareParam
import io.peekandpoke.funktor.testing.AppSpec
import io.peekandpoke.karango.vault.EntityRepository
import io.peekandpoke.karango.vault.KarangoDriver
import io.peekandpoke.ultra.reflection.kType
import io.peekandpoke.ultra.remote.ApiResponse
import io.peekandpoke.ultra.vault.Ref
import io.peekandpoke.ultra.vault.Stored

//  ULTRA-00094 decision 1: a base-typed route param over OrgAware subtypes must be OrgAwareParam  ////////////////////

/** A base that is not OrgAware over a subtype that is. */
sealed interface Obc1Doc {
    data class Invoice(override val org: Ref<Organisation>, val total: Int) : Obc1Doc, OrgAware

    data class Memo(val text: String) : Obc1Doc
}

class Obc1DocsRepo(driver: KarangoDriver) : EntityRepository<Obc1Doc>(
    name = "org_base_param_e2e_docs",
    storedType = kType(),
    driver = driver,
)

data class Obc1UnboundParams(val doc: Stored<Obc1Doc>)

data class Obc1BoundParams(override val org: Stored<Organisation>, val doc: Stored<Obc1Doc>) : OrgAwareParam

class Obc1UnboundApi : ApiRoutes("org-base-param-unbound", authFloor = { authenticated() }) {
    val get = route {
        get<Obc1UnboundParams, ApiResponse<String>>("/e2e/base-param/docs/{doc}").handle { ApiResponse.ok("x") }
    }
}

class Obc1BoundApi : ApiRoutes("org-base-param-bound", authFloor = { authenticated() }) {
    val get = route {
        get<Obc1BoundParams, ApiResponse<String>>("/e2e/base-param/orgs/{org}/docs/{doc}").handle {
            ApiResponse.ok("x")
        }
    }
}

class Obc1UnboundFeature : ApiFeature {
    override val name = "org-base-param-unbound"
    override val description = "A base-typed param over OrgAware subtypes, without OrgAwareParam"
    override fun getRouteGroups() = listOf(Obc1UnboundApi())
}

class Obc1BoundFeature : ApiFeature {
    override val name = "org-base-param-bound"
    override val description = "A base-typed param over OrgAware subtypes, with OrgAwareParam"
    override fun getRouteGroups() = listOf(Obc1BoundApi())
}

private val obc1UnboundApp = funktorApp<FunktorAllTestConfig>(
    kontainers = { config ->
        AppKontainers(
            createBlueprint(config).extend {
                dynamic(Obc1DocsRepo::class)
                singleton(Obc1UnboundFeature::class)
            }
        )
    },
)

private val obc1BoundApp = funktorApp<FunktorAllTestConfig>(
    kontainers = { config ->
        AppKontainers(
            createBlueprint(config).extend {
                dynamic(Obc1DocsRepo::class)
                singleton(Obc1BoundFeature::class)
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

/** A start that failed leaves its test application unusable, so each start gets a spec of its own. */
class OrgBaseParamRefusedE2eSpec : AppSpec<FunktorAllTestConfig>(obc1UnboundApp) {
    init {
        "a route param Stored<Base> over an OrgAware subtype, without OrgAwareParam, refuses the start" {
            val thrown = shouldThrowAny { start() }

            val startError = generateSequence(thrown) { it.cause }.filterIsInstance<AppStartException>().firstOrNull()

            withClue("the start failed with an AppStartException, not with something else: $thrown") {
                startError.shouldNotBeNull()
            }

            startError!!.message.shouldNotBeNull().let {
                it shouldContain "Route 'GET /e2e/base-param/docs/{doc}'"
                it shouldContain "doc (OrgAware subtypes of 'Obc1Doc': Invoice)"
                it shouldContain "does not implement OrgAwareParam"
            }
        }
    }
}

class OrgBaseParamBoundE2eSpec : AppSpec<FunktorAllTestConfig>(obc1BoundApp) {
    init {
        "the same base-typed param in an OrgAwareParam route starts" {
            start()

            kontainer.get(AppStartFindings::class).errors.shouldBeEmpty()
        }
    }
}
