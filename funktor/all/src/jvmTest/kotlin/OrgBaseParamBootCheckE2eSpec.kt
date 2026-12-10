package io.peekandpoke.funktor

import io.kotest.assertions.throwables.shouldThrowAny
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.peekandpoke.funktor.core.App
import io.peekandpoke.funktor.core.AppKontainers
import io.peekandpoke.funktor.core.funktorApp
import io.peekandpoke.funktor.core.lifecycle.AppStartException
import io.peekandpoke.funktor.core.lifecycle.AppStartFindings
import io.peekandpoke.funktor.rest.ApiFeature
import io.peekandpoke.funktor.rest.ApiRoutes
import io.peekandpoke.funktor.saas.domain.Organisation
import io.peekandpoke.funktor.saas.isolation.OrgAware
import io.peekandpoke.funktor.saas.isolation.OrgAwareParam
import io.peekandpoke.funktor.saas.storage.OrgsStorage
import io.peekandpoke.funktor.testing.AppSpec
import io.peekandpoke.karango.vault.EntityRepository
import io.peekandpoke.karango.vault.KarangoDriver
import io.peekandpoke.monko.MongoDbConfig
import io.peekandpoke.monko.MonkoDriver
import io.peekandpoke.monko.MonkoRepository
import io.peekandpoke.monko.monko
import io.peekandpoke.ultra.kontainer.KontainerBuilder
import io.peekandpoke.ultra.reflection.kType
import io.peekandpoke.ultra.remote.ApiResponse
import io.peekandpoke.ultra.security.jwt.JwtUserData
import io.peekandpoke.ultra.security.user.EmailAddress
import io.peekandpoke.ultra.security.user.OrgId
import io.peekandpoke.ultra.security.user.UserId
import io.peekandpoke.ultra.security.user.UserPermissions
import io.peekandpoke.ultra.slumber.Polymorphic
import io.peekandpoke.ultra.vault.Ref
import io.peekandpoke.ultra.vault.Repository
import io.peekandpoke.ultra.vault.Stored
import io.peekandpoke.ultra.vault.value
import kotlinx.serialization.SerialName
import kotlin.random.Random
import kotlin.reflect.KClass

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

//  Round 3: the converter loads ANY row of the repository storing X  ///////////////////////////////////////////////

/** A Parent root over an open intermediate (A) and a sibling (B) of an OrgAware type. */
abstract class Obc3Doc {
    companion object : Polymorphic.Parent {
        override val childTypes: Set<KClass<*>> get() = setOf(Obc3Invoice::class, Obc3Memo::class)
    }
}

/** Open, no companion of its own: getChildren(Obc3Billing) is empty. */
abstract class Obc3Billing : Obc3Doc()

@SerialName("invoice")
data class Obc3Invoice(val orgId: String, val total: Int) : Obc3Billing(), OrgAware {
    override val org: Ref<Organisation> get() = Ref(orgId) { error("org not resolved in e2e") }
}

@SerialName("memo")
data class Obc3Memo(val text: String) : Obc3Doc()

class Obc3KaDocsRepo(driver: KarangoDriver) : EntityRepository<Obc3Doc>(
    name = "org_base_param_e2e_ka_obc3",
    storedType = kType(),
    driver = driver,
)

class Obc3MoDocsRepo(driver: MonkoDriver) : MonkoRepository<Obc3Doc>(
    name = "org_base_param_e2e_mo_obc3",
    storedType = kType(),
    driver = driver,
)

data class Obc3BillingParams(val doc: Stored<Obc3Billing>)

data class Obc3MemoParams(val memo: Stored<Obc3Memo>)

data class Obc3BoundBillingParams(override val org: Stored<Organisation>, val doc: Stored<Obc3Billing>) : OrgAwareParam

data class Obc3BoundMemoParams(override val org: Stored<Organisation>, val memo: Stored<Obc3Memo>) : OrgAwareParam

class Obc3BillingFeature : ApiFeature {
    override val name = "obc3-billing"
    override val description = "Scenario A unbound: an open intermediate over an OrgAware type"
    override fun getRouteGroups() = listOf(object : ApiRoutes("obc3-billing", authFloor = { authenticated() }) {
        val get = route {
            get<Obc3BillingParams, ApiResponse<String>>("/e2e/obc3/billing/{doc}").handle { ApiResponse.ok("x") }
        }
    })
}

class Obc3MemoFeature : ApiFeature {
    override val name = "obc3-memo"
    override val description = "Scenario B unbound: a sibling of an OrgAware type"
    override fun getRouteGroups() = listOf(object : ApiRoutes("obc3-memo", authFloor = { authenticated() }) {
        val get = route {
            get<Obc3MemoParams, ApiResponse<String>>("/e2e/obc3/memos/{memo}").handle { ApiResponse.ok("x") }
        }
    })
}

class Obc3BoundFeature : ApiFeature {
    override val name = "obc3-bound"
    override val description = "Scenarios A and B bound by OrgAwareParam"
    override fun getRouteGroups() = listOf(object : ApiRoutes("obc3-bound", authFloor = { authenticated() }) {
        val billing = route {
            get<Obc3BoundBillingParams, ApiResponse<String>>("/e2e/obc3/orgs/{org}/billing/{doc}").handle {
                ApiResponse.ok("billing")
            }
        }
        val memo = route {
            get<Obc3BoundMemoParams, ApiResponse<String>>("/e2e/obc3/orgs/{org}/memos/{memo}").handle {
                ApiResponse.ok(it.memo.value.text)
            }
        }
    })
}

private fun obc3App(extra: KontainerBuilder.() -> Unit) = funktorApp<FunktorAllTestConfig>(
    kontainers = { config -> AppKontainers(createBlueprint(config).extend(extra)) },
)

private val obc3BillingApp = obc3App {
    dynamic(Obc3KaDocsRepo::class)
    singleton(Obc3BillingFeature::class)
}

private val obc3MemoApp = obc3App {
    dynamic(Obc3KaDocsRepo::class)
    singleton(Obc3MemoFeature::class)
}

private val obc3KaBoundApp = obc3App {
    dynamic(Obc3KaDocsRepo::class)
    singleton(Obc3BoundFeature::class)
}

private val obc3MoBoundApp = obc3App {
    monko(config = MongoDbConfig.forUnitTests)
    dynamic(Obc3MoDocsRepo::class)
    singleton(Obc3BoundFeature::class)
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
                it shouldContain "doc (repository 'org_base_param_e2e_docs' also returns OrgAware Invoice)"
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

/** The start error of [spec], which must be an [AppStartException]. */
private suspend fun startError(spec: AppSpec<FunktorAllTestConfig>): String {
    val thrown = shouldThrowAny { spec.start() }
    val startError = generateSequence(thrown) { it.cause }.filterIsInstance<AppStartException>().firstOrNull()

    withClue("the start failed with an AppStartException, not with something else: $thrown") {
        startError.shouldNotBeNull()
    }

    return startError!!.message.shouldNotBeNull()
}

class OrgBaseParamOpenIntermediateRefusedE2eSpec : AppSpec<FunktorAllTestConfig>(obc3BillingApp) {
    init {
        "(A) a param Stored<Intermediate> whose repository also returns an OrgAware type refuses the start" {
            startError(this@OrgBaseParamOpenIntermediateRefusedE2eSpec).let {
                it shouldContain "Route 'GET /e2e/obc3/billing/{doc}'"
                it shouldContain "doc (repository 'org_base_param_e2e_ka_obc3' also returns OrgAware Obc3Invoice)"
            }
        }
    }
}

class OrgBaseParamSiblingRefusedE2eSpec : AppSpec<FunktorAllTestConfig>(obc3MemoApp) {
    init {
        "(B) a param Stored<Sibling> whose repository also returns an OrgAware type refuses the start" {
            startError(this@OrgBaseParamSiblingRefusedE2eSpec).let {
                it shouldContain "Route 'GET /e2e/obc3/memos/{memo}'"
                it shouldContain "memo (repository 'org_base_param_e2e_ka_obc3' also returns OrgAware Obc3Invoice)"
            }
        }
    }
}

/** Bound by OrgAwareParam, (A) and (B) start, and the guard refuses a foreign OrgAware row in either slot. */
abstract class OrgBaseParamBoundRequestsE2eSpec(
    app: App.Definition<FunktorAllTestConfig>,
    private val backend: String,
) : AppSpec<FunktorAllTestConfig>(app) {

    private val orgs by service(OrgsStorage::class)

    private fun repo(): Repository<Obc3Doc> = when (backend) {
        "karango" -> kontainer.get(Obc3KaDocsRepo::class)
        else -> kontainer.get(Obc3MoDocsRepo::class)
    }

    private fun token(org: Stored<Organisation>): String = kontainer.sessionBackedToken(
        user = JwtUserData(
            id = UserId("obc3-user"), desc = "e2e", type = TestUser.USER_TYPE, email = EmailAddress("obc3@test.com"),
        ),
        permissions = UserPermissions(org = OrgId(org._id)),
    )

    init {
        "$backend: a foreign OrgAware row in an open-intermediate (A) or a sibling (B) slot is not found" {
            start()

            val acme = orgs.create(Organisation(slug = "obc3-acme-$backend-${Random.nextInt(1_000_000)}", name = "A"))
            val globex =
                orgs.create(Organisation(slug = "obc3-globex-$backend-${Random.nextInt(1_000_000)}", name = "G"))
            val ownInvoice = repo().insert(Obc3Invoice(orgId = acme._id, total = 1))._key
            val foreignInvoice = repo().insert(Obc3Invoice(orgId = globex._id, total = 2))._key
            val ownMemo = repo().insert(Obc3Memo(text = "hello"))._key

            apiApp {
                authenticate(token(acme)) {
                    request(HttpMethod.Get, "/e2e/obc3/orgs/${acme._key}/billing/$ownInvoice") {
                        status shouldBe HttpStatusCode.OK
                    }
                    request(HttpMethod.Get, "/e2e/obc3/orgs/${acme._key}/billing/$foreignInvoice") {
                        status shouldBe HttpStatusCode.NotFound
                    }
                    request(HttpMethod.Get, "/e2e/obc3/orgs/${acme._key}/memos/$ownMemo") {
                        status shouldBe HttpStatusCode.OK
                    }
                    request(HttpMethod.Get, "/e2e/obc3/orgs/${acme._key}/memos/$foreignInvoice") {
                        status shouldBe HttpStatusCode.NotFound
                    }
                }
            }
        }
    }
}

class OrgBaseParamBoundRequestsKarangoE2eSpec : OrgBaseParamBoundRequestsE2eSpec(obc3KaBoundApp, "karango")

class OrgBaseParamBoundRequestsMonkoE2eSpec : OrgBaseParamBoundRequestsE2eSpec(obc3MoBoundApp, "monko")
