package io.peekandpoke.monko

import com.mongodb.MongoCommandException
import com.mongodb.client.model.Filters
import com.mongodb.kotlin.client.coroutine.MongoClient
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import io.peekandpoke.monko.MonkoIndexBuilder.TtlIndexBuilder
import io.peekandpoke.monko.lang.property
import io.peekandpoke.ultra.log.NullLog
import io.peekandpoke.ultra.reflection.kType
import io.peekandpoke.ultra.vault.Database
import io.peekandpoke.ultra.vault.NullEntityCache
import io.peekandpoke.ultra.vault.VaultHookScope
import io.peekandpoke.ultra.vault.value
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.withTimeoutOrNull
import org.bson.Document
import org.bson.types.ObjectId
import java.util.Date
import kotlin.time.Duration.Companion.seconds

/**
 * ULTRA-00371: a TTL index over an epoch-seconds field ([TtlIndexBuilder.fromEpochSeconds]) covers `_ttl`, a BSON
 * Date copy that every insert and save writes, so the server's TTL monitor deletes the document. Rows written before
 * (no `_ttl`) stay until deleted by hand.
 */
class MonkoTtlSpec : FreeSpec() {

    data class Item(val name: String, val expiresAt: Long?)

    private class TtlRepo(
        driver: MonkoDriver,
        name: String,
        var definition: MonkoIndexBuilder<Item>.() -> Unit = { ttlIndex { fromEpochSeconds { it.property<Long?>("expiresAt") } } },
    ) : MonkoRepository<Item>(name = name, storedType = kType(), driver = driver) {
        override fun MonkoIndexBuilder<Item>.buildIndexes() = definition()

        /** Runs the ensure step and returns its results, which ensureIndexes() only logs. */
        suspend fun ensureShapes(): List<MonkoIndexBuilder.EnsureResult> =
            MonkoIndexBuilder(this).apply { definition() }.create(driver, name)

        val collection get() = driver.database.getCollection<Document>(name)

        suspend fun raw(key: String): Document =
            collection.find(Filters.eq("_id", ObjectId(key))).firstOrNull().shouldNotBeNull()

        suspend fun deployed(): List<Document> = driver.listIndexes(name).filter { it["name"] != "_id_" }
    }

    private val config = MongoDbConfig.forUnitTests

    private val client: MongoClient by lazy { config.toMongoClient() }

    private val driver: MonkoDriver by lazy {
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
            log = NullLog,
            hookScope = VaultHookScope.Inline(),
        )
    }

    /** A fresh, empty collection. */
    private suspend fun freshRepo(name: String): TtlRepo {
        driver.database.getCollection<Document>(name).drop()
        driver.database.createCollection(name)

        return TtlRepo(driver, name)
    }

    private fun nowSeconds() = System.currentTimeMillis() / 1000

    /** [doc] carries `_ttl`, the BSON Date of [expiresAt] epoch seconds. */
    private fun shouldHaveTtlDate(doc: Document, expiresAt: Long) {
        doc["_ttl"].shouldBeInstanceOf<Date>().time shouldBe expiresAt * 1000
    }

    init {
        "The definition" - {
            val repo = TtlRepo(driver, "monko_ttl_definition")

            "covers _ttl and keeps the name of the epoch-seconds field" {
                val ttl = MonkoIndexBuilder(repo).apply {
                    ttlIndex { fromEpochSeconds { it.property<Long?>("expiresAt") }; expireAfter(60) }
                }.getIndexDefinitions().single()

                ttl.getFieldPaths() shouldContainExactly listOf("_ttl")
                ttl.getEffectiveName() shouldBe "ttl-expiresAt"
                ttl.getIndexDetails().fields shouldContainExactly listOf("_ttl")
            }

            "refuses a second epoch-seconds TTL index in one repository" {
                val error = runCatching {
                    MonkoIndexBuilder(repo).apply {
                        ttlIndex { fromEpochSeconds { it.property<Long?>("expiresAt") } }
                        ttlIndex { fromEpochSeconds { it.property<Long>("other") } }
                    }
                }.exceptionOrNull().shouldBeInstanceOf<IllegalStateException>()

                error.message shouldContain "One fromEpochSeconds TTL index per repository"
            }

            "refuses a field beside the epoch seconds, in either order" {
                runCatching {
                    MonkoIndexBuilder(repo).ttlIndex {
                        fromEpochSeconds { it.property<Long?>("expiresAt") }
                        field { it.property<String>("name") }
                    }
                }.exceptionOrNull().shouldBeInstanceOf<IllegalStateException>()

                runCatching {
                    MonkoIndexBuilder(repo).ttlIndex {
                        field { it.property<String>("name") }
                        fromEpochSeconds { it.property<Long?>("expiresAt") }
                    }
                }.exceptionOrNull().shouldBeInstanceOf<IllegalStateException>()
            }
        }

        "The Date copy" - {
            "is the epoch seconds as millis, also on a nested field" {
                withTtlDate(Document("expiresAt", 1_700_000_000L), "expiresAt")["_ttl"] shouldBe
                        Date(1_700_000_000_000L)

                withTtlDate(Document("validity", Document("until", 42)), "validity.until")["_ttl"] shouldBe Date(42_000L)
            }

            "is removed while the field is null or missing, and far-future seconds do not overflow" {
                withTtlDate(Document("expiresAt", null).append("_ttl", Date(1)), "expiresAt").containsKey("_ttl") shouldBe
                        false
                withTtlDate(Document("other", 1).append("_ttl", Date(1)), "expiresAt").containsKey("_ttl") shouldBe false

                withTtlDate(Document("expiresAt", Long.MAX_VALUE), "expiresAt")["_ttl"] shouldBe
                        Date(Long.MAX_VALUE / 1000 * 1000)
            }

            "is not written without an epoch-seconds TTL index" {
                withTtlDate(Document("expiresAt", 1L), null).containsKey("_ttl") shouldBe false
            }
        }

        "On a real MongoDB" - {

            "insert and save write the Date copy, it follows expiresAt, and reading ignores it" {
                val repo = freshRepo("monko_ttl_writes")
                val expiresAt = nowSeconds() + 3600

                val inserted = repo.insert(Item(name = "a", expiresAt = expiresAt))
                shouldHaveTtlDate(repo.raw(inserted._key), expiresAt)

                val saved = repo.save(inserted.modify { it.copy(expiresAt = expiresAt + 60) })
                shouldHaveTtlDate(repo.raw(saved._key), expiresAt + 60)

                // Read back by id and by a query: the extra field is not part of the entity
                repo.findById(saved._key).shouldNotBeNull().value shouldBe Item(name = "a", expiresAt = expiresAt + 60)
                repo.findAll().toList().map { it.value } shouldContainExactly listOf(saved.value)

                // A null expiry: no copy, the document never expires
                repo.save(saved.modify { it.copy(expiresAt = null) })
                repo.raw(saved._key).containsKey("_ttl") shouldBe false

                repo.collection.drop()
            }

            "save of a legacy document with a slash in its _id writes the Date copy too (ULTRA-00111)" {
                val repo = freshRepo("monko_ttl_legacy_slash_key")
                val expiresAt = nowSeconds() + 3600
                val key = "legacy/a"

                // Written verbatim before keys were checked: raw, through the driver, without _ttl
                repo.collection.insertOne(Document(mapOf("_id" to key, "name" to "a", "expiresAt" to expiresAt)))

                val loaded = repo.find { filter(Filters.eq("_id", key)) }.toList().single()
                repo.save(loaded.modify { it.copy(expiresAt = expiresAt + 60) })

                val raw = repo.collection.find(Filters.eq("_id", key)).firstOrNull().shouldNotBeNull()
                shouldHaveTtlDate(raw, expiresAt + 60)

                repo.collection.drop()
            }

            "the index covers _ttl" {
                val repo = freshRepo("monko_ttl_index")

                repo.ensureShapes().single().shouldBeInstanceOf<MonkoIndexBuilder.EnsureResult.Ensured>()

                repo.deployed().single().let {
                    it["name"] shouldBe "ttl-expiresAt"
                    (it["key"] as Document).keys.toList() shouldContainExactly listOf("_ttl")
                    (it["expireAfterSeconds"] as Number).toLong() shouldBe 0L
                }

                repo.collection.drop()
            }

            "on a pre-existing collection, the old TTL index on expiresAt is rebuilt on _ttl, none is left behind" {
                val repo = freshRepo("monko_ttl_pre_existing")
                repo.definition = { ttlIndex { field { it.property<Long?>("expiresAt") } } }
                repo.ensureShapes()
                (repo.deployed().single()["key"] as Document).keys.toList() shouldContainExactly listOf("expiresAt")

                repo.definition = { ttlIndex { fromEpochSeconds { it.property<Long?>("expiresAt") } } }

                // Same name, other keys: ensure drops the old index and creates the new one in its place
                repo.ensureShapes().single().shouldBeInstanceOf<MonkoIndexBuilder.EnsureResult.ReCreated>()
                repo.deployed().single().let {
                    it["name"] shouldBe "ttl-expiresAt"
                    (it["key"] as Document).keys.toList() shouldContainExactly listOf("_ttl")
                }
                repo.validateIndexes().let {
                    it.healthyIndexes.map { i -> i.name } shouldContainExactly listOf("ttl-expiresAt")
                    it.missingIndexes.shouldBeEmpty()
                    it.excessIndexes.shouldBeEmpty()
                }

                // The next start finds it as defined (a create of the same index is a no-op)
                repo.ensureShapes().single().shouldBeInstanceOf<MonkoIndexBuilder.EnsureResult.Ensured>()
                repo.deployed().map { it["name"] } shouldContainExactly listOf("ttl-expiresAt")

                repo.collection.drop()
            }

            "the server deletes an expired document; a live one and an old one without _ttl stay" {
                val repo = freshRepo("monko_ttl_monitor")
                repo.ensureIndexes()

                val admin = client.getDatabase("admin")
                // The monitor runs every 60 s by default; lowered to 1 s on this SHARED server for speed. Another
                // worktree's run may overlap: one that finds it lowered already leaves it alone, and the restore
                // sets the server default 60, never a value read (which could be another run's 1). A killed JVM
                // leaves 1 s behind; harmless, only documents with `_ttl` expire sooner. The bound is 75 s
                // either way (the poll ends as soon as the row is gone), so a restore by another run mid-wait
                // cannot fail this one.
                val before = try {
                    (admin.runCommand(Document("getParameter", 1).append("ttlMonitorSleepSecs", 1))
                            ["ttlMonitorSleepSecs"] as? Number)?.toInt()
                } catch (e: MongoCommandException) {
                    null
                }
                val lowered = before != null && before > 1 && try {
                    admin.runCommand(Document("setParameter", 1).append("ttlMonitorSleepSecs", 1))
                    true
                } catch (e: MongoCommandException) {
                    false
                }

                try {
                    val expired = repo.insert(Item(name = "expired", expiresAt = nowSeconds() - 60))
                    val live = repo.insert(Item(name = "live", expiresAt = nowSeconds() + 3600))
                    // A row written before the fix: expired, but without the Date copy
                    val old = ObjectId()
                    repo.collection.insertOne(Document("_id", old).append("name", "old").append("expiresAt", nowSeconds() - 60))

                    val deleted = withTimeoutOrNull(75.seconds) {
                        while (repo.collection.countDocuments(Filters.eq("_id", ObjectId(expired._key))) > 0) {
                            delay(500)
                        }
                        true
                    }
                    withClue("ttlMonitorSleepSecs lowered: $lowered") { deleted shouldBe true }

                    repo.findAll().toList().map { it.value.name } shouldContainExactlyInAnyOrder listOf("live", "old")
                    repo.raw(live._key)

                    // The documented clean-up of the old rows: no _ttl and expiresAt (epoch SECONDS) in the past
                    repo.collection.deleteMany(
                        Filters.and(Filters.exists("_ttl", false), Filters.lt("expiresAt", nowSeconds()))
                    ).deletedCount shouldBe 1L
                    repo.findAll().toList().map { it.value.name } shouldContainExactly listOf("live")
                } finally {
                    if (lowered) {
                        admin.runCommand(Document("setParameter", 1).append("ttlMonitorSleepSecs", 60))
                    }
                    repo.collection.drop()
                }
            }
        }
    }
}
