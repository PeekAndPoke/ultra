package io.peekandpoke.monko

import com.mongodb.client.model.IndexOptions
import com.mongodb.kotlin.client.coroutine.MongoClient
import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.peekandpoke.monko.lang.property
import io.peekandpoke.ultra.reflection.kType
import io.peekandpoke.ultra.vault.Database
import io.peekandpoke.ultra.vault.NullEntityCache
import io.peekandpoke.ultra.vault.VaultHookScope
import org.bson.Document
import java.util.concurrent.TimeUnit

/**
 * Index definitions are compared by their full shape against a real MongoDB: validateIndexes() reports a changed
 * index, ensure rebuilds a changed TTL on an existing collection, and an unchanged definition is kept (ULTRA-00142).
 */
class MonkoIndexShapeSpec : FreeSpec() {

    data class Item(val name: String, val email: String, val code: String?, val tag: String?, val expiresAt: Long)

    private class ShapeRepo(
        driver: MonkoDriver,
        name: String,
        var definition: MonkoIndexBuilder<Item>.() -> Unit,
    ) : MonkoRepository<Item>(name = name, storedType = kType(), driver = driver) {
        override fun MonkoIndexBuilder<Item>.buildIndexes() = definition()

        /** Runs the ensure step and returns its results, which ensureIndexes() only logs. */
        suspend fun ensureShapes(): List<MonkoIndexBuilder.EnsureResult> =
            MonkoIndexBuilder(this).apply { definition() }.create(driver, name)

        suspend fun deployed(): List<Document> = driver.listIndexes(name).filter { it["name"] != "_id_" }

        suspend fun deployed(index: String): Document = deployed().firstOrNull { it["name"] == index }.shouldNotBeNull()

        suspend fun drop() = driver.database.getCollection<Document>(name).drop()
    }

    private val config = MongoDbConfig.forUnitTests

    private val driver: MonkoDriver by lazy {
        val client: MongoClient = config.toMongoClient()

        MonkoDriver(
            lazyCodec = lazy {
                MonkoCodec(
                    config = getMonkoDefaultSlumberConfig(),
                    database = Database.withNoRepos,
                    entityCache = NullEntityCache,
                )
            },
            lazyClient = lazy { client },
            lazyDatabase = lazy { client.getDatabase(config.database) },
            hookScope = VaultHookScope.Inline(),
        )
    }

    /** A fresh, empty collection. */
    private suspend fun freshRepo(name: String, definition: MonkoIndexBuilder<Item>.() -> Unit): ShapeRepo {
        driver.database.getCollection<Document>(name).drop()
        driver.database.createCollection(name)

        return ShapeRepo(driver, name, definition)
    }

    init {
        "on a pre-existing collection" - {

            "a definition that became unique is reported by validateIndexes(), KEPT by ensure with its differences" {
                val repo = freshRepo("monko_index_shape_unique") {
                    persistentIndex { name("idx-email"); field { it.property<String>("email") } }
                }
                repo.ensureShapes().single().shouldBeInstanceOf<MonkoIndexBuilder.EnsureResult.Ensured>()

                repo.definition = { uniqueIndex { name("idx-email"); field { it.property<String>("email") } } }

                repo.validateIndexes().let {
                    it.healthyIndexes.shouldBeEmpty()
                    it.missingIndexes.map { i -> i.name } shouldContainExactly listOf("idx-email")
                    it.excessIndexes.map { i -> i.name } shouldContainExactly listOf("idx-email")
                }

                // Kept, with the differences (MonkoRepository logs them as a WARNING)
                repo.ensureShapes().single().shouldBeInstanceOf<MonkoIndexBuilder.EnsureResult.Kept>()
                    .differences shouldContainExactly listOf("unique: defined true, deployed false")
                repo.deployed("idx-email")["unique"] shouldBe null

                // Rebuilding is explicit
                repo.recreateIndexes()
                repo.deployed("idx-email")["unique"] shouldBe true
                repo.validateIndexes().missingIndexes.shouldBeEmpty()

                repo.drop()
            }

            "a definition with another TTL is reported by validateIndexes() and kept by ensure" {
                val repo = freshRepo("monko_index_shape_ttl") { ttlIndex { field { it.property<Long>("expiresAt") } } }
                repo.ensureShapes().single().shouldBeInstanceOf<MonkoIndexBuilder.EnsureResult.Ensured>()

                repo.definition = { ttlIndex { field { it.property<Long>("expiresAt") }; expireAfter(3600) } }

                repo.validateIndexes().missingIndexes.map { it.name } shouldContainExactly listOf("ttl-expiresAt")
                repo.ensureShapes().single().shouldBeInstanceOf<MonkoIndexBuilder.EnsureResult.Kept>()
                    .differences shouldContainExactly listOf("expireAfterSeconds: defined 3600, deployed 0")
                (repo.deployed("ttl-expiresAt")["expireAfterSeconds"] as Number).toLong() shouldBe 0L

                repo.drop()
            }

            "a definition whose KEYS changed is rebuilt by ensure, as before" {
                val repo = freshRepo("monko_index_shape_keys") {
                    persistentIndex { name("idx"); field { it.property<String>("email") } }
                }
                repo.ensureShapes()

                repo.definition = { persistentIndex { name("idx"); field { it.property<String>("tag") } } }
                repo.ensureShapes().single().shouldBeInstanceOf<MonkoIndexBuilder.EnsureResult.ReCreated>()
                (repo.deployed("idx")["key"] as Document).keys.toList() shouldBe listOf("tag")

                repo.drop()
            }

            "a keys rebuild the server refuses puts the old index back" {
                val repo = freshRepo("monko_index_shape_refused") {
                    persistentIndex { name("idx"); field { it.property<String>("email") } }
                }
                repo.ensureShapes()
                // Two documents with the same tag: a unique index cannot be built over them.
                val coll = driver.database.getCollection<Document>("monko_index_shape_refused")
                coll.insertOne(Document("tag", "twin"))
                coll.insertOne(Document("tag", "twin"))

                repo.definition = { uniqueIndex { name("idx"); field { it.property<String>("tag") } } }

                repo.ensureShapes().single().shouldBeInstanceOf<MonkoIndexBuilder.EnsureResult.Error>().let {
                    it.restoredIndex.shouldNotBeNull()["name"] shouldBe "idx"
                    it.restoreError shouldBe null
                }

                // ensureIndexes() as well: the old index survives, validateIndexes() reports the new one missing.
                repo.ensureIndexes()
                (repo.deployed("idx")["key"] as Document).keys.toList() shouldBe listOf("email")
                repo.validateIndexes().missingIndexes.map { it.name } shouldContainExactly listOf("idx")

                repo.drop()
            }

            "the restore puts an index back exactly as listIndexes reported it" {
                val repo = freshRepo("monko_index_shape_restore") {}
                val name = "monko_index_shape_restore"
                driver.createIndex(name, Document("email", 1), IndexOptions().name("u").unique(true).sparse(true))
                driver.createIndex(
                    name, Document("tag", 1),
                    IndexOptions().name("p").unique(true).partialFilterExpression(Document("tag", Document("\$type", "string"))),
                )
                driver.createIndex(name, Document("expiresAt", 1), IndexOptions().name("t").expireAfter(3600, TimeUnit.SECONDS))
                val reported = repo.deployed()

                val def = MonkoIndexBuilder(repo).apply { persistentIndex { field { it.property<String>("email") } } }
                    .getIndexDefinitions().single()
                reported.forEach { old ->
                    driver.dropIndex(name, old["name"].toString())
                    def.restore(driver, name, old)
                }

                fun specs(indexes: List<Document>) = indexes.map { Document(it).apply { remove("v") } }.toSet()
                specs(repo.deployed()) shouldBe specs(reported)
                reported.map { it["name"] } shouldContainExactlyInAnyOrder listOf("u", "p", "t")

                repo.drop()
            }

            "a re-create whose old index is already gone (a concurrent start dropped it) goes on" {
                val repo = freshRepo("monko_index_shape_gone") {
                    persistentIndex { name("idx"); field { it.property<String>("email") } }
                }
                repo.ensureShapes()
                val stale = repo.deployed("idx")
                driver.dropIndex("monko_index_shape_gone", "idx")

                val def = MonkoIndexBuilder(repo).apply {
                    persistentIndex { name("idx"); field { it.property<String>("tag") } }
                }.getIndexDefinitions().single()

                def.reCreate(driver, "monko_index_shape_gone", stale)
                    .shouldBeInstanceOf<MonkoIndexBuilder.EnsureResult.ReCreated>()
                (repo.deployed("idx")["key"] as Document).keys.toList() shouldBe listOf("tag")

                repo.drop()
            }

            "unchanged definitions of every shape the repo declares are kept, not rebuilt" {
                // The shapes in use: persistent, compound, unique, unique + sparse, unique + partial filter, TTL.
                val repo = freshRepo("monko_index_shape_kept") {
                    persistentIndex { field { it.property<String>("name") } }
                    persistentIndex { field { it.property<String>("name") }; field { it.property<String>("email") } }
                    uniqueIndex { field { it.property<String>("email") } }
                    uniqueIndex { field { it.property<String>("code") }; sparse() }
                    uniqueIndex {
                        field { it.property<String>("tag") }
                        partial(Document("tag", Document("\$type", "string")))
                    }
                    ttlIndex { field { it.property<Long>("expiresAt") } }
                }
                repo.ensureShapes().forEach { it.shouldBeInstanceOf<MonkoIndexBuilder.EnsureResult.Ensured>() }
                val before = repo.deployed().map { it["name"] }

                // Ensured again: createIndex accepted the identical spec, nothing was dropped.
                repo.ensureShapes().forEach { it.shouldBeInstanceOf<MonkoIndexBuilder.EnsureResult.Ensured>() }
                repo.deployed().map { it["name"] } shouldBe before

                repo.validateIndexes().let {
                    it.healthyIndexes.map { i -> i.name } shouldContainExactlyInAnyOrder before
                    it.missingIndexes.shouldBeEmpty()
                    it.excessIndexes.shouldBeEmpty()
                }

                repo.drop()
            }
        }
    }
}
