package io.peekandpoke.funktor

import com.mongodb.client.model.Filters
import com.mongodb.client.model.FindOneAndReplaceOptions
import io.kotest.matchers.collections.shouldBeIn
import io.kotest.matchers.collections.shouldNotContain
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
import io.peekandpoke.karango.aql.FOR
import io.peekandpoke.karango.aql.IN
import io.peekandpoke.karango.aql.REMOVE
import io.peekandpoke.karango.KarangoCursor
import io.peekandpoke.karango.config.ArangoDbConfig
import io.peekandpoke.karango.karango
import io.peekandpoke.karango.vault.EntityRepository
import io.peekandpoke.karango.vault.KarangoDriver
import io.peekandpoke.karango.vault.KarangoIndexBuilder
import io.peekandpoke.karango.vault._id
import io.peekandpoke.monko.MongoDbConfig
import io.peekandpoke.monko.MonkoDriver
import io.peekandpoke.monko.MonkoIndexBuilder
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
import io.peekandpoke.ultra.vault.Repository
import io.peekandpoke.ultra.vault.Repository.Hooks
import io.peekandpoke.ultra.vault.Storable
import io.peekandpoke.ultra.vault.Stored
import io.peekandpoke.ultra.vault.Vault
import io.peekandpoke.ultra.vault.VaultException
import io.peekandpoke.ultra.vault.cache
import io.peekandpoke.ultra.vault.profiling.NullQueryProfiler
import io.peekandpoke.ultra.vault.profiling.QueryProfiler
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withTimeout
import org.bson.Document
import org.bson.types.ObjectId
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

//  ULTRA-00372: a write or delete in a request is seen by a later Ref of the same request, on both backends  /////////

data class EcKaThing(val name: String)
data class EcMoThing(val name: String)

@Vault
data class EcKaUnique(val name: String)

@Vault
data class EcMoUnique(val name: String)

/** Renames a thing saved as "hook me" to "hooked": the cache must hold what the hook made of it. */
class EcKaHook : Hooks.OnBeforeSave<EcKaThing> {
    @Suppress("UNCHECKED_CAST")
    override fun <X : EcKaThing> onBeforeSave(repo: Repository<EcKaThing>, storable: Storable<EcKaThing>): Storable<X> =
        storable.modify { if (it.name == "hook me") it.copy(name = "hooked") else it } as Storable<X>
}

/** As [EcKaHook]. */
class EcMoHook : Hooks.OnBeforeSave<EcMoThing> {
    @Suppress("UNCHECKED_CAST")
    override fun <X : EcMoThing> onBeforeSave(repo: Repository<EcMoThing>, storable: Storable<EcMoThing>): Storable<X> =
        storable.modify { if (it.name == "hook me") it.copy(name = "hooked") else it } as Storable<X>
}

class EcKaThingsRepo(driver: KarangoDriver) : EntityRepository<EcKaThing>(
    name = "entity_cache_ka_things", storedType = kType(), driver = driver, hooks = Hooks.of(EcKaHook()),
)

class EcMoThingsRepo(driver: MonkoDriver) : MonkoRepository<EcMoThing>(
    name = "entity_cache_mo_things", storedType = kType(), driver = driver, hooks = Hooks.of(EcMoHook()),
)

/** Another Monko collection: an `_id` of it handed to a write of the things collection. */
class EcMoOthersRepo(driver: MonkoDriver) :
    MonkoRepository<EcMoThing>(name = "entity_cache_mo_others", storedType = kType(), driver = driver)

class EcKaUniqueRepo(driver: KarangoDriver) :
    EntityRepository<EcKaUnique>(name = "entity_cache_ka_unique", storedType = kType(), driver = driver) {
    override fun KarangoIndexBuilder<EcKaUnique>.buildIndexes() {
        persistentIndex {
            field { this.name }
            options { unique(true) }
        }
    }
}

class EcMoUniqueRepo(driver: MonkoDriver) :
    MonkoRepository<EcMoUnique>(name = "entity_cache_mo_unique", storedType = kType(), driver = driver) {
    override fun MonkoIndexBuilder<EcMoUnique>.buildIndexes() {
        uniqueIndex { field { it.property<String>("name") } }
    }
}

/** A collection that is never created: every query on it fails. Not registered, so nothing ensures it. */
class EcKaMissingRepo(driver: KarangoDriver) :
    EntityRepository<EcKaThing>(name = "entity_cache_ka_missing", storedType = kType(), driver = driver)

/** A collection name the server refuses (`$`): every write to it fails. Not registered. */
class EcMoBadNameRepo(driver: MonkoDriver) :
    MonkoRepository<EcMoThing>(name = "entity_cache_mo_bad\$name", storedType = kType(), driver = driver)

/**
 * Holds a reading thread right after it decoded the armed document and before the driver puts it into the cache, so
 * that a remove runs in between, deterministically.
 */
class EcGate {
    private val armedKey = AtomicReference<String?>(null)
    private val armedQuery = AtomicBoolean(false)
    private var entered = CompletableDeferred<Unit>()
    private var release = CountDownLatch(1)
    private var released = CompletableDeferred<Unit>()

    /** Arms the gate for the next decoding of the document [key]. */
    fun arm(key: String) {
        reset()
        armedKey.set(key)
    }

    /** Arms the gate for the next query: it holds after the server replied, before the cursor is made. */
    fun armQuery() {
        reset()
        armedQuery.set(true)
    }

    private fun reset() {
        entered = CompletableDeferred()
        release = CountDownLatch(1)
        released = CompletableDeferred()
    }

    /** Waits until a reader holds at the gate. */
    suspend fun awaitReader() = withTimeout(10_000) { entered.await() }

    /** Lets the reader go on. */
    fun open() {
        release.countDown()
        released.complete(Unit)
    }

    /** Called when a query's server reply arrived: holds the query once, while armed for it. */
    suspend fun passingQuery() {
        if (armedQuery.compareAndSet(true, false)) {
            entered.complete(Unit)
            withTimeout(10_000) { released.await() }
        }
    }

    /** Called with every decoded document: holds the thread once, for the armed key. */
    fun passing(decoded: Any?) {
        val key = (decoded as? Stored<*>)?._key ?: return
        val armed = armedKey.get()

        // compareAndSet compares by identity: hand it the armed instance, once its value matched
        if (armed == key && armedKey.compareAndSet(armed, null)) {
            entered.complete(Unit)
            check(release.await(10, TimeUnit.SECONDS)) { "the gate was never opened" }
        }
    }
}

/** A profiler that records nothing and passes every query reply and decoded document through [EcGate]. */
class EcGatedProfiler(private val gate: EcGate) : QueryProfiler by NullQueryProfiler {

    private val entry = object : QueryProfiler.Entry by QueryProfiler.Entry.Null {
        override val measureQuery = object : QueryProfiler.StopWatch by QueryProfiler.StopWatch.Null {
            override suspend fun <T> async(block: suspend () -> T): T = block().also { gate.passingQuery() }
        }

        override val measureDeserializer = object : QueryProfiler.StopWatch by QueryProfiler.StopWatch.Null {
            override fun <T> invoke(block: () -> T): T = block().also { gate.passing(it) }
        }
    }

    override suspend fun <R> profile(
        connection: String,
        queryLanguage: String,
        query: String,
        block: suspend (QueryProfiler.Entry) -> R,
    ): R = block(entry)
}

enum class EcBackend { KARANGO, MONKO }

const val EC_NOT_FOUND = "not found"

/**
 * What happens between two resolves of a Ref in one request: [first] and [second] are what each sees, a name or
 * [EC_NOT_FOUND]. The thing is seeded as "seeded" before the request when [seeded].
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

    /** A before-save hook changes the saved value: the cache holds the hooked value. */
    SAVE_WITH_HOOK("seeded", "hooked"),

    /** `insert(New(_key, value))` of an id a Ref found missing before. */
    INSERT_AFTER_MISS(EC_NOT_FOUND, "inserted", seeded = false),

    /**
     * `insert(value)` without a key (Monko: an ObjectId), then a write behind the cache's back: the Ref to
     * `"<repo>/<generated key>"` still sees the insert, so the insert was cached under exactly that id.
     */
    INSERT_AUTO_KEY(EC_NOT_FOUND, "inserted", seeded = false),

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

    /** A `findById` that read the document before a remove puts it after the remove: the remove wins. */
    REMOVE_DURING_FIND("seeded", EC_NOT_FOUND),

    /** As [REMOVE_DURING_FIND], with a Ref resolving: it sees "not found", and so does the next one. */
    REMOVE_DURING_REF(EC_NOT_FOUND, EC_NOT_FOUND),

    /**
     * Karango: a `findById` whose server reply arrived before a remove, and whose cursor is made after it, does not
     * put the removed document back: the mark is taken before the query is sent.
     */
    REMOVE_DURING_QUERY("seeded", EC_NOT_FOUND, karangoOnly = true),

    /**
     * Karango: a cursor read before a newer read (after a write behind the cache's back) and collected after it does
     * not overwrite the newer read.
     */
    OLDER_READ_COLLECTED_LATER("seeded", "outside", karangoOnly = true),

    /**
     * Karango: a cursor read before the document was deleted behind the cache's back, collected after a Ref found
     * nothing: the Ref's "not found" is the newer read and stays.
     */
    OLDER_READ_AFTER_EXTERNAL_DELETE(EC_NOT_FOUND, EC_NOT_FOUND, karangoOnly = true),

    /** `cache()` of a cursor whose query was sent before a remove does not put the removed document back. */
    CACHE_AFTER_REMOVE("seeded", EC_NOT_FOUND),

    /** Karango: a cursor sent before a remove and collected after it does not put the removed document back. */
    REMOVE_BETWEEN_FIND_AND_COLLECT("seeded", EC_NOT_FOUND, karangoOnly = true),

    /**
     * Karango: a raw AQL REMOVE whose OLD documents come back as `Stored` (through `find`) puts them: the cache does
     * not know the query removed them. Documented, pinned here.
     */
    RAW_REMOVE_THROUGH_FIND("seeded", "seeded", karangoOnly = true),

    /**
     * `removeAll()` of a collection that fails, after a write behind the cache's back: the cache is cleared anyway, so
     * the Ref reads the database.
     */
    REMOVE_ALL_FAILS("seeded", "outside"),

    /** As [REMOVE_ALL_FAILS] with Karango's bulk remove. */
    REMOVE_BULK_FAILS("seeded", "outside", karangoOnly = true),

    /** An insert under the seeded key fails: the cache keeps what is stored, not what was attempted. */
    FAILED_INSERT("seeded", "seeded"),

    /** A save that breaks a unique index fails: nothing is cached. Runs on the unique repositories. */
    FAILED_SAVE("first", "first", seeded = false),

    /** Written behind the cache's back (another request, say), then read with `findById`: the read is newer. */
    READ_AFTER_OUTSIDE_WRITE("seeded", "outside"),

    /** Monko only: the driver's own `replaceExisting`, which the repository uses for legacy keys only. */
    DRIVER_REPLACE_EXISTING("seeded", "replaced", monkoOnly = true),

    /**
     * Monko only: the driver's `replaceOne` into the things collection, given an `_id` of the others collection. The
     * document written is things/key, and only that id is cached.
     */
    DRIVER_REPLACE_FOREIGN_ID("seeded", "replaced | others: $EC_NOT_FOUND", monkoOnly = true),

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

data class EcParams(val backend: String, val op: String, val key: String)

/** [EcParams], and the spelling of the Refs: `UPPER` or `AS_STORED`. */
data class EcRefsParams(val backend: String, val op: String, val key: String, val refs: String)

/**
 * ULTRA-00376: how the Monko document of a 24-hex key is stored, and how the request spells the key in its writes
 * ([upperWrites]) and its Refs ([upperRefs]); otherwise in lower case, as the database returns it.
 */
enum class EcHexForm(
    val legacyString: Boolean,
    val upperWrites: Boolean = false,
    val upperRefs: Boolean = false,
    val stalePair: Boolean = false,
) {
    /** An ObjectId `_id`, written by `insert(New(_key = hex))`. */
    OBJECT_ID(legacyString = false),

    /** A String `_id`, as the old code wrote a caller-given key. */
    LEGACY_STRING(legacyString = true),

    OBJECT_ID_UPPER_CASE_WRITES(legacyString = false, upperWrites = true),

    LEGACY_STRING_UPPER_CASE_WRITES(legacyString = true, upperWrites = true),

    OBJECT_ID_UPPER_CASE_REFS(legacyString = false, upperRefs = true),

    LEGACY_STRING_UPPER_CASE_REFS(legacyString = true, upperRefs = true),

    /**
     * The ObjectId `_id` and, beside it, a stale legacy String copy of the same key (the old code's duplicate): the
     * ObjectId copy is what everything reads and writes. Only with a seeded thing.
     */
    OBJECT_ID_WITH_STALE_STRING(legacyString = false, stalePair = true);

    /** Not [EcOp.LEGACY_SLASH_KEY], whose key has a slash. */
    fun runs(op: EcOp): Boolean = op.runsOn(EcBackend.MONKO) && op != EcOp.LEGACY_SLASH_KEY &&
            (!stalePair || (op.seeded && op != EcOp.FAILED_SAVE))
}

/** One backend inside one request: the repositories, drivers and codec of the request's kontainer. */
@Suppress("UNCHECKED_CAST")
private class EcSide(kontainer: Kontainer, val backend: EcBackend) {
    val ka = kontainer.get(EcKaThingsRepo::class)
    val mo = kontainer.get(EcMoThingsRepo::class)
    val moOthers = kontainer.get(EcMoOthersRepo::class)
    val kaUnique = kontainer.get(EcKaUniqueRepo::class)
    val moUnique = kontainer.get(EcMoUniqueRepo::class)
    val kaDriver = kontainer.get(KarangoDriver::class)
    val moDriver = kontainer.get(MonkoDriver::class)
    val gate = kontainer.get(EcGate::class)
    val karango = backend == EcBackend.KARANGO
    val name = if (karango) ka.name else mo.name
    val codec: Codec = if (karango) kaDriver.codec else moDriver.codec

    /** Resolves a fresh Ref to [id]: the name of the thing, or [EC_NOT_FOUND]. */
    suspend fun resolve(id: String): String {
        val ref = codec.awake<Ref<Any>>(id) ?: return "no ref"

        return try {
            when (val value = ref.resolve()) {
                is EcKaThing -> value.name
                is EcMoThing -> value.name
                is EcKaUnique -> value.name
                is EcMoUnique -> value.name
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
        if (karango) {
            ka.insert(New(_key = key, value = EcKaThing(name)))
        } else {
            mo.insert(New(_key = key, value = EcMoThing(name)))
        }
    }

    suspend fun save(key: String, name: String) {
        if (karango) {
            ka.save(stored(key, name) as Stored<EcKaThing>)
        } else {
            mo.save(stored(key, name) as Stored<EcMoThing>)
        }
    }

    suspend fun remove(id: String) {
        if (karango) ka.remove(id) else mo.remove(id)
    }

    suspend fun findById(key: String) {
        if (karango) ka.findById(key) else mo.findById(key)
    }

    /** Replaces the thing [key] behind the cache's back, through the database client. */
    suspend fun writeOutside(key: String, name: String) {
        if (karango) {
            kaDriver.arangoDb.collection(ka.name).replaceDocument(key, kaDriver.codec.slumber(EcKaThing(name))).await()
        } else {
            // As the driver writes: the ObjectId copy of a key stored in several forms
            moDriver.database.getCollection<Document>(mo.name).findOneAndReplace(
                MonkoDriver.idFilter(key),
                Document(moDriver.codec.slumber(EcMoThing(name)) as Map<String, Any?>),
                FindOneAndReplaceOptions().sort(MonkoDriver.idSort),
            )
        }
    }

    /**
     * Runs [read] on another thread, held at the gate right after it decoded [key] (or, with [atQuery], right after the
     * server replied to its query), while [write] runs.
     */
    suspend fun <R> readAcross(
        key: String,
        read: suspend () -> R,
        write: suspend () -> Unit,
        atQuery: Boolean = false,
    ): R = coroutineScope {
        if (atQuery) gate.armQuery() else gate.arm(key)
        val reading = async(Dispatchers.IO) { read() }
        gate.awaitReader()
        try {
            write()
        } finally {
            gate.open()
        }
        reading.await()
    }

    suspend fun run(op: EcOp, key: String, upperRefs: Boolean = false): String {
        // The writes use the key as given, which on Monko may be another spelling of a 24-hex key (ULTRA-00376); the
        // Refs use it as the database returns it, or in upper case. Not through canonicalKey, which is under test.
        val docKey = if (!karango && ObjectId.isValid(key)) key.lowercase() else key
        val refKey = if (upperRefs) key.uppercase() else docKey
        val writeId = "$name/$key"

        val id = when (op) {
            EcOp.FAILED_SAVE -> "${if (karango) kaUnique.name else moUnique.name}/$refKey"
            else -> "$name/$refKey"
        }

        var secondId = id
        var suffix = ""

        var older: KarangoCursor<Stored<EcKaThing>>? = null

        val first = when (op) {
            EcOp.REMOVE_DURING_REF -> readAcross(docKey, read = { resolve(id) }, write = { remove(writeId) })

            EcOp.OLDER_READ_AFTER_EXTERNAL_DELETE -> {
                older = ka.findByIds(listOf(key))
                kaDriver.arangoDb.collection(ka.name).deleteDocument(key).await()
                resolve(id)
            }

            else -> resolve(id)
        }

        when (op) {
            EcOp.SAVE -> save(key, "saved")

            EcOp.SAVE_WITH_HOOK -> save(key, "hook me")

            EcOp.INSERT_AFTER_MISS -> insert(key, "inserted")

            EcOp.INSERT_AUTO_KEY -> {
                val inserted = if (karango) ka.insert(EcKaThing("inserted")) else mo.insert(EcMoThing("inserted"))
                writeOutside(inserted._key, "outside")
                secondId = "$name/${inserted._key}"
            }

            EcOp.REMOVE_ID -> remove(writeId)

            EcOp.REMOVE_KEY -> if (karango) ka.remove(key) else mo.remove(key)

            EcOp.REMOVE_ENTITY -> if (karango) {
                ka.remove(stored(key, "seeded") as Stored<EcKaThing>)
            } else {
                mo.remove(stored(key, "seeded") as Stored<EcMoThing>)
            }

            EcOp.REMOVE_BULK -> ka.remove(listOf(stored(key, "seeded") as Stored<EcKaThing>))

            EcOp.REMOVE_ALL -> if (karango) ka.removeAll() else mo.removeAll()

            EcOp.REMOVE_DURING_FIND -> readAcross(docKey, read = { findById(key) }, write = { remove(writeId) })

            EcOp.REMOVE_DURING_REF -> Unit

            EcOp.OLDER_READ_AFTER_EXTERNAL_DELETE -> older?.toList()

            EcOp.REMOVE_DURING_QUERY ->
                readAcross(docKey, read = { findById(key) }, write = { remove(writeId) }, atQuery = true)

            EcOp.OLDER_READ_COLLECTED_LATER -> {
                val older = ka.findByIds(listOf(key))
                writeOutside(key, "outside")
                ka.findById(key)
                older.toList()
            }

            EcOp.CACHE_AFTER_REMOVE -> if (karango) {
                val cursor = ka.findByIds(listOf(key))
                ka.remove(id)
                cursor.cache()
            } else {
                val cursor = mo.find { filter(MonkoDriver.idFilter(key)) }
                mo.remove(writeId)
                cursor.cache()
            }

            EcOp.REMOVE_BETWEEN_FIND_AND_COLLECT -> {
                val cursor = ka.findByIds(listOf(key))
                ka.remove(id)
                cursor.toList()
            }

            EcOp.RAW_REMOVE_THROUGH_FIND -> ka.find {
                FOR(ka) {
                    FILTER(it._id IN listOf(id))
                    REMOVE(it) IN ka
                }
            }.toList()

            EcOp.REMOVE_ALL_FAILS -> {
                writeOutside(key, "outside")
                val failed = runCatching {
                    if (karango) EcKaMissingRepo(kaDriver).removeAll() else EcMoBadNameRepo(moDriver).removeAll()
                }
                check(failed.isFailure) { "removeAll on the broken collection must fail" }
            }

            EcOp.REMOVE_BULK_FAILS -> {
                writeOutside(key, "outside")
                val missing = EcKaMissingRepo(kaDriver)
                val failed = runCatching {
                    missing.remove(listOf(Stored(value = EcKaThing("x"), _id = "${missing.name}/$key", _key = key)))
                }
                check(failed.isFailure) { "the bulk remove on the missing collection must fail" }
            }

            EcOp.FAILED_INSERT -> {
                val failed = runCatching { insert(key, "attempted") }
                check(failed.isFailure) { "the second insert under one key must fail" }
            }

            EcOp.FAILED_SAVE -> {
                val failed = runCatching {
                    if (karango) {
                        kaUnique.save(Stored(value = EcKaUnique("second"), _id = "${kaUnique.name}/$key", _key = key))
                    } else {
                        moUnique.save(Stored(value = EcMoUnique("second"), _id = "${moUnique.name}/$key", _key = key))
                    }
                }
                check(failed.isFailure) { "a save that breaks the unique index must fail" }
            }

            EcOp.READ_AFTER_OUTSIDE_WRITE -> {
                writeOutside(key, "outside")
                findById(key)
            }

            EcOp.DRIVER_REPLACE_EXISTING ->
                moDriver.replaceExisting(mo.name, stored(key, "replaced") as Stored<EcMoThing>)

            EcOp.DRIVER_REPLACE_FOREIGN_ID -> {
                val foreignId = "${moOthers.name}/$key"
                moDriver.replaceOne(mo.name, Stored(value = EcMoThing("replaced"), _id = foreignId, _key = key))
                suffix = " | others: ${resolve(foreignId)}"
            }

            EcOp.LEGACY_SLASH_KEY -> {
                val loaded = mo.find { filter(Filters.eq("_id", key)) }.toList().single()
                mo.save(loaded.modify { it.copy(name = "saved") })
            }
        }

        return "$first -> ${resolve(secondId)}$suffix"
    }
}

class EcApi : ApiRoutes("entity-cache-e2e", authFloor = { isSuperUser() }) {
    val run = route {
        get<EcParams, ApiResponse<String>>("/_/e2e/entity-cache/{backend}/{op}/{key}").handle { params ->
            ApiResponse.ok(runOp(call.kontainer, params.backend, params.op, params.key, upperRefs = false))
        }
    }

    val runWithRefs = route {
        get<EcRefsParams, ApiResponse<String>>("/_/e2e/entity-cache/{backend}/{op}/{key}/{refs}").handle { params ->
            val upperRefs = params.refs == "UPPER"
            ApiResponse.ok(runOp(call.kontainer, params.backend, params.op, params.key, upperRefs = upperRefs))
        }
    }

    private suspend fun runOp(
        requestKontainer: Kontainer,
        backend: String,
        op: String,
        key: String,
        upperRefs: Boolean,
    ): String =
        EcOp.valueOf(op).let { ecOp ->
            // A legacy key has a slash, which a path segment cannot carry
            val actualKey = if (ecOp == EcOp.LEGACY_SLASH_KEY) "legacy/$key" else key

            // A clone of the request's kontainer with the gated profiler: everything below uses the clone, its entity
            // cache included.
            val gate = requestKontainer.get(EcGate::class)
            val kontainer = requestKontainer.clone { with(QueryProfiler::class) { EcGatedProfiler(gate) } }

            EcSide(kontainer, EcBackend.valueOf(backend)).run(ecOp, actualKey, upperRefs)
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
    singleton(EcGate::class)
    dynamic(EcKaThingsRepo::class)
    dynamic(EcMoThingsRepo::class)
    dynamic(EcMoOthersRepo::class)
    dynamic(EcKaUniqueRepo::class)
    dynamic(EcMoUniqueRepo::class)
}

private val ecTestApp = funktorApp<FunktorAllTestConfig>(
    kontainers = { config -> AppKontainers(createEcBlueprint(config)) },
)

/**
 * ULTRA-00372: the entity cache of a request follows its writes on both backends. A Ref resolved before a save,
 * insert or remove and another Ref with the same id resolved after it, in the same request: the second sees the
 * write, or fails "not found" after a remove. A failed write leaves the cache as it was; a read refreshes it; a read
 * that raced a remove does not undo it.
 */
class EntityCacheCoherenceE2eSpec : AppSpec<FunktorAllTestConfig>(ecTestApp) {

    private val kaThings by service(EcKaThingsRepo::class)
    private val moThings by service(EcMoThingsRepo::class)
    private val kaUnique by service(EcKaUniqueRepo::class)
    private val moUnique by service(EcMoUniqueRepo::class)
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

            op == EcOp.FAILED_SAVE && backend == EcBackend.KARANGO -> {
                kaUnique.ensure()
                kaUnique.removeAll()
                kaUnique.insert(New(_key = key, value = EcKaUnique("first")))
                kaUnique.insert(New(_key = "$key-2", value = EcKaUnique("second")))
            }

            op == EcOp.FAILED_SAVE -> {
                moUnique.ensure()
                moUnique.removeAll()
                moUnique.insert(New(_key = key, value = EcMoUnique("first")))
                moUnique.insert(New(_key = "$key-2", value = EcMoUnique("second")))
            }

            !op.seeded -> Unit

            backend == EcBackend.KARANGO -> kaThings.insert(New(_key = key, value = EcKaThing("seeded")))

            else -> moThings.insert(New(_key = key, value = EcMoThing("seeded")))
        }
    }

    /** As [seed], for a lower-case 24-hex [key] in [form]: an ObjectId through the repository, or a legacy String. */
    private suspend fun seedHex(form: EcHexForm, op: EcOp, key: String) {
        when {
            form.legacyString && op.seeded && op != EcOp.FAILED_SAVE -> {
                @Suppress("UNCHECKED_CAST")
                val raw = moDriver.codec.slumber(EcMoThing("seeded")) as Map<String, Any?>
                moDriver.insertOne(moThings.name, Document(raw + ("_id" to key)))
            }

            else -> seed(EcBackend.MONKO, op, key)
        }

        if (form.stalePair) {
            @Suppress("UNCHECKED_CAST")
            val raw = moDriver.codec.slumber(EcMoThing("stale")) as Map<String, Any?>
            moDriver.insertOne(moThings.name, Document(raw + ("_id" to key)))
        }
    }

    init {
        "a Ref resolved after a write in the same request sees the write, for 24-hex keys in any form (ULTRA-00376)" - {
            matrixTest2d<EcHexForm, EcOp> {
                dim1(EcHexForm.entries)
                dim2(EcOp.entries)

                case("on Monko", { form, op -> form.runs(op) }) { form, op ->
                    "$form / $op" {
                        val hex = ObjectId().toHexString()
                        seedHex(form, op, hex)
                        val key = if (form.upperWrites) hex.uppercase() else hex
                        val refs = if (form.upperRefs) "UPPER" else "AS_STORED"

                        apiApp {
                            authenticate(superUser) {
                                request(HttpMethod.Get, "/_/e2e/entity-cache/${EcBackend.MONKO}/$op/$key/$refs") {
                                    status shouldBe HttpStatusCode.OK
                                    apiResponseData<String>() shouldBe "${op.first} -> ${op.second}"
                                }
                            }
                        }

                        if (form.stalePair) {
                            // Nothing wrote the stale copy: it is gone (a remove) or as it was
                            val stale = moDriver.database.getCollection<Document>(moThings.name)
                                .find(Filters.eq("_id", hex)).firstOrNull()
                            stale?.get("name") shouldBeIn listOf(null, "stale")
                        } else {
                            // Nothing wrote a second document
                            moThings.findIdFormDuplicates() shouldNotContain hex
                        }
                    }
                }
            }
        }

        "Karango keys are case-sensitive: an upper-case Ref names another document, before and after a save" {
            val hex = ObjectId().toHexString()
            seed(EcBackend.KARANGO, EcOp.SAVE, hex)

            apiApp {
                authenticate(superUser) {
                    request(HttpMethod.Get, "/_/e2e/entity-cache/${EcBackend.KARANGO}/${EcOp.SAVE}/$hex/UPPER") {
                        status shouldBe HttpStatusCode.OK
                        apiResponseData<String>() shouldBe "$EC_NOT_FOUND -> $EC_NOT_FOUND"
                    }
                }
            }
        }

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
