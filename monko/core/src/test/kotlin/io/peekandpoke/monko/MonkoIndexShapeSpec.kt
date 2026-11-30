package io.peekandpoke.monko

import com.mongodb.client.model.IndexOptions
import com.mongodb.kotlin.client.coroutine.MongoClient
import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import io.peekandpoke.monko.lang.property
import io.peekandpoke.ultra.log.Log
import io.peekandpoke.ultra.log.LogLevel
import io.peekandpoke.ultra.log.NullLog
import io.peekandpoke.ultra.reflection.kType
import io.peekandpoke.ultra.vault.Database
import io.peekandpoke.ultra.vault.NullEntityCache
import io.peekandpoke.ultra.vault.VaultHookScope
import org.bson.Document
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/**
 * Index definitions are compared by their full shape against a real MongoDB: validateIndexes() reports a changed
 * index; ensure keeps one whose options or key directions changed (with a warning) and rebuilds only one whose key
 * names changed, putting the old one back if MongoDB refuses the new one. Logs carry codes, never the server's text
 * (ULTRA-00142, ULTRA-00300).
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

    /** Every line the driver logs, with its level. */
    private class CapturingLog : Log {
        val lines = CopyOnWriteArrayList<Pair<LogLevel, String>>()

        override fun log(level: LogLevel, message: String, error: Throwable?) {
            lines.add(level to listOfNotNull(message, error?.stackTraceToString()).joinToString("\n"))
        }
    }

    /** Seeded per JVM, so a value from an earlier run can never make a check pass by accident. */
    private val secret = "monko-index-secret-${UUID.randomUUID()}"

    private val config = MongoDbConfig.forUnitTests

    private val client: MongoClient by lazy { config.toMongoClient() }

    private fun driverWith(log: Log): MonkoDriver = MonkoDriver(
        lazyCodec = lazy {
            MonkoCodec(
                config = getMonkoDefaultSlumberConfig(),
                database = Database.withNoRepos,
                entityCache = NullEntityCache,
            )
        },
        lazyClient = lazy { client },
        lazyDatabase = lazy { client.getDatabase(config.database) },
        log = log,
        hookScope = VaultHookScope.Inline(),
    )

    private val driver: MonkoDriver by lazy { driverWith(NullLog) }

    /** A fresh, empty collection. */
    private suspend fun freshRepo(
        name: String,
        log: Log = NullLog,
        definition: MonkoIndexBuilder<Item>.() -> Unit,
    ): ShapeRepo {
        driver.database.getCollection<Document>(name).drop()
        driver.database.createCollection(name)

        return ShapeRepo(driverWith(log), name, definition)
    }

    init {
        "on a pre-existing collection" - {

            "a definition that became unique is reported by validateIndexes(), KEPT by ensure with its differences" {
                val log = CapturingLog()
                val repo = freshRepo("monko_index_shape_unique", log) {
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

                // ensureIndexes() logs that as a WARNING naming the index and the option
                log.lines.clear()
                repo.ensureIndexes()
                log.lines.filter { it.first == LogLevel.WARNING }.single().second.let {
                    it shouldContain "idx-email"
                    it shouldContain "unique: defined true, deployed false"
                }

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

            "a keys rebuild the server refuses puts the old index back and logs no stored value" {
                val log = CapturingLog()
                val repo = freshRepo("monko_index_shape_refused", log) {
                    persistentIndex { name("idx"); field { it.property<String>("email") } }
                }
                repo.ensureShapes()
                // Two documents with the same tag: a unique index cannot be built over them. An E11000 quotes it.
                val coll = driver.database.getCollection<Document>("monko_index_shape_refused")
                coll.insertOne(Document("tag", secret))
                coll.insertOne(Document("tag", secret))

                repo.definition = { uniqueIndex { name("idx"); field { it.property<String>("tag") } } }

                repo.ensureShapes().single().shouldBeInstanceOf<MonkoIndexBuilder.EnsureResult.Error>().let {
                    it.restoredIndex.shouldNotBeNull()["name"] shouldBe "idx"
                    it.restoreError shouldBe null
                    it.describe() shouldNotContain secret
                }

                // ensureIndexes() as well: the old index survives, validateIndexes() reports the new one missing,
                // and no log line quotes the stored value.
                log.lines.clear()
                repo.ensureIndexes()
                log.lines.any { it.first == LogLevel.WARNING && it.second.contains("idx") } shouldBe true
                log.lines.forEach { it.second shouldNotContain secret }
                (repo.deployed("idx")["key"] as Document).keys.toList() shouldBe listOf("email")
                repo.validateIndexes().missingIndexes.map { it.name } shouldContainExactly listOf("idx")

                repo.drop()
            }

            "a restore that fails too leaves neither index; neither describe() nor the log quotes a stored value" {
                val log = CapturingLog()
                val repo = freshRepo("monko_index_shape_restore_fails", log) {
                    persistentIndex { name("idx"); field { it.property<String>("email") } }
                }
                repo.ensureShapes()
                val coll = driver.database.getCollection<Document>("monko_index_shape_restore_fails")
                coll.insertOne(Document("email", secret).append("tag", secret))
                coll.insertOne(Document("email", secret).append("tag", secret))

                // The listing said the old index was unique (it was made so after the read, say): it cannot be
                // put back over the duplicate emails, and the new one is refused over the duplicate tags.
                val stale = Document(repo.deployed("idx")).append("unique", true)
                val def = MonkoIndexBuilder(repo).apply {
                    uniqueIndex { name("idx"); field { it.property<String>("tag") } }
                }.getIndexDefinitions().single()

                def.reCreate(driverWith(log), "monko_index_shape_restore_fails", stale)
                    .shouldBeInstanceOf<MonkoIndexBuilder.EnsureResult.Error>().let {
                        it.restoreError.shouldNotBeNull()
                        it.describe() shouldContain "putting the old index back FAILED"
                        it.describe() shouldNotContain secret
                    }
                repo.deployed().none { it["name"] == "idx" } shouldBe true

                // What ensureIndexes() logs for it: the class and the code only
                log.lines.clear()
                repo.definition = { uniqueIndex { name("idx"); field { it.property<String>("tag") } } }
                repo.ensureIndexes()
                log.lines.forEach { it.second shouldNotContain secret }

                repo.drop()
            }

            "a re-create from a stale listing does not drop an index another instance already rebuilt" {
                val repo = freshRepo("monko_index_shape_stale") {
                    persistentIndex { name("idx"); field { it.property<String>("email") } }
                }
                repo.ensureShapes()
                val stale = repo.deployed("idx")
                // Meanwhile another instance rebuilt it with the new keys
                driver.dropIndex("monko_index_shape_stale", "idx")
                driver.createIndex("monko_index_shape_stale", Document("tag", 1), IndexOptions().name("idx"))

                val def = MonkoIndexBuilder(repo).apply {
                    persistentIndex { name("idx"); field { it.property<String>("tag") } }
                }.getIndexDefinitions().single()

                def.reCreate(driver, "monko_index_shape_stale", stale)
                    .shouldBeInstanceOf<MonkoIndexBuilder.EnsureResult.Kept>()
                (repo.deployed("idx")["key"] as Document).keys.toList() shouldBe listOf("tag")

                repo.drop()
            }

            "another key direction is reported and kept, not rebuilt" {
                val log = CapturingLog()
                val repo = freshRepo("monko_index_shape_direction", log) {
                    persistentIndex { name("idx"); field { it.property<String>("email") } }
                }
                driver.createIndex("monko_index_shape_direction", Document("email", -1), IndexOptions().name("idx"))

                repo.validateIndexes().missingIndexes.map { it.name } shouldContainExactly listOf("idx")
                repo.ensureShapes().single().shouldBeInstanceOf<MonkoIndexBuilder.EnsureResult.Kept>()
                    .differences shouldContainExactly listOf("keys: defined [(email, 1)], deployed [(email, -1)]")
                (repo.deployed("idx")["key"] as Document)["email"] shouldBe -1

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

                // The drop by the stale key pattern answers 27 (IndexNotFound): counted as dropped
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
