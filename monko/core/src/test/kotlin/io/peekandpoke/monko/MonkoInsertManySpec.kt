package io.peekandpoke.monko

import com.mongodb.ConnectionString
import com.mongodb.ErrorCategory
import com.mongodb.MongoBulkWriteException
import com.mongodb.MongoClientSettings
import com.mongodb.ServerAddress
import com.mongodb.bulk.BulkWriteError
import com.mongodb.bulk.BulkWriteResult
import com.mongodb.bulk.WriteConcernError
import com.mongodb.client.model.Filters
import com.mongodb.client.model.IndexOptions
import com.mongodb.event.CommandListener
import com.mongodb.event.CommandStartedEvent
import com.mongodb.kotlin.client.coroutine.MongoClient
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import io.peekandpoke.monko.lang.property
import io.peekandpoke.ultra.log.NullLog
import io.peekandpoke.ultra.reflection.kType
import io.peekandpoke.ultra.vault.Database
import io.peekandpoke.ultra.vault.DefaultEntityCache
import io.peekandpoke.ultra.vault.EntityCache
import io.peekandpoke.ultra.vault.New
import io.peekandpoke.ultra.vault.Repository
import io.peekandpoke.ultra.vault.Repository.Hooks
import io.peekandpoke.ultra.vault.Storable
import io.peekandpoke.ultra.vault.Stored
import io.peekandpoke.ultra.vault.VaultHookScope
import io.peekandpoke.ultra.vault.value
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.toList
import org.bson.BsonDocument
import org.bson.Document
import org.bson.types.ObjectId
import java.util.Collections
import java.util.Date
import java.util.UUID

/**
 * [MonkoDriver.insertMany] writes a batch with one round trip, and [MonkoRepository.insertMany] runs the hooks, the
 * TTL date copy (ULTRA-00371) and the entity cache (ULTRA-00372) as a single insert does. Needs MongoDB.
 */
class MonkoInsertManySpec : FreeSpec() {

    data class Item(val name: String, val expiresAt: Long? = null)

    /** Upper-cases the name on the way in. */
    class Shouting : Hooks.OnBeforeSave<Item> {
        override fun <X : Item> onBeforeSave(repo: Repository<Item>, storable: Storable<Item>): Storable<X> {
            val item = storable.asStored.value

            @Suppress("UNCHECKED_CAST")
            return storable.withValue(item.copy(name = item.name.uppercase())) as Storable<X>
        }
    }

    /** Records every entity it is told about. */
    class Recording : Hooks.OnAfterSave<Item> {
        val received: MutableList<Stored<Item>> = Collections.synchronizedList(mutableListOf())

        override suspend fun <X : Item> onAfterSave(repo: Repository<Item>, stored: Stored<X>) {
            received.add(stored)
        }
    }

    class ItemsRepo(driver: MonkoDriver, name: String, val recording: Recording = Recording()) :
        MonkoRepository<Item>(
            name = name,
            storedType = kType(),
            driver = driver,
            hooks = Hooks.of(Shouting(), recording),
        ) {
        override fun MonkoIndexBuilder<Item>.buildIndexes() {
            ttlIndex { fromEpochSeconds { it.property<Long?>("expiresAt") } }
        }

        suspend fun batch(values: List<New<Item>>): List<Stored<Item>> = insertMany(values)

        val collection get() = driver.database.getCollection<Document>(name)
    }

    private val config = MongoDbConfig.forUnitTests

    /** Every command the client sends, by name and collection. */
    private val commands: MutableList<String> = Collections.synchronizedList(mutableListOf())

    private val client: MongoClient by lazy {
        MongoClient.create(
            MongoClientSettings.builder()
                .applyConnectionString(ConnectionString(config.connectionString.value))
                .addCommandListener(object : CommandListener {
                    override fun commandStarted(event: CommandStartedEvent) {
                        val target = event.command[event.commandName]
                        commands.add("${event.commandName}:${target?.takeIf { it.isString }?.asString()?.value}")
                    }
                })
                .build()
        )
    }

    private fun driver(entityCache: EntityCache = DefaultEntityCache()) = MonkoDriver(
        lazyCodec = lazy {
            MonkoCodec(
                config = getMonkoDefaultSlumberConfig(),
                database = Database.withNoRepos,
                entityCache = entityCache,
            )
        },
        lazyClient = lazy { client },
        lazyDatabase = lazy { client.getDatabase(config.database) },
        log = NullLog,
        hookScope = VaultHookScope.Inline(),
    )

    /** A fresh, empty collection. */
    private suspend fun fresh(name: String, entityCache: EntityCache = DefaultEntityCache()): ItemsRepo {
        val driver = driver(entityCache)
        driver.database.getCollection<Document>(name).drop()
        driver.database.createCollection(name)

        return ItemsRepo(driver, name)
    }

    private fun insertsInto(collection: String) = commands.count { it == "insert:$collection" }

    init {
        "MonkoDriver.insertMany" - {

            "writes every value with one round trip and returns them in order, under their keys" {
                val repo = fresh("monko_insert_many_order")
                val driver = driver()
                val before = insertsInto(repo.name)

                val result = driver.insertMany(
                    collection = repo.name,
                    values = listOf("k1" to Item("a"), null to Item("b"), "k3" to Item("c")),
                )

                insertsInto(repo.name) - before shouldBe 1
                result.map { it.value } shouldContainExactly listOf(Item("a"), Item("b"), Item("c"))
                result[0]._key shouldBe "k1"
                result[0]._id shouldBe "${repo.name}/k1"
                ObjectId.isValid(result[1]._key) shouldBe true
                result[1]._id shouldBe "${repo.name}/${result[1]._key}"
                result[2]._key shouldBe "k3"

                repo.findById("k1").shouldNotBeNull().value shouldBe Item("a")
                repo.findById(result[1]._key).shouldNotBeNull().value shouldBe Item("b")
                repo.findById("k3").shouldNotBeNull().value shouldBe Item("c")

                repo.collection.drop()
            }

            "sends nothing for an empty list" {
                val before = commands.size

                driver().insertMany<Item>(collection = "monko_insert_many_empty", values = emptyList()) shouldBe
                        emptyList()

                commands.size shouldBe before
            }

            "hands every document to beforeWrite" {
                val repo = fresh("monko_insert_many_before_write")

                driver().insertMany(
                    collection = repo.name,
                    values = listOf("a" to Item("a"), "b" to Item("b")),
                    beforeWrite = { it["marked"] = true },
                )

                repo.collection.find().toList().map { it["marked"] } shouldContainExactly listOf(true, true)

                repo.collection.drop()
            }

            "puts every written entity into the request's entity cache" {
                val repo = fresh("monko_insert_many_cache")
                val cache = DefaultEntityCache()

                val result = driver(cache).insertMany(
                    collection = repo.name,
                    values = listOf("a" to Item("a"), null to Item("b")),
                )

                result.forEach { stored ->
                    cache.getOrPut<Stored<Item>>(stored._id) { null } shouldBe stored
                }

                repo.collection.drop()
            }

            "a duplicate key fails as MonkoQueryException with code 11000, without quoting the key" {
                val repo = fresh("monko_insert_many_duplicate")
                val driver = driver()
                val secret = "monko-secret-${UUID.randomUUID()}"
                repo.collection.createIndex(Document("name", 1), IndexOptions().unique(true).name("unique-name"))

                val error = shouldThrow<MonkoQueryException> {
                    driver.insertMany(collection = repo.name, values = listOf(null to Item(secret), null to Item(secret)))
                }

                error.stackTraceToString() shouldNotContain secret
                error.cause.shouldBeNull()
                error.operation shouldBe "insertMany"
                error.code shouldBe 11000
                error.category shouldBe ErrorCategory.DUPLICATE_KEY

                repo.collection.drop()
            }
        }

        "MonkoDriver.insertMany with keys of 24 hex characters (ULTRA-00376)" - {

            "writes each as its ObjectId, in either case, and returns and caches it under the lower-case key" {
                val repo = fresh("monko_insert_many_hex")
                val cache = DefaultEntityCache()
                val lower = ObjectId().toHexString()
                val upper = ObjectId().toHexString()

                val result = driver(cache).insertMany(
                    collection = repo.name,
                    values = listOf(lower to Item("a"), upper.uppercase() to Item("b"), "plain" to Item("c")),
                )

                result.map { it._key } shouldContainExactly listOf(lower, upper, "plain")
                repo.collection.find().toList().map { it["_id"] } shouldContainExactly
                        listOf(ObjectId(lower), ObjectId(upper), "plain")
                cache.getOrPut<Stored<Item>>("${repo.name}/$upper") { null }.shouldNotBeNull().value shouldBe Item("b")
                cache.getOrPut<Stored<Item>>("${repo.name}/${upper.uppercase()}") { null }.shouldBeNull()

                repo.collection.drop()
            }

            "a mixed-case key is written as its ObjectId and read back in lower case" {
                val repo = fresh("monko_insert_many_hex_mixed")
                val key = "ab" + ObjectId().toHexString().substring(2)
                val mixed = "Ab" + key.substring(2)

                driver().insertMany(collection = repo.name, values = listOf(mixed to Item("m")))
                    .single()._key shouldBe key

                repo.collection.find().toList().map { it["_id"] } shouldContainExactly listOf(ObjectId(key))

                repo.collection.drop()
            }

            "a key stored as a legacy String, in any case, fails the batch with code 11000 before anything is sent" {
                val repo = fresh("monko_insert_many_hex_legacy")
                val legacy = ObjectId().toHexString()
                repo.collection.insertOne(Document("_id", legacy.uppercase()).append("name", "legacy"))
                val before = insertsInto(repo.name)

                shouldThrow<MonkoQueryException> {
                    driver().insertMany(
                        collection = repo.name,
                        values = listOf(ObjectId().toHexString() to Item("a"), legacy to Item("b")),
                    )
                }.code shouldBe 11000

                insertsInto(repo.name) - before shouldBe 0
                repo.collection.countDocuments() shouldBe 1L

                repo.collection.drop()
            }

            "the legacy String lookup runs in chunks and still finds a clash in a later chunk, before anything is sent" {
                val repo = fresh("monko_insert_many_hex_chunks")
                val legacy = ObjectId().toHexString()
                repo.collection.insertOne(Document("_id", legacy).append("name", "legacy"))
                val driver = driver().apply { legacyCheckChunkKeys = 2 }
                val countsBefore = commands.count { it == "aggregate:${repo.name}" }
                val before = insertsInto(repo.name)

                shouldThrow<MonkoQueryException> {
                    driver.insertMany(
                        collection = repo.name,
                        values = listOf(
                            ObjectId().toHexString() to Item("a"),
                            ObjectId().toHexString() to Item("b"),
                            ObjectId().toHexString() to Item("c"),
                            legacy.uppercase() to Item("d"),
                        ),
                    )
                }.code shouldBe 11000

                // Two lookups (countDocuments runs as an aggregate), no insert
                commands.count { it == "aggregate:${repo.name}" } - countsBefore shouldBe 2
                insertsInto(repo.name) - before shouldBe 0
                repo.collection.countDocuments() shouldBe 1L

                repo.collection.drop()
            }

            "a key stored as an ObjectId fails the batch at it, the documents before it stay written" {
                val repo = fresh("monko_insert_many_hex_partial")
                val cache = DefaultEntityCache()
                val existing = ObjectId().toHexString()
                val first = ObjectId().toHexString()
                repo.collection.insertOne(Document("_id", ObjectId(existing)).append("name", "there"))

                var partial: List<Stored<Item>> = emptyList()
                shouldThrow<MonkoQueryException> {
                    driver(cache).insertMany(
                        collection = repo.name,
                        values = listOf(first.uppercase() to Item("a"), existing to Item("b"), "after" to Item("c")),
                        onPartialWrite = { partial = it },
                    )
                }.code shouldBe 11000

                partial.map { it._key } shouldContainExactly listOf(first)
                cache.getOrPut<Stored<Item>>("${repo.name}/$first") { null }.shouldNotBeNull().value shouldBe Item("a")
                repo.collection.find().toList().map { it["_id"] }.toSet() shouldBe
                        setOf(ObjectId(existing), ObjectId(first))

                repo.collection.drop()
            }
        }

        "MonkoQueryException.of a bulk write" - {

            "takes the code of the first write error" {
                val error = MongoBulkWriteException(
                    BulkWriteResult.acknowledged(0, 0, 0, 0, emptyList(), emptyList()),
                    listOf(BulkWriteError(11000, "E11000 duplicate key", BsonDocument(), 1)),
                    WriteConcernError(64, "WriteConcernFailed", "waiting for replication timed out", BsonDocument()),
                    ServerAddress(),
                    emptySet(),
                )

                MonkoQueryException.of("c", "insertMany", error).code shouldBe 11000
            }

            "takes the code of the write concern error when no write failed" {
                val error = MongoBulkWriteException(
                    BulkWriteResult.acknowledged(0, 0, 0, 0, emptyList(), emptyList()),
                    emptyList(),
                    WriteConcernError(64, "WriteConcernFailed", "waiting for replication timed out", BsonDocument()),
                    ServerAddress(),
                    emptySet(),
                )

                MonkoQueryException.of("c", "insertMany", error).code shouldBe 64
            }
        }

        "MonkoRepository.insertMany" - {

            "runs the before-save and after-save hooks for every entity and writes the TTL date copy" {
                val repo = fresh("monko_insert_many_repo")
                val expiresAt = System.currentTimeMillis() / 1000 + 3600
                val before = insertsInto(repo.name)

                val result = repo.batch(
                    listOf(New(Item("a", expiresAt = expiresAt), _key = "a"), New(Item("b", expiresAt = expiresAt + 1)))
                )

                insertsInto(repo.name) - before shouldBe 1
                result.map { it.value.name } shouldContainExactly listOf("A", "B")
                repo.recording.received.map { it._id } shouldContainExactly result.map { it._id }

                val raw = repo.collection.find(Filters.eq("_id", "a")).firstOrNull().shouldNotBeNull()
                raw["name"] shouldBe "A"
                raw["_ttl"].shouldBeInstanceOf<Date>().time shouldBe expiresAt * 1000

                repo.collection.drop()
            }

            "a failure part-way keeps what was written before it: cached and hooked, nothing for the rest" {
                val cache = DefaultEntityCache()
                val repo = fresh("monko_insert_many_partial", cache)
                repo.collection.createIndex(Document("name", 1), IndexOptions().unique(true).name("unique-name"))

                // Upper-cased by the hook: k1 collides with k0, so k0 is written and k1, k2 are not (ordered)
                shouldThrow<MonkoQueryException> {
                    repo.batch(
                        listOf(
                            New(Item("a"), _key = "k0"),
                            New(Item("A"), _key = "k1"),
                            New(Item("c"), _key = "k2"),
                        )
                    )
                }.code shouldBe 11000

                repo.collection.find().toList().map { it["_id"] } shouldContainExactly listOf("k0")
                repo.recording.received.map { it._id } shouldContainExactly listOf("${repo.name}/k0")
                cache.getOrPut<Stored<Item>>("${repo.name}/k0") { null }.shouldNotBeNull().value shouldBe Item("A")
                cache.getOrPut<Stored<Item>>("${repo.name}/k1") { null }.shouldBeNull()
                cache.getOrPut<Stored<Item>>("${repo.name}/k2") { null }.shouldBeNull()

                repo.collection.drop()
            }

            "refuses an id of another collection before writing anything" {
                val repo = fresh("monko_insert_many_ids")

                shouldThrow<IllegalArgumentException> {
                    repo.batch(listOf(New(Item("a"), _key = "a"), New(Item("b"), _id = "other/b", _key = "b")))
                }

                repo.collection.find().toList().shouldBeEmpty()

                repo.collection.drop()
            }
        }
    }
}
