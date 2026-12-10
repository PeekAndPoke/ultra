package io.peekandpoke.funktor

import io.kotest.assertions.withClue
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import io.ktor.client.request.header
import io.ktor.client.request.setBody
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.peekandpoke.funktor.core.AppKontainers
import io.peekandpoke.funktor.core.funktorApp
import io.peekandpoke.funktor.core.kontainer
import io.peekandpoke.funktor.rest.ApiFeature
import io.peekandpoke.funktor.rest.ApiRoutes
import io.peekandpoke.funktor.rest.codec.RestCodec
import io.peekandpoke.funktor.rest.codec.SlumberRestCodec
import io.peekandpoke.funktor.testing.AppSpec
import io.peekandpoke.funktor.testing.matrixTest2d
import io.peekandpoke.karango.config.ArangoDbConfig
import io.peekandpoke.karango.karango
import io.peekandpoke.karango.vault.EntityRepository
import io.peekandpoke.karango.vault.KarangoDriver
import io.peekandpoke.monko.MongoDbConfig
import io.peekandpoke.monko.MonkoDriver
import io.peekandpoke.monko.MonkoRepository
import io.peekandpoke.monko.monko
import io.peekandpoke.ultra.kontainer.kontainer
import io.peekandpoke.ultra.reflection.kType
import io.peekandpoke.ultra.remote.ApiResponse
import io.peekandpoke.ultra.security.jwt.JwtUserData
import io.peekandpoke.ultra.security.user.EmailAddress
import io.peekandpoke.ultra.security.user.UserId
import io.peekandpoke.ultra.security.user.UserPermissions
import io.peekandpoke.ultra.slumber.awake
import io.peekandpoke.ultra.vault.Database
import io.peekandpoke.ultra.vault.New
import io.peekandpoke.ultra.vault.Ref
import io.peekandpoke.ultra.vault.Repository
import io.peekandpoke.ultra.vault.SharedRepoClassLookup
import io.peekandpoke.ultra.vault.VaultException
import java.util.UUID
import kotlin.reflect.full.declaredMemberFunctions
import kotlin.reflect.full.declaredMemberProperties
import kotlin.reflect.jvm.isAccessible

//  ULTRA-00377: refs with unknown collection prefixes, sent by a client, do not grow the shared lookup  ///////////////

data class RplKaThing(val name: String)
data class RplMoThing(val name: String)

class RplKaThingsRepo(driver: KarangoDriver) :
    EntityRepository<RplKaThing>(name = "ref_prefix_ka_things", storedType = kType(), driver = driver)

class RplMoThingsRepo(driver: MonkoDriver) :
    MonkoRepository<RplMoThing>(name = "ref_prefix_mo_things", storedType = kType(), driver = driver)

enum class RplBackend { KARANGO, MONKO }

/** Whether the known ref is resolved before or after the flood of unknown prefixes. */
enum class RplOrder { KNOWN_FIRST, UNKNOWN_FIRST }

/**
 * A request body of ref ids, as a client sends them. Ids, not `Ref`s: a body `Ref` refuses the start once an app has
 * org-owned repositories (ULTRA-00386); the handler awakes them with the same rest codec a body `Ref` goes through.
 */
data class RplBody(val refs: List<String>)

class RplApi : ApiRoutes("ref-prefix-lookup-e2e", authFloor = { isSuperUser() }) {
    /** Resolves every ref of the body and answers, per ref, what it found or the resolve error. */
    val resolve = route {
        post<RplBody, ApiResponse<List<String>>>("/_/e2e/ref-prefix-lookup").handle { body ->
            val codec = kontainer.get(RestCodec::class) as SlumberRestCodec

            ApiResponse.ok(
                body.refs.map { id ->
                    val ref = codec.awake<Ref<Any>>(id) ?: return@map "error: not a ref"

                    try {
                        "found: ${ref.resolve()}"
                    } catch (e: VaultException) {
                        "error: ${e.message}"
                    }
                }
            )
        }
    }
}

class RplFeature : ApiFeature {
    private val api = RplApi()
    override val name = "ref-prefix-lookup-e2e"
    override val description = "ULTRA-00377: unknown ref prefixes are not cached"
    override fun getRouteGroups() = listOf(api)
}

private fun createRplBlueprint(config: FunktorAllTestConfig) = kontainer {
    funktor(
        config = config,
        rest = { jwt() },
        logging = { useKarango() },
        cluster = { useKarango() },
        messaging = { useKarango() },
        saas = { useKarango() },
        auth = { useKarango() },
    )

    karango(config = ArangoDbConfig.forUnitTests)
    monko(config = MongoDbConfig.forUnitTests)

    module(TestUserModule)

    singleton(RplFeature::class)
    dynamic(RplKaThingsRepo::class)
    dynamic(RplMoThingsRepo::class)
}

private val rplTestApp = funktorApp<FunktorAllTestConfig>(
    kontainers = { config -> AppKontainers(createRplBlueprint(config)) },
)

/**
 * ULTRA-00377: a ref's collection prefix comes from the client. Resolving refs with many distinct unknown prefixes
 * through a real endpoint leaves the process-wide [SharedRepoClassLookup] at the names of registered repositories,
 * every unknown prefix gets the same answer as before, and a known prefix still resolves, on both backends.
 */
class RefPrefixLookupE2eSpec : AppSpec<FunktorAllTestConfig>(rplTestApp) {

    private val kaThings by service(RplKaThingsRepo::class)
    private val moThings by service(RplMoThingsRepo::class)
    private val database by service(Database::class)
    private val lookup by service(SharedRepoClassLookup::class)

    private val superUser: String by lazy {
        kontainer.sessionBackedToken(
            user = JwtUserData(
                id = UserId("rpl-e2e"),
                desc = "rpl e2e",
                type = TestUser.USER_TYPE,
                email = EmailAddress("rpl-e2e@test.com"),
            ),
            permissions = UserPermissions(isSuperUser = true),
        )
    }

    /** How many names the lookup holds: an internal of ultra/vault, so read by reflection. */
    private fun cachedNameCount(): Int = SharedRepoClassLookup::class.declaredMemberProperties
        .single { it.name == "cachedNameCount" }
        .apply { isAccessible = true }
        .getter.call(lookup) as Int

    /** Whether the lookup holds [name]: an internal of ultra/vault, so called by reflection. */
    private fun isNameCached(name: String): Boolean = SharedRepoClassLookup::class.declaredMemberFunctions
        .single { it.name == "isNameCached" }
        .apply { isAccessible = true }
        .call(lookup, name) as Boolean

    /** Posts the [ids] as refs and returns the endpoint's answer per ref. */
    private suspend fun resolve(ids: List<String>): List<String> {
        var answers: List<String>? = null
        val json = ids.joinToString(prefix = """{"refs":[""", postfix = "]}") { "\"$it\"" }

        apiApp {
            authenticate(superUser) {
                request(
                    HttpMethod.Post,
                    "/_/e2e/ref-prefix-lookup",
                    setup = {
                        setBody(json)
                        header(HttpHeaders.ContentType, "application/json")
                    },
                ) {
                    status shouldBe HttpStatusCode.OK
                    answers = apiResponseData<List<String>>()
                }
            }
        }

        return answers!!
    }

    init {
        "refs naming unknown collections leave the shared lookup at the registered names (ULTRA-00377)" - {
            matrixTest2d<RplBackend, RplOrder> {
                dim1(RplBackend.entries)
                dim2(RplOrder.entries)

                default("many distinct unknown prefixes in requests, and one known") { backend, order ->

                    "$backend / $order" {
                        val key = "k-${UUID.randomUUID()}"
                        val repo: Repository<*> = when (backend) {
                            RplBackend.KARANGO -> kaThings.also { it.insert(New(_key = key, value = RplKaThing(key))) }
                            RplBackend.MONKO -> moThings.also { it.insert(New(_key = key, value = RplMoThing(key))) }
                        }
                        val known = when (backend) {
                            RplBackend.KARANGO -> RplKaThing(key)
                            RplBackend.MONKO -> RplMoThing(key)
                        }

                        suspend fun resolveKnown() {
                            resolve(listOf("${repo.name}/$key")) shouldBe listOf("found: $known")
                            // The request's lookup is the one this spec reads: the known name is in it now
                            isNameCached(repo.name) shouldBe true
                        }

                        if (order == RplOrder.KNOWN_FIRST) resolveKnown()

                        val before = cachedNameCount()
                        val unknown = (1..5).map { (1..100).map { "rpl-unknown-${UUID.randomUUID()}" } }

                        unknown.forEach { prefixes ->
                            val answers = resolve(prefixes.map { "$it/k1" })

                            answers shouldBe prefixes.map {
                                "error: A ref id names the collection '$it', which has no repository"
                            }
                        }

                        withClue("no unknown prefix is cached") {
                            cachedNameCount() shouldBe before
                            unknown.flatten().count { isNameCached(it) } shouldBe 0
                        }

                        if (order == RplOrder.UNKNOWN_FIRST) resolveKnown()

                        cachedNameCount() shouldBeLessThanOrEqual database.getRepositories().size
                    }
                }
            }
        }
    }
}
