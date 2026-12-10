package io.peekandpoke.funktor

import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import io.ktor.client.request.setBody
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.peekandpoke.funktor.core.AppKontainers
import io.peekandpoke.funktor.core.funktorApp
import io.peekandpoke.funktor.core.kontainer
import io.peekandpoke.funktor.rest.ApiFeature
import io.peekandpoke.funktor.rest.ApiRoutes
import io.peekandpoke.funktor.saas.apiMapper
import io.peekandpoke.funktor.saas.domain.Organisation
import io.peekandpoke.funktor.saas.isolation.OrgAware
import io.peekandpoke.funktor.saas.isolation.OrgAwareParam
import io.peekandpoke.funktor.saas.storage.OrgsStorage
import io.peekandpoke.funktor.testing.AppSpec
import io.peekandpoke.funktor.testing.matrixTest2d
import io.peekandpoke.karango.vault.EntityRepository
import io.peekandpoke.karango.vault.KarangoDriver
import io.peekandpoke.monko.MonkoDriver
import io.peekandpoke.monko.MonkoRepository
import io.peekandpoke.ultra.reflection.kType
import io.peekandpoke.ultra.remote.ApiResponse
import io.peekandpoke.ultra.security.user.OrgId
import io.peekandpoke.ultra.security.user.UserPermissions
import io.peekandpoke.ultra.slumber.awake
import io.peekandpoke.ultra.vault.Ref
import io.peekandpoke.ultra.vault.Stored
import io.peekandpoke.ultra.vault.value
import kotlinx.coroutines.runBlocking

//  ULTRA-00386: ids in a request body, loaded through the ApiMapper  ////////////////////////////////////////////////

data class ApmIdBody(val id: String)

data class ApmOrgParams(override val org: Stored<Organisation>) : OrgAwareParam

/** A base type with an OrgAware child (a persisted org ref) and a plain child, loaded through the base repository. */
sealed interface ApmDoc {
    data class Owned(override val org: Ref<Organisation>, val name: String) : ApmDoc, OrgAware

    data class Plain(val name: String) : ApmDoc
}

class ApmKaDocsRepo(driver: KarangoDriver) : EntityRepository<ApmDoc>(
    name = "apm_e2e_ka_docs",
    storedType = kType(),
    driver = driver,
)

class ApmMoDocsRepo(driver: MonkoDriver) : MonkoRepository<ApmDoc>(
    name = "apm_e2e_mo_docs",
    storedType = kType(),
    driver = driver,
)

/** The name of a loaded doc. */
private fun ApmDoc.docName() = when (this) {
    is ApmDoc.Owned -> name
    is ApmDoc.Plain -> name
}

/** A type no repository stores: a Ref of it still loads the row its id names (ULTRA-00386 M2). */
data class ApmPlain(val text: String)

data class ApmPlainRefHolder(val r: Ref<ApmPlain>)

/** A body that carries an org-owned entity instead of its id: refused at start. */
data class ApmRefBody(val widget: Ref<KaWidget>)

class ApiMapperE2eApi : ApiRoutes("api-mapper-e2e", authFloor = { authenticated() }) {

    val kaLoad = route {
        post<ApmIdBody, ApiResponse<String>>("/e2e/apm/ka/load").handle { body ->
            apiMapper.load(kontainer.get(KaWidgetsRepo::class), body.id)
                ?.let { ApiResponse.ok(it.value.name) } ?: ApiResponse.notFound()
        }
    }

    val moLoad = route {
        post<ApmIdBody, ApiResponse<String>>("/e2e/apm/mo/load").handle { body ->
            apiMapper.load(kontainer.get(MoWidgetsRepo::class), body.id)
                ?.let { ApiResponse.ok(it.value.name) } ?: ApiResponse.notFound()
        }
    }

    val kaOperatorLoad = route {
        post<ApmOrgParams, ApmIdBody, ApiResponse<String>>("/e2e/apm/ka/orgs/{org}/load").handle { params, body ->
            apiMapper.operatorIn(params.org)?.load(kontainer.get(KaWidgetsRepo::class), body.id)
                ?.let { ApiResponse.ok(it.value.name) } ?: ApiResponse.notFound()
        }
    }

    val kaPlainOrgLoad = route {
        post<ApmOrgParams, ApmIdBody, ApiResponse<String>>("/e2e/apm/ka/orgs/{org}/plain-load").handle { _, body ->
            apiMapper.load(kontainer.get(KaWidgetsRepo::class), body.id)
                ?.let { ApiResponse.ok(it.value.name) } ?: ApiResponse.notFound()
        }
    }

    val moPlainOrgLoad = route {
        post<ApmOrgParams, ApmIdBody, ApiResponse<String>>("/e2e/apm/mo/orgs/{org}/plain-load").handle { _, body ->
            apiMapper.load(kontainer.get(MoWidgetsRepo::class), body.id)
                ?.let { ApiResponse.ok(it.value.name) } ?: ApiResponse.notFound()
        }
    }

    val kaDocLoad = route {
        post<ApmIdBody, ApiResponse<String>>("/e2e/apm/ka/docs/load").handle { body ->
            apiMapper.load(kontainer.get(ApmKaDocsRepo::class), body.id)
                ?.let { ApiResponse.ok(it.value.docName()) } ?: ApiResponse.notFound()
        }
    }

    val moDocLoad = route {
        post<ApmIdBody, ApiResponse<String>>("/e2e/apm/mo/docs/load").handle { body ->
            apiMapper.load(kontainer.get(ApmMoDocsRepo::class), body.id)
                ?.let { ApiResponse.ok(it.value.docName()) } ?: ApiResponse.notFound()
        }
    }

    val moOperatorLoad = route {
        post<ApmOrgParams, ApmIdBody, ApiResponse<String>>("/e2e/apm/mo/orgs/{org}/load").handle { params, body ->
            apiMapper.operatorIn(params.org)?.load(kontainer.get(MoWidgetsRepo::class), body.id)
                ?.let { ApiResponse.ok(it.value.name) } ?: ApiResponse.notFound()
        }
    }
}

class ApiMapperE2eFeature : ApiFeature {
    private val api = ApiMapperE2eApi()
    override val name = "api-mapper-e2e"
    override val description = "ULTRA-00386: ids in a body loaded through the ApiMapper"
    override fun getRouteGroups() = listOf(api)
}

class ApmRefBodyApi : ApiRoutes("apm-ref-body", authFloor = { authenticated() }) {
    val move = route {
        post<ApmRefBody, ApiResponse<String>>("/e2e/apm/move").handle { ApiResponse.ok("x") }
    }
}

class ApmRefBodyFeature : ApiFeature {
    private val api = ApmRefBodyApi()
    override val name = "apm-ref-body"
    override val description = "ULTRA-00386: a body with an org-owned Ref, refused at start"
    override fun getRouteGroups() = listOf(api)
}

private val apiMapperTestApp = funktorApp<FunktorAllTestConfig>(
    kontainers = { config ->
        AppKontainers(
            createOrgIsolationBlueprint(config, operatorType = OPERATOR_TYPE).extend {
                singleton(ApiMapperE2eFeature::class)
                dynamic(ApmKaDocsRepo::class)
                dynamic(ApmMoDocsRepo::class)
            }
        )
    },
)

private val apmRefBodyApp = funktorApp<FunktorAllTestConfig>(
    kontainers = { config ->
        AppKontainers(createOrgIsolationBlueprint(config).extend { singleton(ApmRefBodyFeature::class) })
    },
)

enum class ApmBackend(val prefix: String) { KARANGO("/e2e/apm/ka"), MONKO("/e2e/apm/mo") }

/** Who sends a body id, which row it names, and what the plain mapper answers. */
enum class ApmCase(val status: HttpStatusCode) {
    OWN_ROW(HttpStatusCode.OK),
    FOREIGN_ROW(HttpStatusCode.NotFound),
    MISSING_ID(HttpStatusCode.NotFound),
    NO_SELECTED_ORG(HttpStatusCode.NotFound),
    SUPER_USER_FOREIGN_ROW(HttpStatusCode.NotFound),
    OPERATOR_FOREIGN_ROW(HttpStatusCode.NotFound),

    /** A row whose org id is a bare key ("acme", not "organisation/acme"), asked for by a caller with no org. */
    BARE_KEY_ROW_NO_ORG(HttpStatusCode.NotFound),
}

/**
 * ULTRA-00386, both backends: an id in a request body loads through `ApiMapper.load` only within the caller's
 * selected org. A foreign or missing id answers 404 alike; a super-user, even an operator, crosses no org with the
 * plain mapper; an operator crosses only through `operatorIn`, which is null for everyone else.
 */
class ApiMapperE2eSpec : AppSpec<FunktorAllTestConfig>(apiMapperTestApp) {

    private val orgs by service(OrgsStorage::class)
    private val kaRepo by service(KaWidgetsRepo::class)
    private val moRepo by service(MoWidgetsRepo::class)
    private val kaDocs by service(ApmKaDocsRepo::class)
    private val moDocs by service(ApmMoDocsRepo::class)
    private val kaDriver by service(KarangoDriver::class)
    private val moDriver by service(MonkoDriver::class)

    private val orgPair by lazy {
        runBlocking {
            orgs.clear()
            orgs.create(Organisation(slug = "acme-apm", name = "Acme")) to
                    orgs.create(Organisation(slug = "globex-apm", name = "Globex"))
        }
    }

    private suspend fun seed(backend: ApmBackend, org: Stored<Organisation>, name: String): String = when (backend) {
        ApmBackend.KARANGO -> kaRepo.insert(KaWidget(orgId = org._id, name = name))._key
        ApmBackend.MONKO -> moRepo.insert(MoWidget(orgId = org._id, name = name))._key
    }

    private suspend fun seedRaw(backend: ApmBackend, orgId: String): String = when (backend) {
        ApmBackend.KARANGO -> kaRepo.insert(KaWidget(orgId = orgId, name = "raw"))._key
        ApmBackend.MONKO -> moRepo.insert(MoWidget(orgId = orgId, name = "raw"))._key
    }

    private fun body(id: String) = """{"id":"$id"}"""

    init {
        "a body id loads only within the caller's selected org (ULTRA-00386)" - {
            matrixTest2d<ApmBackend, ApmCase> {
                dim1(ApmBackend.entries)
                dim2(ApmCase.entries)

                default("plain mapper") { backend, case ->
                    "$backend / $case: ${case.status.value}" {
                        val (acme, globex) = orgPair
                        val own = seed(backend, acme, "own")
                        val foreign = seed(backend, globex, "foreign")

                        val inAcme = UserPermissions(org = OrgId(acme._id))
                        val superInAcme = UserPermissions(isSuperUser = true, org = OrgId(acme._id))

                        val (permissions, type, id) = when (case) {
                            ApmCase.OWN_ROW -> Triple(inAcme, TestUser.USER_TYPE, own)
                            ApmCase.FOREIGN_ROW -> Triple(inAcme, TestUser.USER_TYPE, foreign)
                            ApmCase.MISSING_ID -> Triple(inAcme, TestUser.USER_TYPE, "does-not-exist")
                            ApmCase.NO_SELECTED_ORG -> Triple(UserPermissions(), TestUser.USER_TYPE, own)
                            ApmCase.SUPER_USER_FOREIGN_ROW -> Triple(superInAcme, TestUser.USER_TYPE, foreign)
                            ApmCase.OPERATOR_FOREIGN_ROW -> Triple(superInAcme, OPERATOR_TYPE, foreign)
                            ApmCase.BARE_KEY_ROW_NO_ORG ->
                                Triple(UserPermissions(), TestUser.USER_TYPE, seedRaw(backend, orgId = "acme"))
                        }

                        apiApp {
                            authenticate(isoToken(permissions, type)) {
                                request(HttpMethod.Post, "${backend.prefix}/load", { setBody(body(id)) }) {
                                    status shouldBe case.status
                                }
                            }
                        }
                    }
                }
            }
        }

        ApmBackend.entries.forEach { backend ->
            "$backend: through a base-type repository only an OrgAware row of the org loads (ULTRA-00386 D-m4)" {
                val (acme, globex) = orgPair
                val repo = when (backend) {
                    ApmBackend.KARANGO -> kaDocs
                    ApmBackend.MONKO -> moDocs
                }
                val own = repo.insert(ApmDoc.Owned(org = acme.asRef, name = "own"))._key
                val foreign = repo.insert(ApmDoc.Owned(org = globex.asRef, name = "foreign"))._key
                val plain = repo.insert(ApmDoc.Plain(name = "plain"))._key
                val url = "${backend.prefix}/docs/load"

                apiApp {
                    authenticate(isoToken(UserPermissions(org = OrgId(acme._id)), TestUser.USER_TYPE)) {
                        request(HttpMethod.Post, url, { setBody(body(own)) }) {
                            status shouldBe HttpStatusCode.OK
                        }
                        request(HttpMethod.Post, url, { setBody(body(plain)) }) {
                            status shouldBe HttpStatusCode.NotFound
                        }
                        request(HttpMethod.Post, url, { setBody(body(foreign)) }) {
                            status shouldBe HttpStatusCode.NotFound
                        }
                    }
                }
            }

            "$backend: a Ref of a type no repository stores loads the row its id names: an org-owned one (M2)" {
                val (acme, _) = orgPair
                val widget = seed(backend, acme, "via-plain-ref")
                val (codec, collection) = when (backend) {
                    ApmBackend.KARANGO -> kaDriver.codec to kaRepo.name
                    ApmBackend.MONKO -> moDriver.codec to moRepo.name
                }

                val holder = codec.awake<ApmPlainRefHolder>(mapOf("r" to "$collection/$widget")).shouldNotBeNull()
                val loaded: Any? = holder.r.resolve()

                loaded.shouldBeInstanceOf<OrgAware>()
            }

            "$backend: operatorIn loads a row of the route's org for an operator only (ULTRA-00386)" {
                val (acme, globex) = orgPair
                val acmeRow = seed(backend, acme, "acme-row")
                val globexRow = seed(backend, globex, "globex-row")
                val url = "${backend.prefix}/orgs/${globex._key}/load"

                apiApp {
                    // The operator, another org selected: the route's org, and only its rows
                    authenticate(isoToken(UserPermissions(isSuperUser = true, org = OrgId(acme._id)), OPERATOR_TYPE)) {
                        request(HttpMethod.Post, url, { setBody(body(globexRow)) }) {
                            status shouldBe HttpStatusCode.OK
                        }
                        request(HttpMethod.Post, url, { setBody(body(acmeRow)) }) {
                            status shouldBe HttpStatusCode.NotFound
                        }
                    }

                    // The same operator with the plain mapper: the guard lets it in, the mapper stays in its own org
                    authenticate(isoToken(UserPermissions(isSuperUser = true, org = OrgId(acme._id)), OPERATOR_TYPE)) {
                        request(HttpMethod.Post, "${backend.prefix}/orgs/${globex._key}/plain-load", {
                            setBody(body(globexRow))
                        }) {
                            status shouldBe HttpStatusCode.NotFound
                        }
                    }

                    // A super-user of another type, in that very org: operatorIn is null
                    val superInGlobex = UserPermissions(isSuperUser = true, org = OrgId(globex._id))

                    authenticate(isoToken(superInGlobex, TestUser.USER_TYPE)) {
                        request(HttpMethod.Post, url, { setBody(body(globexRow)) }) {
                            status shouldBe HttpStatusCode.NotFound
                        }
                    }
                }
            }
        }
    }
}

/** ULTRA-00386: a request body holding a Ref of an OrgAware type refuses the start. */
class ApmRefBodyRefusedE2eSpec : AppSpec<FunktorAllTestConfig>(apmRefBodyApp) {
    init {
        "a body with a Ref of an OrgAware type refuses the start" {
            startError() shouldContain "Route 'POST /e2e/apm/move': body 'ApmRefBody' carries org-owned (OrgAware) " +
                    "entities (widget: Ref<KaWidget>), but an entity in a request body is never org-checked"
        }
    }
}
