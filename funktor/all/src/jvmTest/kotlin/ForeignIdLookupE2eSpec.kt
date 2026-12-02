package io.peekandpoke.funktor

import com.mongodb.client.model.Filters
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.peekandpoke.funktor.core.AppKontainers
import io.peekandpoke.funktor.core.funktorApp
import io.peekandpoke.funktor.rest.ApiFeature
import io.peekandpoke.funktor.rest.ApiRoutes
import io.peekandpoke.funktor.testing.AppSpec
import io.peekandpoke.funktor.testing.matrixTest2d
import io.peekandpoke.karango.KarangoQueryException
import io.peekandpoke.karango.aql.DOCUMENT
import io.peekandpoke.karango.aql.FOR
import io.peekandpoke.karango.aql.INSERT
import io.peekandpoke.karango.aql.INTO
import io.peekandpoke.karango.aql.REMOVE
import io.peekandpoke.karango.aql.RETURN
import io.peekandpoke.karango.aql.UPSERT_REPLACE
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
import io.peekandpoke.ultra.vault.RemoveResult
import io.peekandpoke.ultra.vault.Repository
import io.peekandpoke.ultra.vault.Stored
import io.peekandpoke.ultra.vault.VaultException
import io.peekandpoke.ultra.vault.value
import org.bson.Document
import java.net.URLEncoder
import java.util.UUID

//  ULTRA-00111: an id naming another collection, or with several slashes, finds nothing on both backends  ////////////

data class FidKaThing(val name: String)
data class FidKaOther(val name: String)
data class FidMoThing(val name: String)
data class FidMoOther(val name: String)

class FidKaThingsRepo(driver: KarangoDriver) :
    EntityRepository<FidKaThing>(name = "foreign_ids_ka_things", storedType = kType(), driver = driver)

class FidKaOthersRepo(driver: KarangoDriver) :
    EntityRepository<FidKaOther>(name = "foreign_ids_ka_others", storedType = kType(), driver = driver)

class FidMoThingsRepo(driver: MonkoDriver) :
    MonkoRepository<FidMoThing>(name = "foreign_ids_mo_things", storedType = kType(), driver = driver)

class FidMoOthersRepo(driver: MonkoDriver) :
    MonkoRepository<FidMoOther>(name = "foreign_ids_mo_others", storedType = kType(), driver = driver)

enum class FidBackend { KARANGO, MONKO }

/** How the id handed to the things repository is shaped; [found] when it names a document of that repository. */
enum class FidShape(val found: Boolean) {
    /** `things/k`, k stored in things. */
    OWN_PREFIX(true),

    /** `k`, k stored in things. */
    BARE_KEY(true),

    /** `others/o`, o stored in others only. */
    FOREIGN_PREFIX(false),

    /** `others/k`, k stored in things only: stripping the prefix would find it. */
    FOREIGN_PREFIX_LOCAL_KEY(false),

    /** `things/k/x`: the segment after the first slash, k, is stored in things. */
    SEVERAL_SLASHES(false),
}

/** The writes that take an id or key from the caller; [accepted] when the write must succeed. */
enum class FidWrite(
    val accepted: Boolean = false,
    val karangoOnly: Boolean = false,
    val monkoOnly: Boolean = false,
    val seeded: Boolean = false,
) {
    /** `insert(key = "things/k/x", value)`. */
    INSERT_KEY_SEVERAL_SLASHES,

    /** `insert(New(_key = "a/k", value))`: a key is never an id. */
    INSERT_NEW_SLASH_KEY,

    /** `save(Stored(_id = "things/a/k", _key = "a/k"))`. */
    SAVE_SLASH_KEY,

    /** `batchInsert(New(_key = "a/k"))`: Karango only, Monko has no batch insert. */
    BATCH_INSERT_SLASH_KEY(karangoOnly = true),

    /** `insert(key = "others/k", value)`. */
    INSERT_KEY_FOREIGN_PREFIX,

    /** `insert(New(_id = "others/k", _key = "k"))`. */
    INSERT_NEW_FOREIGN_ID,

    /** `save(Stored(_id = "others/k", _key = "k"))`. */
    SAVE_FOREIGN_ID,

    /** `batchInsert(New(_id = "others/k", _key = "k"))`: Karango only. */
    BATCH_INSERT_FOREIGN_ID(karangoOnly = true),

    /** `batchInsertPairs("others/k" to value)`: Karango only. */
    BATCH_INSERT_PAIRS_FOREIGN_PREFIX(karangoOnly = true),

    /** `insert(key = "things/k", value)` is stored under the key k on both backends. */
    INSERT_KEY_OWN_PREFIX(accepted = true),

    /** `save(Stored(_id = "things/k", _key = "k"))` is stored under the key k on both backends. */
    SAVE_OWN_ID(accepted = true),

    /** `save(Stored(_id = "things/a", _key = "k"))`: the halves of the id do not match. */
    SAVE_MISMATCHED_ID,

    /** `save(Stored(_id = "k", _key = "k"))`: a bare `_id` is not an entity of this repository. */
    SAVE_BARE_ID,

    /** `save(Stored(_id = "things/", _key = ""))`: no key to address (Monko would upsert `_id ""`). */
    SAVE_EMPTY_KEY,

    /** `remove(Stored(_id = "things/a", _key = "k"))` with k stored: refused, k stays. */
    REMOVE_MISMATCHED_ID(seeded = true),

    /** `remove(Stored(_id = "things/a/k", _key = "a/k"))` with no such document: count 0 on both backends. */
    REMOVE_SLASH_KEY_MISSING,

    /** `insert(key = "things/", value)`: an id without a key is not an auto key. */
    INSERT_KEY_EMPTY,

    /** Monko's own `insert(key: String, value: T)`, positional, with `"things/k/x"`. */
    INSERT_POSITIONAL_SEVERAL_SLASHES(monkoOnly = true),

    /** Monko's own `insert(key: String, value: T)`, positional, with `"others/k"`. */
    INSERT_POSITIONAL_FOREIGN_PREFIX(monkoOnly = true),

    /** Monko's own `insert(key: String, value: T)`, positional, with `"things/k"`: stored under k. */
    INSERT_POSITIONAL_OWN_PREFIX(accepted = true, monkoOnly = true),
}

/** The Karango query builders that take an id or an entity with an id (Monko's query DSL has none). */
enum class FidDsl {
    /** `DOCUMENT(repo, id)`. */
    DOCUMENT_ONE,

    /** `DOCUMENT(repo, ids)`, i.e. `DOCUMENT(type, collection, ids)`. */
    DOCUMENT_MANY,

    /** `REMOVE(entity) IN repo`. */
    REMOVE_ENTITY,

    /** `INSERT(entity) INTO repo`. */
    INSERT_ENTITY,

    /** `UPSERT_REPLACE(entity) INTO repo`. */
    UPSERT_ENTITY,
}

/** A malformed ref id of the things repository, and the part its resolve error names (ULTRA-00374). */
enum class FidRefId(val problem: String) {
    /** `things/`. */
    EMPTY_KEY("has an empty key"),

    /** `things/k/x`, k stored in things. */
    SEVERAL_SLASHES("has a slash in its key"),

    /** `things//`. */
    DOUBLE_SLASH("has a slash in its key"),
}

/** A document holding a reference, as an entity would. */
data class FidRefHolder(val ref: Ref<Any>)

data class FidParams<T>(val id: Stored<T>)

class FidApi : ApiRoutes("foreign-ids-e2e", authFloor = { isSuperUser() }) {
    val kaGet = route {
        get<FidParams<FidKaThing>, ApiResponse<String>>("/_/e2e/foreign-ids/ka/{id}").handle {
            ApiResponse.ok(it.id._id)
        }
    }
    val moGet = route {
        get<FidParams<FidMoThing>, ApiResponse<String>>("/_/e2e/foreign-ids/mo/{id}").handle {
            ApiResponse.ok(it.id._id)
        }
    }
}

class FidFeature : ApiFeature {
    private val api = FidApi()
    override val name = "foreign-ids-e2e"
    override val description = "ULTRA-00111: id lookups refuse foreign and malformed ids"
    override fun getRouteGroups() = listOf(api)
}

private fun createFidBlueprint(config: FunktorAllTestConfig) = kontainer {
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

    singleton(FidFeature::class)
    dynamic(FidKaThingsRepo::class)
    dynamic(FidKaOthersRepo::class)
    dynamic(FidMoThingsRepo::class)
    dynamic(FidMoOthersRepo::class)
}

private val fidTestApp = funktorApp<FunktorAllTestConfig>(
    kontainers = { config -> AppKontainers(createFidBlueprint(config)) },
)

/**
 * ULTRA-00111: both backends agree on every id lookup. An id whose collection prefix names another repository, or that
 * has more than one slash, finds nothing (findById, findByIds, remove, the Stored route param); a write given a key
 * with a slash, or an id with several or of another collection, throws [IllegalArgumentException], and so does a
 * Karango query builder. Refs resolve in the collection their prefix names, so a foreign prefix there is a reference
 * to that collection.
 */
class ForeignIdLookupE2eSpec : AppSpec<FunktorAllTestConfig>(fidTestApp) {

    private val kaThings by service(FidKaThingsRepo::class)
    private val kaOthers by service(FidKaOthersRepo::class)
    private val moThings by service(FidMoThingsRepo::class)
    private val moOthers by service(FidMoOthersRepo::class)
    private val kaDriver by service(KarangoDriver::class)
    private val moDriver by service(MonkoDriver::class)
    private val jwt by service(JwtGenerator::class)

    private val superUser: String by lazy {
        jwt.createJwt(
            user = JwtUserData(
                id = UserId("fid-e2e"),
                desc = "fid e2e",
                type = TestUser.USER_TYPE,
                email = EmailAddress("fid-e2e@test.com"),
            ),
            permissions = UserPermissions(isSuperUser = true),
        )
    }

    /** One backend, seen through the operations the cases need. */
    private inner class Side(val backend: FidBackend) {
        val things: Repository<*> = if (backend == FidBackend.KARANGO) kaThings else moThings
        val others: Repository<*> = if (backend == FidBackend.KARANGO) kaOthers else moOthers
        val codec: Codec = if (backend == FidBackend.KARANGO) kaDriver.codec else moDriver.codec
        val route = if (backend == FidBackend.KARANGO) "/_/e2e/foreign-ids/ka" else "/_/e2e/foreign-ids/mo"

        suspend fun putThing(key: String, name: String): Stored<*> = when (backend) {
            FidBackend.KARANGO -> kaThings.insert(New(_key = key, value = FidKaThing(name)))
            FidBackend.MONKO -> moThings.insert(New(_key = key, value = FidMoThing(name)))
        }

        suspend fun putOther(key: String, name: String): Stored<*> = when (backend) {
            FidBackend.KARANGO -> kaOthers.insert(New(_key = key, value = FidKaOther(name)))
            FidBackend.MONKO -> moOthers.insert(New(_key = key, value = FidMoOther(name)))
        }

        /** Removes a Stored of the things repository with the given [id] and [key]. */
        suspend fun removeEntity(id: String, key: String): RemoveResult = when (backend) {
            FidBackend.KARANGO -> kaThings.remove(Stored(value = FidKaThing("local"), _id = id, _key = key))
            FidBackend.MONKO -> moThings.remove(Stored(value = FidMoThing("local"), _id = id, _key = key))
        }

        suspend fun insertWithKey(key: String, name: String): Stored<*> = when (backend) {
            FidBackend.KARANGO -> kaThings.insert(key = key, new = FidKaThing(name))
            FidBackend.MONKO -> moThings.insert(key = key, new = FidMoThing(name))
        }

        suspend fun saveStored(id: String, key: String, name: String): Stored<*> = when (backend) {
            FidBackend.KARANGO -> kaThings.save(Stored(value = FidKaThing(name), _id = id, _key = key))
            FidBackend.MONKO -> moThings.save(Stored(value = FidMoThing(name), _id = id, _key = key))
        }

        suspend fun countNamed(name: String): Int =
            things.findAll().toList().count { it.value.toString().contains(name) }
    }

    /** The fixture of one case: a document in things and one in others, under keys no other case uses. */
    private inner class Fixture(val side: Side, val shape: FidShape) {
        val localKey = "k-${UUID.randomUUID()}"
        val otherKey = "o-${UUID.randomUUID()}"

        val id = when (shape) {
            FidShape.OWN_PREFIX -> "${side.things.name}/$localKey"
            FidShape.BARE_KEY -> localKey
            FidShape.FOREIGN_PREFIX -> "${side.others.name}/$otherKey"
            FidShape.FOREIGN_PREFIX_LOCAL_KEY -> "${side.others.name}/$localKey"
            FidShape.SEVERAL_SLASHES -> "${side.things.name}/$localKey/x"
        }

        suspend fun seed() {
            side.putThing(localKey, "local $localKey")
            side.putOther(otherKey, "other $otherKey")
        }

        /** The local document is still there exactly when [stillThere], and the other one always is. */
        suspend fun assertRemaining(stillThere: Boolean) {
            withClue("the local document is still there") {
                (side.things.findById(localKey) != null) shouldBe stillThere
            }
            withClue("the document of the other repository is untouched") {
                side.others.findById(otherKey).shouldNotBeNull()
            }
        }
    }

    private fun encode(id: String): String = URLEncoder.encode(id, Charsets.UTF_8)

    init {
        "an id lookup finds a document only when the id names it in this repository (ULTRA-00111)" - {
            matrixTest2d<FidBackend, FidShape> {
                dim1(FidBackend.entries)
                dim2(FidShape.entries)

                default("findById, findByIds, remove, the Stored route param and refs agree") { backend, shape ->
                    val side = Side(backend)

                    "$backend / $shape: findById" {
                        val fx = Fixture(side, shape).apply { seed() }

                        val found = side.things.findById(fx.id)

                        if (shape.found) {
                            found.shouldNotBeNull()._id shouldBe "${side.things.name}/${fx.localKey}"
                        } else {
                            found.shouldBeNull()
                        }
                    }

                    if (backend == FidBackend.KARANGO) {
                        "$backend / $shape: findByIds (Karango only: Monko has none)" {
                            val fx = Fixture(side, shape).apply { seed() }

                            val found = kaThings.findByIds(listOf(fx.id)).toList()

                            found.map { it._id } shouldBe when (shape.found) {
                                true -> listOf("${side.things.name}/${fx.localKey}")
                                false -> emptyList()
                            }
                        }
                    }

                    "$backend / $shape: the Stored route param" {
                        val fx = Fixture(side, shape).apply { seed() }

                        apiApp {
                            authenticate(superUser) {
                                request(HttpMethod.Get, "${side.route}/${encode(fx.id)}") {
                                    if (shape.found) {
                                        status shouldBe HttpStatusCode.OK
                                        apiResponseData<String>() shouldBe "${side.things.name}/${fx.localKey}"
                                    } else {
                                        status shouldBe HttpStatusCode.NotFound
                                    }
                                }
                            }
                        }
                    }

                    "$backend / $shape: remove(idOrKey)" {
                        val fx = Fixture(side, shape).apply { seed() }

                        if (shape == FidShape.SEVERAL_SLASHES) {
                            shouldThrow<IllegalArgumentException> { side.things.remove(fx.id) }
                        } else {
                            side.things.remove(fx.id).count shouldBe (if (shape.found) 1L else 0L)
                        }

                        fx.assertRemaining(stillThere = !shape.found)
                    }

                    "$backend / $shape: remove(entity)" {
                        val fx = Fixture(side, shape).apply { seed() }
                        // The entity's _key is the local one: only its _id says which collection it belongs to.
                        // Only "<this repo>/<_key>" is an entity of this repository; anything else is refused.
                        val removable = shape == FidShape.OWN_PREFIX

                        if (removable) {
                            side.removeEntity(fx.id, fx.localKey).count shouldBe 1L
                        } else {
                            shouldThrow<IllegalArgumentException> { side.removeEntity(fx.id, fx.localKey) }
                        }

                        fx.assertRemaining(stillThere = !removable)
                    }

                    "$backend / $shape: a Ref resolves in the collection its prefix names" {
                        val fx = Fixture(side, shape).apply { seed() }
                        val ref = side.codec.awake<Ref<Any>>(fx.id).shouldNotBeNull()

                        when (shape) {
                            FidShape.OWN_PREFIX -> ref.resolve().toString() shouldBe
                                    side.things.findById(fx.localKey)!!.value.toString()

                            FidShape.FOREIGN_PREFIX -> ref.resolve().toString() shouldBe
                                    side.others.findById(fx.otherKey)!!.value.toString()

                            // A bare key names no collection; others/k and things/k/x name no document
                            FidShape.BARE_KEY,
                            FidShape.FOREIGN_PREFIX_LOCAL_KEY,
                            FidShape.SEVERAL_SLASHES -> shouldThrow<VaultException> { ref.resolve() }
                        }
                    }
                }
            }
        }

        "a ref with a malformed id says which part is wrong, without the key (ULTRA-00374)" - {
            matrixTest2d<FidBackend, FidRefId> {
                dim1(FidBackend.entries)
                dim2(FidRefId.entries)

                default("resolve throws a VaultException naming the collection and the problem") { backend, shape ->
                    val side = Side(backend)

                    "$backend / $shape" {
                        val fx = Fixture(side, FidShape.OWN_PREFIX).apply { seed() }
                        val id = when (shape) {
                            FidRefId.EMPTY_KEY -> "${side.things.name}/"
                            FidRefId.SEVERAL_SLASHES -> "${side.things.name}/${fx.localKey}/x"
                            FidRefId.DOUBLE_SLASH -> "${side.things.name}//"
                        }

                        val holder = side.codec.awake<FidRefHolder>(mapOf("ref" to id)).shouldNotBeNull()
                        val ex = shouldThrow<VaultException> { holder.ref.resolve() }

                        ex.message shouldBe "A ref id of the collection '${side.things.name}' ${shape.problem}"
                        // Only this shape carries the stored key in its id
                        if (shape == FidRefId.SEVERAL_SLASHES) {
                            ex.message.shouldNotBeNull() shouldNotContain fx.localKey
                        }
                    }
                }
            }
        }

        "a write given a key with a slash, or an id with several, is refused (ULTRA-00111)" - {
            matrixTest2d<FidBackend, FidWrite> {
                dim1(FidBackend.entries)
                dim2(FidWrite.entries)

                default("throws IllegalArgumentException and writes nothing") { backend, write ->
                    // Monko repositories have no batch insert
                    if (backend == FidBackend.MONKO && write.karangoOnly) return@default
                    if (backend == FidBackend.KARANGO && write.monkoOnly) return@default

                    val side = Side(backend)

                    "$backend / $write" {
                        val key = "k-${UUID.randomUUID()}"
                        val name = "write $key"

                        if (write.seeded) side.putThing(key, name)

                        when (write) {
                            FidWrite.INSERT_KEY_SEVERAL_SLASHES -> shouldThrow<IllegalArgumentException> {
                                side.insertWithKey("${side.things.name}/$key/x", name)
                            }

                            FidWrite.INSERT_NEW_SLASH_KEY -> shouldThrow<IllegalArgumentException> {
                                side.putThing("a/$key", name)
                            }

                            FidWrite.SAVE_SLASH_KEY -> shouldThrow<IllegalArgumentException> {
                                side.saveStored(id = "${side.things.name}/a/$key", key = "a/$key", name = name)
                            }

                            FidWrite.BATCH_INSERT_SLASH_KEY -> shouldThrow<IllegalArgumentException> {
                                kaThings.batchInsert(listOf(New(_key = "a/$key", value = FidKaThing(name))))
                            }

                            FidWrite.INSERT_KEY_FOREIGN_PREFIX -> shouldThrow<IllegalArgumentException> {
                                side.insertWithKey("${side.others.name}/$key", name)
                            }

                            FidWrite.INSERT_NEW_FOREIGN_ID -> shouldThrow<IllegalArgumentException> {
                                when (backend) {
                                    FidBackend.KARANGO -> kaThings.insert(
                                        New(_id = "${side.others.name}/$key", _key = key, value = FidKaThing(name))
                                    )

                                    FidBackend.MONKO -> moThings.insert(
                                        New(_id = "${side.others.name}/$key", _key = key, value = FidMoThing(name))
                                    )
                                }
                            }

                            FidWrite.SAVE_FOREIGN_ID -> shouldThrow<IllegalArgumentException> {
                                side.saveStored(id = "${side.others.name}/$key", key = key, name = name)
                            }

                            FidWrite.BATCH_INSERT_FOREIGN_ID -> shouldThrow<IllegalArgumentException> {
                                kaThings.batchInsert(
                                    listOf(New(_id = "${side.others.name}/$key", _key = key, value = FidKaThing(name)))
                                )
                            }

                            FidWrite.BATCH_INSERT_PAIRS_FOREIGN_PREFIX -> shouldThrow<IllegalArgumentException> {
                                kaThings.batchInsertPairs(listOf("${side.others.name}/$key" to FidKaThing(name)))
                            }

                            FidWrite.INSERT_KEY_OWN_PREFIX -> {
                                val stored = side.insertWithKey("${side.things.name}/$key", name)

                                stored._key shouldBe key
                                stored._id shouldBe "${side.things.name}/$key"
                                side.things.findById(key).shouldNotBeNull()
                            }

                            FidWrite.SAVE_MISMATCHED_ID -> shouldThrow<IllegalArgumentException> {
                                side.saveStored(id = "${side.things.name}/a", key = key, name = name)
                            }

                            FidWrite.SAVE_BARE_ID -> shouldThrow<IllegalArgumentException> {
                                side.saveStored(id = key, key = key, name = name)
                            }

                            FidWrite.SAVE_EMPTY_KEY -> shouldThrow<IllegalArgumentException> {
                                side.saveStored(id = "${side.things.name}/", key = "", name = name)
                            }

                            FidWrite.REMOVE_SLASH_KEY_MISSING ->
                                side.removeEntity(id = "${side.things.name}/a/$key", key = "a/$key").count shouldBe 0L

                            FidWrite.REMOVE_MISMATCHED_ID -> shouldThrow<IllegalArgumentException> {
                                side.removeEntity(id = "${side.things.name}/a", key = key)
                            }

                            FidWrite.INSERT_KEY_EMPTY -> shouldThrow<IllegalArgumentException> {
                                side.insertWithKey("${side.things.name}/", name)
                            }

                            FidWrite.INSERT_POSITIONAL_SEVERAL_SLASHES -> shouldThrow<IllegalArgumentException> {
                                moThings.insert("${side.things.name}/$key/x", FidMoThing(name))
                            }

                            FidWrite.INSERT_POSITIONAL_FOREIGN_PREFIX -> shouldThrow<IllegalArgumentException> {
                                moThings.insert("${side.others.name}/$key", FidMoThing(name))
                            }

                            FidWrite.INSERT_POSITIONAL_OWN_PREFIX -> {
                                moThings.insert("${side.things.name}/$key", FidMoThing(name))._key shouldBe key
                                side.things.findById(key).shouldNotBeNull()
                            }

                            FidWrite.SAVE_OWN_ID -> {
                                side.saveStored(id = "${side.things.name}/$key", key = key, name = name)

                                side.things.findById(key).shouldNotBeNull()
                            }
                        }

                        side.countNamed(name) shouldBe (if (write.accepted || write.seeded) 1 else 0)

                        withClue("nothing was written to the other repository either") {
                            side.others.findById(key).shouldBeNull()
                        }
                    }
                }
            }
        }

        "a legacy Monko document with a slash in its _id is saved and removed through its Stored (ULTRA-00111)" {
            // Written verbatim by insert(key, value) before keys were checked: raw, through the driver
            val key = "legacy/${UUID.randomUUID()}"

            @Suppress("UNCHECKED_CAST")
            val raw = moDriver.codec.slumber(FidMoThing("legacy $key")) as Map<String, Any?>
            moDriver.insertOne(moThings.name, Document(raw + ("_id" to key)))

            val loaded = moThings.find { filter(Filters.eq("_id", key)) }.toList().single()
            loaded._id shouldBe "${moThings.name}/$key"
            loaded._key shouldBe key

            withClue("not found by id: an id has at most one slash") {
                moThings.findById(loaded._id).shouldBeNull()
            }

            moThings.save(loaded.modify { it.copy(name = "saved $key") })

            withClue("save updated it in place") {
                moThings.find { filter(Filters.eq("_id", key)) }.toList().map { it.value.name } shouldBe
                        listOf("saved $key")
            }

            withClue("save never creates a new document with a slash in its key") {
                val stray = "legacy/${UUID.randomUUID()}"
                shouldThrow<IllegalArgumentException> {
                    moThings.save(Stored(value = FidMoThing("stray"), _id = "${moThings.name}/$stray", _key = stray))
                }
                moThings.find { filter(Filters.eq("_id", stray)) }.toList().shouldBeEmpty()
            }

            moThings.remove(loaded).count shouldBe 1L

            withClue("remove removed it") {
                moThings.find { filter(Filters.eq("_id", key)) }.toList().shouldBeEmpty()
            }
        }

        "a Karango query builder refuses a stored entity with a slash in its key, or no key (ULTRA-00111)" - {
            val key = "k-${UUID.randomUUID()}"
            val slashKey = Stored(value = FidKaThing("dsl"), _id = "${kaThings.name}/a/$key", _key = "a/$key")
            val emptyKey = Stored(value = FidKaThing("dsl"), _id = "${kaThings.name}/", _key = "")

            listOf("a slash in the key" to slashKey, "no key" to emptyKey).forEach { (what, entity) ->
                "INSERT INTO, $what" {
                    shouldThrow<IllegalArgumentException> { kaThings.queryList { INSERT(entity) INTO kaThings } }
                }

                "UPSERT INTO, $what" {
                    shouldThrow<IllegalArgumentException> { kaThings.queryList { UPSERT_REPLACE(entity) INTO kaThings } }
                }

                "REMOVE IN, $what" {
                    shouldThrow<IllegalArgumentException> { kaThings.queryList { REMOVE(entity) IN kaThings } }
                }
            }
        }

        "a Karango query builder given an id of another collection, or with several slashes, throws (ULTRA-00111)" - {
            matrixTest2d<FidDsl, FidShape> {
                dim1(FidDsl.entries)
                dim2(FidShape.entries)

                default("as the query is built, and touches nothing") { dsl, shape ->
                    "$dsl / $shape" {
                        val fx = Fixture(Side(FidBackend.KARANGO), shape).apply { seed() }
                        val entity = Stored(value = FidKaThing("dsl ${fx.localKey}"), _id = fx.id, _key = fx.localKey)

                        // An own id names things/k; so does a bare key given as an id to DOCUMENT. An entity written
                        // INTO or removed IN a repository must be one of it: its _id is "<repo>/<_key>", a bare _id is
                        // refused.
                        val accepted = shape == FidShape.OWN_PREFIX ||
                                (shape == FidShape.BARE_KEY && (dsl == FidDsl.DOCUMENT_ONE || dsl == FidDsl.DOCUMENT_MANY))

                        val run: suspend () -> Any? = when (dsl) {
                            FidDsl.DOCUMENT_ONE -> {
                                { kaThings.queryFirst { RETURN(DOCUMENT(kaThings, fx.id)) } }
                            }

                            FidDsl.DOCUMENT_MANY -> {
                                { kaThings.queryList { FOR(DOCUMENT(kaThings, listOf(fx.id))) { d -> RETURN(d) } } }
                            }

                            FidDsl.REMOVE_ENTITY -> {
                                { kaThings.queryList { REMOVE(entity) IN kaThings } }
                            }

                            FidDsl.INSERT_ENTITY -> {
                                { kaThings.queryList { INSERT(entity) INTO kaThings } }
                            }

                            FidDsl.UPSERT_ENTITY -> {
                                { kaThings.queryList { UPSERT_REPLACE(entity) INTO kaThings } }
                            }
                        }

                        when {
                            !accepted -> shouldThrow<IllegalArgumentException> { run() }

                            // Inserting a key that exists fails in Arango (1210), past the builder
                            dsl == FidDsl.INSERT_ENTITY -> shouldThrow<KarangoQueryException> { run() }

                            else -> run()
                        }

                        withClue("the local document is there, unless an accepted REMOVE removed it") {
                            (kaThings.findById(fx.localKey) != null) shouldBe !(accepted && dsl == FidDsl.REMOVE_ENTITY)
                        }
                        withClue("the document of the other repository is untouched") {
                            kaOthers.findById(fx.otherKey).shouldNotBeNull()
                        }
                    }
                }
            }
        }
    }
}
