package io.peekandpoke.monko

import com.mongodb.client.model.Filters
import com.mongodb.kotlin.client.coroutine.MongoClient
import com.mongodb.kotlin.client.coroutine.MongoCollection
import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.peekandpoke.ultra.reflection.kType
import io.peekandpoke.ultra.vault.Database
import io.peekandpoke.ultra.vault.DefaultEntityCache
import io.peekandpoke.ultra.vault.EntityCache
import io.peekandpoke.ultra.vault.New
import io.peekandpoke.ultra.vault.Stored
import io.peekandpoke.ultra.vault.VaultHookScope
import kotlinx.coroutines.flow.toList
import org.bson.Document
import org.bson.types.ObjectId

/**
 * ULTRA-00376: a key of 24 hex characters names one document whether its `_id` is the String or the ObjectId, and in
 * either letter case. Lookups, saves and removes match every form; nothing writes a second document. Needs MongoDB.
 */
class MonkoHexIdSpec : FreeSpec() {

    data class Item(val name: String)

    class ItemsRepo(driver: MonkoDriver) :
        MonkoRepository<Item>(name = "monko_hex_id_spec", storedType = kType(), driver = driver) {
        val raw: MongoCollection<Document> get() = driver.database.getCollection<Document>(name)
    }

    private val config = MongoDbConfig.forUnitTests

    private val client: MongoClient by lazy { config.toMongoClient() }

    private fun createRepo(cache: EntityCache = DefaultEntityCache()): ItemsRepo {
        val driver = MonkoDriver(
            lazyCodec = lazy {
                MonkoCodec(config = getMonkoDefaultSlumberConfig(), database = Database.withNoRepos, entityCache = cache)
            },
            lazyClient = lazy { client },
            lazyDatabase = lazy { client.getDatabase(config.database) },
            hookScope = VaultHookScope.Inline(),
        )

        return ItemsRepo(driver)
    }

    private suspend fun ItemsRepo.rawDocs(): List<Document> = raw.find().toList()

    /** A fresh 24-hex key, lower case. */
    private fun hex(): String = ObjectId().toHexString()

    /** How the document of a 24-hex key was written. */
    private enum class Form(val label: String) {
        /** `insert(New(_key = hex))`: a caller-given key, stored as a String. */
        STRING("a String _id of 24 hex characters"),

        /** `insert(value)`: Mongo generated the ObjectId. */
        OBJECT_ID("a generated ObjectId _id"),

        /** Written before this fix with an upper-case caller-given key: a String _id in upper case. */
        LEGACY_UPPER_STRING("a legacy upper-case String _id"),
    }

    /** Writes "seeded" in [form]; the key a caller holds for it (lower case for the generated and the String one). */
    private suspend fun ItemsRepo.seed(form: Form): String = when (form) {
        Form.STRING -> insert(New(_key = hex(), value = Item("seeded")))._key

        Form.OBJECT_ID -> insert(Item("seeded"))._key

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

                "a query returns it under its key, and saving what it returned updates it in place" {
                    val repo = createRepo().apply { removeAll() }
                    val key = repo.seed(form)
                    val idBefore = repo.single("seeded")

                    val loaded = repo.find { filter(Filters.eq("name", "seeded")) }.toList().single()
                    loaded._key shouldBe key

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

                "a read is cached under the lower-case id" {
                    val cache = DefaultEntityCache()
                    val repo = createRepo(cache).apply { removeAll() }
                    val key = repo.seed(form)

                    repo.findById(key.uppercase()).shouldNotBeNull()

                    cache.getOrPut<Stored<Item>>("${repo.name}/${key.lowercase()}") { error("not cached") }
                        ?.resolve()?.name shouldBe "seeded"
                }

                "a save through the upper-case key is what a later lookup and the entity cache see" {
                    val cache = DefaultEntityCache()
                    val repo = createRepo(cache).apply { removeAll() }
                    val key = repo.seed(form)
                    val lower = key.lowercase()

                    repo.save(
                        Stored(_id = "${repo.name}/${key.uppercase()}", _key = key.uppercase(), _rev = "", value = Item("saved"))
                    )

                    // The cache is keyed by the lower-case id: a Ref by the id the database returns sees the save
                    cache.getOrPut<Stored<Item>>("${repo.name}/$lower") { null }?.resolve()?.name shouldBe "saved"
                    repo.findById(lower)?.resolve()?.name shouldBe "saved"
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

        "A save of a 24-hex key that never existed inserts one document with a String _id" {
            val repo = createRepo().apply { removeAll() }
            val key = hex()

            repo.save(Stored(_id = "${repo.name}/$key", _key = key, _rev = "", value = Item("new")))
            repo.save(Stored(_id = "${repo.name}/$key", _key = key, _rev = "", value = Item("again")))

            repo.single("again") shouldBe key
        }

        "A save of an upper-case 24-hex key that never existed inserts it in lower case" {
            val repo = createRepo().apply { removeAll() }
            val key = hex()

            repo.save(Stored(_id = "${repo.name}/${key.uppercase()}", _key = key.uppercase(), _rev = "", value = Item("new")))

            repo.single("new") shouldBe key
            repo.findById(key)?.resolve()?.name shouldBe "new"
        }

        "An insert with an upper-case 24-hex key stores and returns it in lower case" {
            val cache = DefaultEntityCache()
            val repo = createRepo(cache).apply { removeAll() }
            val key = hex()

            val inserted = repo.insert(New(_key = key.uppercase(), value = Item("new")))

            inserted._key shouldBe key
            inserted._id shouldBe "${repo.name}/$key"
            repo.single("new") shouldBe key
            cache.getOrPut<Stored<Item>>("${repo.name}/$key") { null }?.resolve()?.name shouldBe "new"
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
