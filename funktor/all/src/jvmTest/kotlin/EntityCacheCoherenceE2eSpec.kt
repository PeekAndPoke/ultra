package io.peekandpoke.funktor

import com.mongodb.client.model.Filters
import io.kotest.matchers.shouldBe
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.peekandpoke.funktor.core.AppKontainers
import io.peekandpoke.funktor.core.funktorApp
import io.peekandpoke.funktor.core.kontainer
import io.peekandpoke.funktor.rest.ApiFeature
import io.peekandpoke.funktor.rest.ApiRoutes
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
import io.peekandpoke.ultra.kontainer.Kontainer
import io.peekandpoke.ultra.kontainer.kontainer
import io.peekandpoke.ultra.reflection.kType
import io.peekandpoke.ultra.remote.ApiResponse
import io.peekandpoke.ultra.security.jwt.JwtGenerator
import io.peekandpoke.ultra.security.jwt.JwtUserData
import io.peekandpoke.ultra.security.user.EmailAddress
import io.peekandpoke.ultra.security.user.UserId
import io.peekandpoke.ultra.security.user.UserPermissions
import io.peekandpoke.ultra.slumber.Codec
import io.peekandpoke.ultra.slumber.awake
import io.peekandpoke.ultra.slumber.slumber
import io.peekandpoke.ultra.vault.New
import io.peekandpoke.ultra.vault.Ref
import io.peekandpoke.ultra.vault.Stored
import io.peekandpoke.ultra.vault.VaultException
import kotlinx.coroutines.future.await
import org.bson.Document
import java.util.UUID

//  ULTRA-00372: a write or delete in a request is seen by a later Ref of the same request, on both backends  /////////

data class EcKaThing(val name: String)
data class EcMoThing(val name: String)

class EcKaThingsRepo(driver: KarangoDriver) :
    EntityRepository<EcKaThing>(name = "entity_cache_ka_things", storedType = kType(), driver = driver)

class EcMoThingsRepo(driver: MonkoDriver) :
    MonkoRepository<EcMoThing>(name = "entity_cache_mo_things", storedType = kType(), driver = driver)

enum class EcBackend { KARANGO, MONKO }

/**
 * What happens between two resolves of a Ref with the same id in one request: [first] and [second] are what each
 * resolve sees, a name or [EC_NOT_FOUND]. The thing is seeded as "seeded" before the request when [seeded].
 */
enum class EcOp(
    val first: String,
    val second: String,
    val seeded: Boolean = true,
    val karangoOnly: Boolean = false,
    val monkoOnly: Boolean = false,
) {
    /** `save(stored)` with a new name. */
    SAVE("seeded", "saved"),

    /** `insert(New(_key, value))` of an id a Ref found missing before. */
    INSERT_AFTER_MISS(EC_NOT_FOUND, "inserted", seeded = false),

    /** `remove("<repo>/<key>")`. */
    REMOVE_ID("seeded", EC_NOT_FOUND),

    /** `remove("<key>")`. */
    REMOVE_KEY("seeded", EC_NOT_FOUND),

    /** `remove(stored)`. */
    REMOVE_ENTITY("seeded", EC_NOT_FOUND),

    /** `remove(listOf(stored))`: Karango only, Monko has no bulk remove. */
    REMOVE_BULK("seeded", EC_NOT_FOUND, karangoOnly = true),

    /** `removeAll()`. */
    REMOVE_ALL("seeded", EC_NOT_FOUND),

    /** An insert under the seeded key fails: the cache keeps what is stored, not what was attempted. */
    FAILED_INSERT("seeded", "seeded"),

    /** Written behind the cache's back (another request, say), then read with `findById`: the read is newer. */
    READ_AFTER_OUTSIDE_WRITE("seeded", "outside"),

    /** Monko only: the driver's own `replaceExisting`, which the repository uses for legacy keys only. */
    DRIVER_REPLACE_EXISTING("seeded", "replaced", monkoOnly = true),

    /**
     * Monko only: a legacy document whose `_key` has a slash, read and saved. An id with more than one slash finds
     * nothing (ULTRA-00111), so neither may let a Ref find it through the cache.
     */
    LEGACY_SLASH_KEY(EC_NOT_FOUND, EC_NOT_FOUND, seeded = false, monkoOnly = true),
    ;

    fun runsOn(backend: EcBackend): Boolean = when (backend) {
        EcBackend.KARANGO -> !monkoOnly
        EcBackend.MONKO -> !karangoOnly
    }
}

const val EC_NOT_FOUND = "not found"

data class EcParams(val backend: String, val op: String, val key: String)

/** One backend inside one request: the repository, driver and codec of the request's kontainer. */
private class EcSide(kontainer: Kontainer, val backend: EcBackend) {
    val ka = kontainer.get(EcKaThingsRepo::class)
    val mo = kontainer.get(EcMoThingsRepo::class)
    val kaDriver = kontainer.get(KarangoDriver::class)
    val moDriver = kontainer.get(MonkoDriver::class)
    val name = if (backend == EcBackend.KARANGO) ka.name else mo.name
    val codec: Codec = if (backend == EcBackend.KARANGO) kaDriver.codec else moDriver.codec

    /** Resolves a fresh Ref to [id]: the name of the thing, or [EC_NOT_FOUND]. */
    suspend fun resolve(id: String): String {
        val ref = codec.awake<Ref<Any>>(id) ?: return "no ref"

        return try {
            when (val value = ref.resolve()) {
                is EcKaThing -> value.name
                is EcMoThing -> value.name
                else -> "unexpected $value"
            }
        } catch (e: VaultException) {
            EC_NOT_FOUND
        }
    }

    fun stored(key: String, name: String): Stored<*> = when (backend) {
        EcBackend.KARANGO -> Stored(value = EcKaThing(name), _id = "${ka.name}/$key", _key = key)
        EcBackend.MONKO -> Stored(value = EcMoThing(name), _id = "${mo.name}/$key", _key = key)
    }

    suspend fun insert(key: String, name: String) {
        when (backend) {
            EcBackend.KARANGO -> ka.insert(New(_key = key, value = EcKaThing(name)))
            EcBackend.MONKO -> mo.insert(New(_key = key, value = EcMoThing(name)))
        }
    }

    @Suppress("UNCHECKED_CAST")
    suspend fun run(op: EcOp, key: String): String {
        val id = "$name/$key"
        val first = resolve(id)

        when (op) {
            EcOp.SAVE -> when (backend) {
                EcBackend.KARANGO -> ka.save(stored(key, "saved") as Stored<EcKaThing>)
                EcBackend.MONKO -> mo.save(stored(key, "saved") as Stored<EcMoThing>)
            }

            EcOp.INSERT_AFTER_MISS -> insert(key, "inserted")

            EcOp.REMOVE_ID -> if (backend == EcBackend.KARANGO) ka.remove(id) else mo.remove(id)

            EcOp.REMOVE_KEY -> if (backend == EcBackend.KARANGO) ka.remove(key) else mo.remove(key)

            EcOp.REMOVE_ENTITY -> when (backend) {
                EcBackend.KARANGO -> ka.remove(stored(key, "seeded") as Stored<EcKaThing>)
                EcBackend.MONKO -> mo.remove(stored(key, "seeded") as Stored<EcMoThing>)
            }

            EcOp.REMOVE_BULK -> ka.remove(listOf(stored(key, "seeded") as Stored<EcKaThing>))

            EcOp.REMOVE_ALL -> if (backend == EcBackend.KARANGO) ka.removeAll() else mo.removeAll()

            EcOp.FAILED_INSERT -> runCatching { insert(key, "attempted") }
                .also { check(it.isFailure) { "the second insert under one key must fail" } }

            EcOp.READ_AFTER_OUTSIDE_WRITE -> {
                when (backend) {
                    EcBackend.KARANGO -> kaDriver.arangoDb.collection(ka.name)
                        .replaceDocument(key, kaDriver.codec.slumber(EcKaThing("outside"))).await()

                    EcBackend.MONKO -> moDriver.database.getCollection<Document>(mo.name).replaceOne(
                        Filters.eq("_id", key),
                        Document(moDriver.codec.slumber(EcMoThing("outside")) as Map<String, Any?>),
                    )
                }
                if (backend == EcBackend.KARANGO) ka.findById(key) else mo.findById(key)
            }

            EcOp.DRIVER_REPLACE_EXISTING ->
                moDriver.replaceExisting(mo.name, stored(key, "replaced") as Stored<EcMoThing>)

            EcOp.LEGACY_SLASH_KEY -> {
                val loaded = mo.find { filter(Filters.eq("_id", key)) }.toList().single()
                mo.save(loaded.modify { it.copy(name = "saved") })
            }
        }

        return "$first -> ${resolve(id)}"
    }
}

class EcApi : ApiRoutes("entity-cache-e2e", authFloor = { isSuperUser() }) {
    val run = route {
        get<EcParams, ApiResponse<String>>("/_/e2e/entity-cache/{backend}/{op}/{key}").handle { params ->
            val op = EcOp.valueOf(params.op)
            // A legacy key has a slash, which a path segment cannot carry
            val key = if (op == EcOp.LEGACY_SLASH_KEY) "legacy/${params.key}" else params.key

            ApiResponse.ok(EcSide(call.kontainer, EcBackend.valueOf(params.backend)).run(op, key))
        }
    }
}

class EcFeature : ApiFeature {
    private val api = EcApi()
    override val name = "entity-cache-e2e"
    override val description = "ULTRA-00372: a Ref resolved after a write in the same request sees the write"
    override fun getRouteGroups() = listOf(api)
}

private fun createEcBlueprint(config: FunktorAllTestConfig) = kontainer {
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

    singleton(EcFeature::class)
    dynamic(EcKaThingsRepo::class)
    dynamic(EcMoThingsRepo::class)
}

private val ecTestApp = funktorApp<FunktorAllTestConfig>(
    kontainers = { config -> AppKontainers(createEcBlueprint(config)) },
)

/**
 * ULTRA-00372: the entity cache of a request follows its writes on both backends. A Ref resolved before a save,
 * insert or remove and another Ref with the same id resolved after it, in the same request: the second sees the
 * write, or fails "not found" after a remove. A failed write leaves the cache as it was; a read refreshes it.
 */
class EntityCacheCoherenceE2eSpec : AppSpec<FunktorAllTestConfig>(ecTestApp) {

    private val kaThings by service(EcKaThingsRepo::class)
    private val moThings by service(EcMoThingsRepo::class)
    private val moDriver by service(MonkoDriver::class)
    private val jwt by service(JwtGenerator::class)

    private val superUser: String by lazy {
        jwt.createJwt(
            user = JwtUserData(
                id = UserId("ec-e2e"),
                desc = "ec e2e",
                type = TestUser.USER_TYPE,
                email = EmailAddress("ec-e2e@test.com"),
            ),
            permissions = UserPermissions(isSuperUser = true),
        )
    }

    /** Seeds the thing outside the request, so the request's cache starts empty. */
    private suspend fun seed(backend: EcBackend, op: EcOp, key: String) {
        when {
            op == EcOp.LEGACY_SLASH_KEY -> {
                // Written verbatim before keys were checked (ULTRA-00111): raw, through the driver
                @Suppress("UNCHECKED_CAST")
                val raw = moDriver.codec.slumber(EcMoThing("legacy")) as Map<String, Any?>
                moDriver.insertOne(moThings.name, Document(raw + ("_id" to "legacy/$key")))
            }

            !op.seeded -> Unit

            backend == EcBackend.KARANGO -> kaThings.insert(New(_key = key, value = EcKaThing("seeded")))

            else -> moThings.insert(New(_key = key, value = EcMoThing("seeded")))
        }
    }

    init {
        "a Ref resolved after a write in the same request sees the write (ULTRA-00372)" - {
            matrixTest2d<EcBackend, EcOp> {
                dim1(EcBackend.entries)
                dim2(EcOp.entries)

                case("on the backends the operation exists on", { backend, op -> op.runsOn(backend) }) { backend, op ->
                    "$backend / $op" {
                        val key = "ec-${UUID.randomUUID()}"
                        seed(backend, op, key)

                        apiApp {
                            authenticate(superUser) {
                                request(HttpMethod.Get, "/_/e2e/entity-cache/$backend/$op/$key") {
                                    status shouldBe HttpStatusCode.OK
                                    apiResponseData<String>() shouldBe "${op.first} -> ${op.second}"
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
