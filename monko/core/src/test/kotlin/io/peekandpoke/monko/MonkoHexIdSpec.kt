package io.peekandpoke.monko

import com.mongodb.ConnectionString
import com.mongodb.MongoClientSettings
import com.mongodb.client.model.Filters
import com.mongodb.event.CommandListener
import com.mongodb.event.CommandStartedEvent
import com.mongodb.kotlin.client.coroutine.MongoClient
import com.mongodb.kotlin.client.coroutine.MongoCollection
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.peekandpoke.ultra.reflection.kType
import io.peekandpoke.ultra.slumber.awake
import io.peekandpoke.ultra.vault.Database
import io.peekandpoke.ultra.vault.DefaultEntityCache
import io.peekandpoke.ultra.vault.EntityCache
import io.peekandpoke.ultra.vault.New
import io.peekandpoke.ultra.vault.Ref
import io.peekandpoke.ultra.vault.Stored
import io.peekandpoke.ultra.vault.VaultException
import io.peekandpoke.ultra.vault.VaultHookScope
import io.peekandpoke.ultra.vault.cache
import kotlinx.coroutines.flow.toList
import org.bson.BsonDocument
import org.bson.BsonObjectId
import org.bson.Document
import org.bson.types.ObjectId
import java.util.Collections

/**
 * ULTRA-00376: a key of 24 hex characters is written as an ObjectId, and names one document whether its `_id` is that
 * ObjectId or a legacy String, in either letter case. Lookups, saves and removes match every form; nothing writes a
 * second document. Needs MongoDB.
 */
class MonkoHexIdSpec : FreeSpec() {

    data class Item(val name: String)

    class ItemsRepo(driver: MonkoDriver) :
        MonkoRepository<Item>(name = "monko_hex_id_spec", storedType = kType(), driver = driver) {
        val raw: MongoCollection<Document> get() = driver.database.getCollection<Document>(name)

        val codec: MonkoCodec get() = driver.codec
    }

    private val config = MongoDbConfig.forUnitTests

    private val client: MongoClient by lazy { config.toMongoClient() }

    /** A repository whose codec resolves Refs to it, through [cache]. */
    private fun createRepo(cache: EntityCache = DefaultEntityCache(), client: MongoClient = this.client): ItemsRepo {
        lateinit var repo: ItemsRepo

        val driver = MonkoDriver(
            lazyCodec = lazy {
                MonkoCodec(
                    config = getMonkoDefaultSlumberConfig(),
                    database = Database.of { listOf(repo) },
                    entityCache = cache,
                )
            },
            lazyClient = lazy { client },
            lazyDatabase = lazy { client.getDatabase(config.database) },
            hookScope = VaultHookScope.Inline(),
        )

        repo = ItemsRepo(driver)

        return repo
    }

    /** The name a fresh Ref to [id] resolves to, or "not found". */
    private suspend fun ItemsRepo.resolveRef(id: String): String = try {
        codec.awake<Ref<Item>>(id)!!.resolve().name
    } catch (e: VaultException) {
        "not found"
    }

    /** A 24-hex key in lower case and its mixed-case spelling. */
    private fun mixedHex(): Pair<String, String> {
        val key = "ab" + hex().substring(2)

        return key to "Ab" + key.substring(2)
    }

    private suspend fun ItemsRepo.rawDocs(): List<Document> = raw.find().toList()

    /** A fresh 24-hex key, lower case. */
    private fun hex(): String = ObjectId().toHexString()

    /** How the document of a 24-hex key was written. */
    private enum class Form(val label: String) {
        /** `insert(New(_key = hex))`: a caller-given key, stored as an ObjectId. */
        GIVEN("a caller-given key of 24 hex characters"),

        /** `insert(value)`: Mongo generated the ObjectId. */
        GENERATED("a generated ObjectId _id"),

        /** Written by the old code for a caller-given key: a String _id. */
        LEGACY_STRING("a legacy String _id of 24 hex characters"),

        /** Written by the old code with an upper-case caller-given key: a String _id in upper case. */
        LEGACY_UPPER_STRING("a legacy upper-case String _id"),
    }

    /** Writes "seeded" in [form]; the key a caller holds for it (lower case, except for the legacy upper-case one). */
    private suspend fun ItemsRepo.seed(form: Form): String = when (form) {
        Form.GIVEN -> insert(New(_key = hex(), value = Item("seeded")))._key

        Form.GENERATED -> insert(Item("seeded"))._key

        Form.LEGACY_STRING -> hex().also { key -> raw.insertOne(Document("_id", key).append("name", "seeded")) }

        Form.LEGACY_UPPER_STRING -> hex().uppercase().also { key ->
            raw.insertOne(Document("_id", key).append("name", "seeded"))
        }
    }

    /** The `_id` of the only document, which must hold [name]. */
    private suspend fun ItemsRepo.single(name: String): Any {
        val docs = rawDocs()
        docs.map { it["name"] } shouldBe listOf(name)

        return docs.single()["_id"]!!
    }

    init {
        for (form in Form.entries) {
            "With ${form.label}" - {

                "findById finds it by key and by id, in lower and upper case" {
                    val repo = createRepo().apply { removeAll() }
                    val key = repo.seed(form)

                    for (spelling in listOf(key, key.lowercase(), key.uppercase())) {
                        repo.findById(spelling)?.resolve()?.name shouldBe "seeded"
                        repo.findById("${repo.name}/$spelling")?.resolve()?.name shouldBe "seeded"
                    }
                }

                "a query returns it under its key as stored, and saving what it returned updates it in place" {
                    val repo = createRepo().apply { removeAll() }
                    val key = repo.seed(form)
                    val idBefore = repo.single("seeded")

                    val loaded = repo.find { filter(Filters.eq("name", "seeded")) }.toList().single()
                    loaded._key shouldBe key
                    loaded._id shouldBe "${repo.name}/$key"

                    repo.save(loaded.modify { it.copy(name = "saved") })

                    repo.single("saved") shouldBe idBefore
                }

                "save of a Stored built from the key (either case) updates it in place" {
                    for (spelling in listOf("lower", "upper")) {
                        val repo = createRepo().apply { removeAll() }
                        val key = repo.seed(form)
                        val idBefore = repo.single("seeded")
                        val given = if (spelling == "lower") key.lowercase() else key.uppercase()

                        repo.save(Stored(_id = "${repo.name}/$given", _key = given, _rev = "", value = Item("saved")))

                        repo.single("saved") shouldBe idBefore
                    }
                }

                "modifyById updates it in place" {
                    val repo = createRepo().apply { removeAll() }
                    val key = repo.seed(form)
                    val idBefore = repo.single("seeded")

                    repo.modifyById(key) { it.copy(name = "modified") }.shouldNotBeNull()

                    repo.single("modified") shouldBe idBefore
                }

                "remove(entity) removes it" {
                    val repo = createRepo().apply { removeAll() }
                    val key = repo.seed(form)
                    val loaded = repo.findById(key).shouldNotBeNull()

                    repo.remove(loaded).count shouldBe 1

                    repo.rawDocs() shouldBe emptyList()
                }

                "remove by key, by id and by the upper-case key removes it" {
                    for (by in listOf("key", "id", "upper")) {
                        val repo = createRepo().apply { removeAll() }
                        val key = repo.seed(form)

                        val result = when (by) {
                            "key" -> repo.remove(key)
                            "id" -> repo.remove("${repo.name}/$key")
                            else -> repo.remove(key.uppercase())
                        }

                        result.count shouldBe 1
                        repo.rawDocs() shouldBe emptyList()
                    }
                }

                "findById caches it under the lower-case id, as read" {
                    val cache = DefaultEntityCache()
                    val repo = createRepo(cache).apply { removeAll() }
                    val key = repo.seed(form)

                    repo.findById(key.uppercase()).shouldNotBeNull()._key shouldBe key

                    // The copy every lookup reads, so even a legacy String may hold the entry
                    cache.getOrPut<Stored<Item>>("${repo.name}/${key.lowercase()}") { null }
                        .shouldNotBeNull()._key shouldBe key
                }

                "a query caches it under the lower-case id, unless it is a legacy String" {
                    val cache = DefaultEntityCache()
                    val repo = createRepo(cache).apply { removeAll() }
                    val key = repo.seed(form)

                    repo.find { filter(Filters.eq("name", "seeded")) }.toList().single()._key shouldBe key

                    val cached = cache.getOrPut<Stored<Item>>("${repo.name}/${key.lowercase()}") { null }

                    when (form) {
                        // A query may return it beside its ObjectId copy, and the last one would win the entry
                        Form.LEGACY_STRING, Form.LEGACY_UPPER_STRING -> cached.shouldBeNull()
                        else -> cached.shouldNotBeNull()._key shouldBe key
                    }
                }

                "an upper-case Ref after a read resolves it, and a save through the Ref updates it in place" {
                    val repo = createRepo().apply { removeAll() }
                    val key = repo.seed(form)
                    val idBefore = repo.single("seeded")
                    repo.findById(key).shouldNotBeNull()

                    val ref = repo.codec.awake<Ref<Item>>("${repo.name}/${key.uppercase()}")!!
                    ref.resolve().name shouldBe "seeded"
                    // The Ref keeps its own identity: what it is saved through reaches the document
                    ref._key shouldBe key.uppercase()

                    repo.save(ref.modify { it.copy(name = "saved") })

                    repo.single("saved") shouldBe idBefore
                    repo.resolveRef("${repo.name}/${key.lowercase()}") shouldBe "saved"
                }

                "a save through the upper-case key is what a later lookup and the entity cache see" {
                    val cache = DefaultEntityCache()
                    val repo = createRepo(cache).apply { removeAll() }
                    val key = repo.seed(form)
                    val lower = key.lowercase()

                    val upper = key.uppercase()
                    repo.save(Stored(_id = "${repo.name}/$upper", _key = upper, _rev = "", value = Item("saved")))

                    // The cache is keyed by the lower-case id: a Ref by the id the database returns sees the save
                    cache.getOrPut<Stored<Item>>("${repo.name}/$lower") { null }?.resolve()?.name shouldBe "saved"
                    repo.findById(lower)?.resolve()?.name shouldBe "saved"
                }

                "an insert under the key, in either case, fails as a duplicate and writes nothing" {
                    for (upper in listOf(false, true)) {
                        val repo = createRepo().apply { removeAll() }
                        val key = repo.seed(form)
                        val idBefore = repo.single("seeded")
                        val given = if (upper) key.uppercase() else key.lowercase()

                        shouldThrow<MonkoQueryException> {
                            repo.insert(New(_key = given, value = Item("second")))
                        }.code shouldBe 11000

                        repo.single("seeded") shouldBe idBefore
                    }
                }

                "a remove through the upper-case key marks the lower-case id gone in the entity cache" {
                    val cache = DefaultEntityCache()
                    val repo = createRepo(cache).apply { removeAll() }
                    val key = repo.seed(form)
                    val lower = key.lowercase()

                    // Cached by a read
                    repo.findById(lower).shouldNotBeNull()

                    repo.remove(key.uppercase()).count shouldBe 1

                    cache.getOrPut<Stored<Item>>("${repo.name}/$lower") { error("not cached") }.shouldBeNull()
                }
            }
        }

        "A save of a 24-hex key that never existed inserts one document with an ObjectId _id" {
            val repo = createRepo().apply { removeAll() }
            val key = hex()

            repo.save(Stored(_id = "${repo.name}/$key", _key = key, _rev = "", value = Item("new")))
            repo.save(Stored(_id = "${repo.name}/$key", _key = key, _rev = "", value = Item("again")))

            repo.single("again") shouldBe ObjectId(key)
        }

        "A save of an upper-case 24-hex key that never existed inserts its ObjectId" {
            val repo = createRepo().apply { removeAll() }
            val key = hex()

            val upper = key.uppercase()
            repo.save(Stored(_id = "${repo.name}/$upper", _key = upper, _rev = "", value = Item("new")))

            repo.single("new") shouldBe ObjectId(key)
            repo.findById(key)?.resolve()?.name shouldBe "new"
        }

        "An insert with a 24-hex key, in either case, stores its ObjectId and returns the lower-case key" {
            for (upper in listOf(false, true)) {
                val cache = DefaultEntityCache()
                val repo = createRepo(cache).apply { removeAll() }
                val key = hex()

                val inserted = repo.insert(New(_key = if (upper) key.uppercase() else key, value = Item("new")))

                inserted._key shouldBe key
                inserted._id shouldBe "${repo.name}/$key"
                repo.single("new") shouldBe ObjectId(key)
                cache.getOrPut<Stored<Item>>("${repo.name}/$key") { null }?.resolve()?.name shouldBe "new"
            }
        }

        "An insert of a 24-hex key stored as a legacy String in another letter case fails as a duplicate" {
            val repo = createRepo().apply { removeAll() }
            val key = hex()
            repo.raw.insertOne(Document("_id", key.uppercase()).append("name", "legacy"))

            shouldThrow<MonkoQueryException> {
                repo.insert(New(_key = key, value = Item("second")))
            }.code shouldBe 11000

            repo.single("legacy") shouldBe key.uppercase()
        }

        "A generated ObjectId _id stays an ObjectId through save" {
            val repo = createRepo().apply { removeAll() }
            val inserted = repo.insert(Item("seeded"))

            repo.save(inserted.modify { it.copy(name = "saved") })

            repo.single("saved").shouldBeInstanceOf<ObjectId>().toHexString() shouldBe inserted._key
        }

        "A key that is not 24 hex characters is matched as the String it is" {
            val repo = createRepo().apply { removeAll() }
            repo.insert(New(_key = "Plain-Key", value = Item("seeded")))

            repo.findById("Plain-Key")?.resolve()?.name shouldBe "seeded"
            repo.findById("plain-key").shouldBeNull()
            repo.remove("plain-key").count shouldBe 0
            repo.raw.countDocuments(Filters.eq("_id", "Plain-Key")) shouldBe 1

            // Not 24 hex characters: a String, also through a save that finds nothing
            repo.save(Stored(_id = "${repo.name}/abc123", _key = "abc123", _rev = "", value = Item("saved")))
            repo.raw.countDocuments(Filters.eq("_id", "abc123")) shouldBe 1
        }

        "A legacy mixed-case String _id is found by its own spelling only, read back as it is, never cached" {
            val cache = DefaultEntityCache()
            val repo = createRepo(cache).apply { removeAll() }
            val (key, mixed) = mixedHex()
            repo.raw.insertOne(Document("_id", mixed).append("name", "seeded"))

            val loaded = repo.findById(mixed).shouldNotBeNull()
            loaded._key shouldBe mixed
            repo.findById(key).shouldBeNull()

            // A mixed-case key is never cached
            cache.getOrPut<Stored<Item>>("${repo.name}/$mixed") { null }.shouldBeNull()
            cache.getOrPut<Stored<Item>>("${repo.name}/$key") { null }.shouldBeNull()

            repo.save(loaded.modify { it.copy(name = "saved") })
            repo.single("saved") shouldBe mixed
        }

        "A Ref to a legacy mixed-case String _id: by its spelling it saves in place, in lower case it finds nothing" {
            val repo = createRepo().apply { removeAll() }
            val (key, mixed) = mixedHex()
            repo.raw.insertOne(Document("_id", mixed).append("name", "seeded"))
            repo.findById(mixed).shouldNotBeNull()

            repo.resolveRef("${repo.name}/$key") shouldBe "not found"

            val ref = repo.codec.awake<Ref<Item>>("${repo.name}/$mixed")!!
            ref.resolve().name shouldBe "seeded"
            repo.save(ref.modify { it.copy(name = "saved") })

            // No twin
            repo.single("saved") shouldBe mixed
        }

        "A save and a remove through a mixed-case spelling of an ObjectId key are what a lower-case Ref sees" {
            val repo = createRepo().apply { removeAll() }
            val (key, mixed) = mixedHex()
            repo.insert(New(_key = key, value = Item("seeded")))
            repo.resolveRef("${repo.name}/$key") shouldBe "seeded"

            // The ObjectId copy is written, so the entry of its lower-case key follows
            repo.save(Stored(_id = "${repo.name}/$mixed", _key = mixed, _rev = "", value = Item("saved")))
            repo.single("saved") shouldBe ObjectId(key)
            repo.resolveRef("${repo.name}/$key") shouldBe "saved"

            repo.remove(mixed).count shouldBe 1
            repo.resolveRef("${repo.name}/$key") shouldBe "not found"
        }

        "Refs to two keys that are not 24 hex characters and differ in case name two documents" {
            val repo = createRepo().apply { removeAll() }
            repo.insert(New(_key = "Plain-Key", value = Item("upper")))
            repo.insert(New(_key = "plain-key", value = Item("lower")))

            repo.resolveRef("${repo.name}/Plain-Key") shouldBe "upper"
            repo.resolveRef("${repo.name}/plain-key") shouldBe "lower"
            repo.resolveRef("${repo.name}/PLAIN-KEY") shouldBe "not found"
        }

        "A read of both copies of a duplicate never caches the stale String: a later Ref gets the ObjectId copy" {
            for (variant in listOf("findAll", "find sorted by _id descending", "find then cache()")) {
                val repo = createRepo().apply { removeAll() }
                val key = hex()
                // The ObjectId first, the stale String after it: a read returns the String last
                repo.raw.insertOne(Document("_id", ObjectId(key)).append("name", "new"))
                repo.raw.insertOne(Document("_id", key).append("name", "old"))

                val read = when (variant) {
                    "findAll" -> repo.findAll().toList()
                    "find sorted by _id descending" -> repo.find { sort(MonkoDriver.idSort) }.toList()
                    else -> repo.find { }.cache()
                }
                read.map { it.resolve().name }.sorted() shouldBe listOf("new", "old")

                repo.resolveRef("${repo.name}/$key") shouldBe "new"

                val ref = repo.codec.awake<Ref<Item>>("${repo.name}/$key")!!
                repo.save(ref.modify { it.copy(name = "saved") })

                repo.raw.find(Filters.eq("_id", ObjectId(key))).toList().single()["name"] shouldBe "saved"
                repo.raw.find(Filters.eq("_id", key)).toList().single()["name"] shouldBe "old"
            }
        }

        "A Ref with a mixed-case 24-hex id is never served from the cache: it always sees the current document" {
            val repo = createRepo().apply { removeAll() }
            val (key, mixed) = mixedHex()
            repo.insert(New(_key = key, value = Item("seeded")))
            val mixedId = "${repo.name}/$mixed"

            repo.resolveRef(mixedId) shouldBe "seeded"

            repo.save(Stored(_id = "${repo.name}/$key", _key = key, _rev = "", value = Item("through lower")))
            repo.resolveRef(mixedId) shouldBe "through lower"

            repo.save(Stored(_id = mixedId, _key = mixed, _rev = "", value = Item("through mixed")))
            repo.resolveRef(mixedId) shouldBe "through mixed"
            repo.resolveRef("${repo.name}/$key") shouldBe "through mixed"

            repo.remove(key).count shouldBe 1
            repo.resolveRef(mixedId) shouldBe "not found"

            repo.insert(New(_key = key, value = Item("again")))
            repo.resolveRef(mixedId) shouldBe "again"

            repo.remove(mixed).count shouldBe 1
            repo.resolveRef(mixedId) shouldBe "not found"
        }

        "A save of an ObjectId document is one update with plain _id equality, no findAndModify" {
            val commands = Collections.synchronizedList(mutableListOf<BsonDocument>())
            val listener = object : CommandListener {
                override fun commandStarted(event: CommandStartedEvent) {
                    commands.add(event.command.clone())
                }
            }
            val listening = MongoClient.create(
                MongoClientSettings.builder()
                    .applyConnectionString(ConnectionString(config.connectionString.value))
                    .addCommandListener(listener)
                    .build()
            )

            try {
                val repo = createRepo(client = listening).apply { removeAll() }
                val inserted = repo.insert(New(_key = hex(), value = Item("seeded")))
                commands.clear()

                repo.save(inserted.modify { it.copy(name = "saved") })

                commands.map { it.firstKey } shouldBe listOf("update")
                val update = commands.single()["updates"]!!.asArray().single().asDocument()
                update["q"] shouldBe BsonDocument("_id", BsonObjectId(ObjectId(inserted._key)))
                repo.single("saved") shouldBe ObjectId(inserted._key)
            } finally {
                listening.close()
            }
        }

        "A query after a write outside the cache does not refresh what findById cached for a legacy String" {
            // The documented cost: queries never cache a legacy hex String, so they do not refresh its entry either
            val repo = createRepo().apply { removeAll() }
            val key = repo.seed(Form.LEGACY_STRING)

            repo.resolveRef("${repo.name}/$key") shouldBe "seeded"
            repo.raw.replaceOne(Filters.eq("_id", key), Document("name", "outside"))

            repo.find { filter(Filters.eq("name", "outside")) }.toList().single().resolve().name shouldBe "outside"
            repo.resolveRef("${repo.name}/$key") shouldBe "seeded"

            // A findById does refresh it
            repo.findById(key).shouldNotBeNull()
            repo.resolveRef("${repo.name}/$key") shouldBe "outside"
        }

        "Of String copies of one key in different case, the lower-case one wins" {
            val repo = createRepo().apply { removeAll() }
            val key = hex()
            repo.raw.insertOne(Document("_id", key.uppercase()).append("name", "upper"))
            repo.raw.insertOne(Document("_id", key).append("name", "lower"))

            repo.findById(key.uppercase())?.resolve()?.name shouldBe "lower"
            repo.findById(key)?.resolve()?.name shouldBe "lower"

            suspend fun names() = repo.raw.find(Filters.eq("_id", key)).toList().single()["name"] to
                    repo.raw.find(Filters.eq("_id", key.uppercase())).toList().single()["name"]

            // A save and a modifyById write the lower-case copy too, through either spelling
            val upper = key.uppercase()
            repo.save(Stored(_id = "${repo.name}/$upper", _key = upper, _rev = "", value = Item("saved")))
            names() shouldBe ("saved" to "upper")

            repo.modifyById(key) { it.copy(name = "modified") }.shouldNotBeNull()
            names() shouldBe ("modified" to "upper")
        }

        "canonicalId keeps the collection part and lower-cases only an all-lower or all-upper 24-hex key" {
            val repo = createRepo()
            val (key, mixed) = mixedHex()

            repo.canonicalId("${repo.name}/${key.uppercase()}") shouldBe "${repo.name}/$key"
            repo.canonicalId("${repo.name}/$key") shouldBe "${repo.name}/$key"
            repo.canonicalId("other/${key.uppercase()}") shouldBe "other/$key"
            repo.canonicalId(key.uppercase()) shouldBe key
            repo.canonicalId("${repo.name}/$mixed") shouldBe null
            repo.canonicalId("${repo.name}/Plain-Key") shouldBe "${repo.name}/Plain-Key"
            repo.canonicalId("${repo.name}/ABCDEF") shouldBe "${repo.name}/ABCDEF"
        }

        "A key stored both as a legacy String and as the ObjectId: the ObjectId copy wins, a remove removes both" {
            suspend fun seedPair(repo: ItemsRepo): String = hex().also { key ->
                repo.raw.insertOne(Document("_id", key).append("name", "old"))
                repo.raw.insertOne(Document("_id", ObjectId(key)).append("name", "new"))
            }

            suspend fun ItemsRepo.names(key: String): Pair<Any?, Any?> =
                raw.find(Filters.eq("_id", key)).toList().single()["name"] to
                        raw.find(Filters.eq("_id", ObjectId(key))).toList().single()["name"]

            val repo = createRepo().apply { removeAll() }

            val key = seedPair(repo)
            repo.findById(key)?.resolve()?.name shouldBe "new"
            repo.findById(key.uppercase())?.resolve()?.name shouldBe "new"
            repo.resolveRef("${repo.name}/$key") shouldBe "new"
            repo.resolveRef("${repo.name}/${key.uppercase()}") shouldBe "new"

            repo.modifyById(key) { it.copy(name = "modified") }.shouldNotBeNull()
            repo.names(key) shouldBe ("old" to "modified")

            repo.save(Stored(_id = "${repo.name}/$key", _key = key, _rev = "", value = Item("saved")))
            repo.names(key) shouldBe ("old" to "saved")

            repo.remove(key).count shouldBe 2
            repo.rawDocs() shouldBe emptyList()
        }

        "findIdFormDuplicates lists the keys stored in more than one form, and nothing else" {
            val repo = createRepo().apply { removeAll() }
            val both = hex()
            val cases = hex()
            val single = hex()

            repo.raw.insertOne(Document("_id", both).append("name", "string"))
            repo.raw.insertOne(Document("_id", ObjectId(both)).append("name", "objectId"))
            repo.raw.insertOne(Document("_id", cases.uppercase()).append("name", "upper"))
            repo.raw.insertOne(Document("_id", cases).append("name", "lower"))
            repo.raw.insertOne(Document("_id", single).append("name", "single"))
            repo.insert(Item("generated"))
            repo.insert(New(_key = "not-hex", value = Item("plain")))
            repo.insert(New(_key = "NOT-HEX", value = Item("plain upper")))

            repo.findIdFormDuplicates() shouldBe listOf(both, cases).sorted()
        }

        "A remove of a key stored in both forms removes both" {
            val repo = createRepo().apply { removeAll() }
            val key = hex()
            repo.raw.insertOne(Document("_id", key).append("name", "string"))
            repo.raw.insertOne(Document("_id", ObjectId(key)).append("name", "objectId"))

            repo.remove(key).count shouldBe 2

            repo.rawDocs() shouldBe emptyList()
        }
    }
}
