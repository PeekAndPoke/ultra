package io.peekandpoke.karango.e2e

import com.arangodb.entity.IndexEntity
import com.arangodb.entity.IndexType
import com.arangodb.model.GeoIndexOptions
import com.arangodb.model.PersistentIndexOptions
import com.arangodb.model.TtlIndexOptions
import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import io.peekandpoke.karango.testdomain.TestPerson
import io.peekandpoke.karango.testdomain.TestPersonDetails
import io.peekandpoke.karango.testdomain.addresses
import io.peekandpoke.karango.testdomain.details
import io.peekandpoke.karango.testdomain.middleName
import io.peekandpoke.karango.testdomain.name
import io.peekandpoke.karango.testdomain.title
import io.peekandpoke.karango.vault.EntityRepository
import io.peekandpoke.karango.vault.KarangoDriver
import io.peekandpoke.karango.vault.KarangoIndexBuilder
import io.peekandpoke.karango.vault.KarangoIndexBuilder.Companion.matches
import io.peekandpoke.ultra.log.Log
import io.peekandpoke.ultra.log.LogLevel
import io.peekandpoke.ultra.reflection.kType
import io.peekandpoke.ultra.vault.New
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withTimeout
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Index definitions are compared by their full shape (type, fields, unique, sparse, TTL, ...), not by name and
 * fields only: validateIndexes() reports a changed index; ensureIndexes() keeps one whose options changed (with a
 * warning) and rebuilds only one whose fields changed, putting the old one back if the server refuses the new one.
 * Logs carry codes, never the server's text (ULTRA-00141, ULTRA-00300).
 */
@Suppress("ClassName")
class `E2E-IndexShape-Spec` : FreeSpec() {

    private class ShapeRepo(
        driver: KarangoDriver,
        name: String,
        var definition: KarangoIndexBuilder<TestPerson>.() -> Unit,
    ) : EntityRepository<TestPerson>(name = name, storedType = kType(), driver = driver) {
        override fun KarangoIndexBuilder<TestPerson>.buildIndexes() = definition()
    }

    /** Every line the driver logs, with its level. */
    private class CapturingLog : Log {
        val lines = CopyOnWriteArrayList<Pair<LogLevel, String>>()

        override fun log(level: LogLevel, message: String, error: Throwable?) {
            lines.add(level to listOfNotNull(message, error?.stackTraceToString()).joinToString("\n"))
        }
    }

    /** Seeded per JVM, so a value from an earlier run can never make a check pass by accident. */
    private val secret = "index-shape-secret-${UUID.randomUUID()}"

    /** A fresh collection: dropped if present, then created. */
    private suspend fun freshRepo(
        name: String,
        log: Log? = null,
        definition: KarangoIndexBuilder<TestPerson>.() -> Unit,
    ): ShapeRepo {
        val coll = karangoDriver.arangoDb.collection(name)
        if (coll.exists().await()) coll.drop().await()

        val driver = log?.let { karangoDriver.withLog(it) } ?: karangoDriver
        return ShapeRepo(driver, name, definition).also { it.ensureRepository() }
    }

    private suspend fun ShapeRepo.deployed(): List<IndexEntity> =
        getArangoCollection().indexes.await().filter { it.type != IndexType.primary }

    private suspend fun ShapeRepo.deployed(name: String): IndexEntity =
        deployed().firstOrNull { it.name == name }.shouldNotBeNull()

    private suspend fun ShapeRepo.drop() = getArangoCollection().drop().await()

    /** Builds the definitions of [block] against [repo], to compare them with deployed indexes. */
    private fun definitionsOf(repo: ShapeRepo, block: KarangoIndexBuilder<TestPerson>.() -> Unit) =
        KarangoIndexBuilder(repo).apply(block).getIndexDefinitions()

    /** An [IndexEntity] as the server reports it; it has no public constructor or setters. */
    private fun reported(
        name: String,
        type: IndexType,
        fields: List<String>,
        vararg options: Pair<String, Any?>,
    ): IndexEntity = IndexEntity().apply {
        (listOf("name" to name, "type" to type, "fields" to fields) + options).forEach { (field, value) ->
            IndexEntity::class.java.getDeclaredField(field).apply { isAccessible = true }.set(this, value)
        }
    }

    /** What ArangoDB 3.12 reports for a persistent index created without options (observed). */
    private val persistentDefaults = arrayOf(
        "unique" to false, "sparse" to false, "deduplicate" to true, "estimates" to true, "cacheEnabled" to false,
    )

    init {
        "matches() compares the shape, an unstated option counting as the server default" - {

            val repo = ShapeRepo(karangoDriver, "index_shape_unit") {}

            fun persistent(block: KarangoIndexBuilder.PersistentIndexBuilder<TestPerson>.() -> Unit) =
                definitionsOf(repo) { persistentIndex { field { name }; block() } }.single()

            fun ttl(block: KarangoIndexBuilder.TtlIndexBuilder<TestPerson>.() -> Unit) =
                definitionsOf(repo) { ttlIndex { field { name }; block() } }.single()

            "a plain definition matches the index the server reports for it" {
                persistent {}.matches(
                    reported("persistent-name", IndexType.persistent, listOf("name"), *persistentDefaults)
                ) shouldBe true
            }

            "an option the server does not report counts as its default" {
                persistent {}.matches(reported("persistent-name", IndexType.persistent, listOf("name"))) shouldBe true
            }

            "the legacy type names hash and skiplist are persistent indexes" {
                persistent {}.matches(
                    reported("persistent-name", IndexType.hash, listOf("name"), *persistentDefaults)
                ) shouldBe true
                persistent {}.matches(
                    reported("persistent-name", IndexType.skiplist, listOf("name"), *persistentDefaults)
                ) shouldBe true
            }

            "unique is compared" {
                persistent { options { unique(true) } }.matches(
                    reported("persistent-name", IndexType.persistent, listOf("name"), *persistentDefaults)
                ) shouldBe false

                persistent {}.matches(
                    reported("persistent-name", IndexType.persistent, listOf("name"), *persistentDefaults, "unique" to true)
                ) shouldBe false
            }

            "sparse is compared" {
                persistent { options { unique(true); sparse(true) } }.matches(
                    reported("persistent-name", IndexType.persistent, listOf("name"), *persistentDefaults, "unique" to true)
                ) shouldBe false

                persistent { options { unique(true); sparse(true) } }.matches(
                    reported(
                        "persistent-name", IndexType.persistent, listOf("name"),
                        *persistentDefaults, "unique" to true, "sparse" to true,
                    )
                ) shouldBe true
            }

            "deduplicate, estimates, cacheEnabled and storedValues are compared" {
                val deployed = reported("persistent-name", IndexType.persistent, listOf("name"), *persistentDefaults)

                persistent { options { deduplicate(false) } }.matches(deployed) shouldBe false
                persistent { options { estimates(false) } }.matches(deployed) shouldBe false
                persistent { options { cacheEnabled(true) } }.matches(deployed) shouldBe false
                persistent { options { storedValues("title") } }.matches(deployed) shouldBe false
            }

            "the type is compared" {
                persistent {}.matches(
                    reported("persistent-name", IndexType.ttl, listOf("name"), "expireAfter" to 0)
                ) shouldBe false
            }

            "the TTL expireAfter is compared" {
                val deployed = reported(
                    "ttl-name", IndexType.ttl, listOf("name"),
                    "expireAfter" to 0, "sparse" to true, "unique" to false, "estimates" to false,
                )

                ttl {}.matches(deployed) shouldBe true
                ttl { options { expireAfter(3600) } }.matches(deployed) shouldBe false
            }

            "name and fields are still compared" {
                persistent {}.matches(
                    reported("other-name", IndexType.persistent, listOf("name"), *persistentDefaults)
                ) shouldBe false
                persistent {}.matches(
                    reported("persistent-name", IndexType.persistent, listOf("other"), *persistentDefaults)
                ) shouldBe false
            }
        }

        "on a pre-existing collection" - {

            "a definition that became unique is reported by validateIndexes(), KEPT by ensureIndexes() with a warning" {
                val log = CapturingLog()
                val repo = freshRepo("index_shape_unique", log) { persistentIndex { field { name } } }
                repo.ensureIndexes()
                val before = repo.deployed("persistent-name")
                before.unique shouldBe false

                repo.definition = { persistentIndex { field { name }; options { unique(true) } } }

                repo.validateIndexes().let {
                    it.healthyIndexes.shouldBeEmpty()
                    it.missingIndexes.map { i -> i.name } shouldContainExactly listOf("persistent-name")
                    it.excessIndexes.map { i -> i.name } shouldContainExactly listOf("persistent-name")
                }

                // validateIndexes() names the differing option of the same-name pair
                log.lines.filter { it.second.contains("[MISSING]") }.single().second shouldContain
                        "unique: defined true, deployed false"

                // The ensure step keeps it and says how it differs, as a WARNING naming the index and the option
                definitionsOf(repo, repo.definition).single().create()
                    .shouldBeInstanceOf<KarangoIndexBuilder.EnsureResult.Kept>()
                    .differences shouldContainExactly listOf("unique: defined true, deployed false")

                log.lines.clear()
                repo.ensureIndexes()
                log.lines.filter { it.first == LogLevel.WARNING }.single().second.let {
                    it shouldContain "index_shape_unique::persistent-name"
                    it shouldContain "unique: defined true, deployed false"
                }

                repo.deployed("persistent-name").let {
                    it.id shouldBe before.id
                    it.unique shouldBe false
                }

                // Rebuilding is explicit
                repo.recreateIndexes()
                repo.deployed("persistent-name").unique shouldBe true
                repo.validateIndexes().missingIndexes.shouldBeEmpty()

                repo.drop()
            }

            "other option changes (sparse, TTL, deduplicate) are kept by ensureIndexes() too" {
                val repo = freshRepo("index_shape_options") {
                    persistentIndex { field { name }; options { unique(true) } }
                    persistentIndex { field { details.title } }
                    ttlIndex { field { addresses } }
                }
                repo.ensureIndexes()
                val before = repo.deployed().associate { it.name to it.id }

                repo.definition = {
                    persistentIndex { field { name }; options { unique(true); sparse(true) } }
                    persistentIndex { field { details.title }; options { deduplicate(false) } }
                    ttlIndex { field { addresses }; options { expireAfter(3600) } }
                }

                KarangoIndexBuilder(repo).apply(repo.definition).create().map { result ->
                    result.shouldBeInstanceOf<KarangoIndexBuilder.EnsureResult.Kept>().differences
                } shouldBe listOf(
                    listOf("sparse: defined true, deployed false"),
                    listOf("deduplicate: defined false, deployed true"),
                    listOf("expireAfter: defined 3600, deployed 0"),
                )

                repo.ensureIndexes()
                repo.deployed().associate { it.name to it.id } shouldBe before
                repo.validateIndexes().missingIndexes.map { it.name } shouldContainExactlyInAnyOrder before.keys

                repo.drop()
            }

            "a TTL definition with an explicit name and other fields is kept, not dropped (error 10, as on master)" {
                val repo = freshRepo("index_shape_ttl_fields") { ttlIndex { name("t"); field { name } } }
                repo.ensureIndexes()
                val before = repo.deployed("t")

                repo.definition = { ttlIndex { name("t"); field { addresses } } }

                definitionsOf(repo, repo.definition).single().create()
                    .shouldBeInstanceOf<KarangoIndexBuilder.EnsureResult.Kept>()
                    .differences shouldContainExactly listOf("fields: defined [addresses], deployed [name]")
                repo.ensureIndexes()
                repo.deployed("t").id shouldBe before.id

                repo.drop()
            }

            "a TTL whose field (and so its default name) changed is refused once, saying why" {
                val repo = freshRepo("index_shape_second_ttl") { ttlIndex { field { name } } }
                repo.ensureIndexes()

                repo.definition = { ttlIndex { field { addresses } } }

                definitionsOf(repo, repo.definition).single().create()
                    .shouldBeInstanceOf<KarangoIndexBuilder.EnsureResult.Error>().let {
                        it.retryable shouldBe false
                        it.describe() shouldBe "another TTL index exists; ArangoDB allows one per collection"
                    }
                repo.deployed().map { it.name } shouldContainExactly listOf("ttl-name")

                repo.drop()
            }

            "a unique definition asking estimates(false) is not reported: the server keeps estimates on for it" {
                // Probed on ArangoDB 3.12.6: unique + estimates(false) is reported with estimates = true
                val repo = freshRepo("index_shape_unique_estimates") {
                    persistentIndex { field { name }; options { unique(true); estimates(false) } }
                }
                repo.ensureIndexes()
                repo.deployed("persistent-name").estimates shouldBe true

                definitionsOf(repo, repo.definition).single().create()
                    .shouldBeInstanceOf<KarangoIndexBuilder.EnsureResult.Ensured>()
                repo.validateIndexes().missingIndexes.shouldBeEmpty()

                repo.drop()
            }

            "a definition whose FIELDS changed is rebuilt by ensureIndexes(), as before" {
                val repo = freshRepo("index_shape_fields") { persistentIndex { name("idx"); field { name } } }
                repo.ensureIndexes()
                val before = repo.deployed("idx")

                repo.definition = { persistentIndex { name("idx"); field { details.title } } }
                repo.ensureIndexes()

                repo.deployed("idx").let {
                    it.fields.toList() shouldBe listOf("details.title")
                    it.id shouldNotBe before.id
                }

                repo.drop()
            }

            "an index under another name with the same definition is left alone" {
                val repo = freshRepo("index_shape_foreign_name") {}
                repo.getArangoCollection()
                    .ensurePersistentIndex(listOf("name"), PersistentIndexOptions().name("foo").deduplicate(false)).await()
                val foo = repo.deployed("foo")

                // The server hands back `foo` for this definition; it is not ours to drop.
                repo.definition = { persistentIndex { field { name } } }
                definitionsOf(repo, repo.definition).single().create()
                    .shouldBeInstanceOf<KarangoIndexBuilder.EnsureResult.Ensured>().idx.name shouldBe "foo"
                repo.ensureIndexes()

                repo.deployed("foo").id shouldBe foo.id
                repo.deployed().map { it.name } shouldContainExactly listOf("foo")

                repo.drop()
            }

            "a fields rebuild the server refuses puts the old index back, once, and logs no stored value" {
                val log = CapturingLog()
                val repo = freshRepo("index_shape_refused", log) { persistentIndex { name("idx"); field { name } } }
                repo.ensureIndexes()
                // Two documents with the same title: a unique index cannot be built over them. The secret is the
                // duplicate value and part of the _key, both of which a 1210 quotes.
                repo.insert(New(_key = "$secret-1", value = TestPerson(name = "a", details = TestPersonDetails(title = secret))))
                repo.insert(New(_key = "$secret-2", value = TestPerson(name = "b", details = TestPersonDetails(title = secret))))

                repo.definition = { persistentIndex { name("idx"); field { details.title }; options { unique(true) } } }
                val result = definitionsOf(repo, repo.definition).single().create()

                result.shouldBeInstanceOf<KarangoIndexBuilder.EnsureResult.Error>().let {
                    it.error.errorNum shouldBe 1210
                    it.restoredIdx.shouldNotBeNull().fields.toList() shouldBe listOf("name")
                    it.restoreError shouldBe null
                    it.retryable shouldBe false
                    it.describe() shouldNotContain secret
                    it.describe() shouldContain "ErrNum: 1210"
                }

                // ensureIndexes() as well: tried ONCE (a refusal is final), the old index survives, validate
                // reports the new one missing, and no log line quotes the stored value.
                log.lines.clear()
                repo.ensureIndexes()
                log.lines.count { it.second.contains("idx") && it.second.contains("ErrNum: 1210") } shouldBe 1
                log.lines.none { it.second.contains("Will retry") } shouldBe true
                log.lines.forEach { it.second shouldNotContain secret }
                repo.deployed("idx").let {
                    it.fields.toList() shouldBe listOf("name")
                    it.unique shouldBe false
                }
                repo.validateIndexes().missingIndexes.map { it.name } shouldContainExactly listOf("idx")

                repo.drop()
            }

            "a restore that fails too leaves neither index, logs an ERROR, and no stored value" {
                val log = CapturingLog()
                val repo = freshRepo("index_shape_restore_fails", log) {
                    persistentIndex { name("idx"); field { name }; options { unique(true) } }
                }
                repo.ensureIndexes()
                // The new definition is refused over these duplicate titles
                repo.insert(New(_key = "$secret-1", value = TestPerson(name = secret, details = TestPersonDetails(title = secret))))
                repo.insert(New(_key = "$secret-2", value = TestPerson(name = "other", details = TestPersonDetails(title = secret))))

                repo.definition = { persistentIndex { name("idx"); field { details.title }; options { unique(true) } } }

                log.lines.clear()
                val ensure = async { repo.ensureIndexes() }
                // Between the drop and the restore (the re-create waits a second after the drop) a duplicate NAME
                // arrives, so the old unique index cannot be put back either.
                withTimeout(10.seconds) {
                    while (repo.deployed().any { it.name == "idx" }) delay(20.milliseconds)
                }
                repo.insert(New(_key = "$secret-3", value = TestPerson(name = secret)))
                ensure.await()

                log.lines.any { it.first == LogLevel.ERROR && it.second.contains("idx") } shouldBe true
                log.lines.forEach { it.second shouldNotContain secret }
                repo.deployed().none { it.name == "idx" } shouldBe true

                repo.drop()
            }

            "two definitions in one start: only the retryable one (failed restore) is tried again" {
                val log = CapturingLog()
                val repo = freshRepo("index_shape_two", log) {
                    persistentIndex { name("a"); field { name }; options { unique(true) } }
                    persistentIndex { name("b"); field { name }; field { details.middleName } }
                }
                repo.ensureIndexes()
                // Duplicate titles and middle names: both new definitions are refused (1210)
                repo.insert(TestPerson(name = "$secret-n1", details = TestPersonDetails(title = "t", middleName = "m")))
                repo.insert(TestPerson(name = "n2", details = TestPersonDetails(title = "t", middleName = "m")))

                repo.definition = {
                    persistentIndex { name("a"); field { details.title }; options { unique(true) } }
                    persistentIndex { name("b"); field { details.middleName }; options { unique(true) } }
                }

                log.lines.clear()
                val ensure = async { repo.ensureIndexes() }
                // While `a` is dropped, a duplicate NAME arrives: `a`'s old unique index cannot be put back
                withTimeout(10.seconds) {
                    while (repo.deployed().any { it.name == "a" }) delay(20.milliseconds)
                }
                repo.insert(TestPerson(name = "$secret-n1"))
                ensure.await()

                fun linesOf(index: String) = log.lines.map { it.second }.filter { it.contains("index_shape_two::$index'") }

                // `a`: the failed restore is retried ("(will retry)"), then the plain create is refused, final
                linesOf("a").let { lines ->
                    lines.size shouldBe 2
                    lines[0] shouldContain "putting the old index back FAILED"
                    lines[0] shouldContain "(will retry)"
                    lines[1] shouldContain "ErrNum: 1210"
                    lines[1] shouldNotContain "will retry"
                }
                // `b`: refused, old index put back, final: exactly one 1210 line, not tried again
                linesOf("b").let { lines ->
                    lines.count { it.contains("ErrNum: 1210") } shouldBe 1
                    lines.single() shouldContain "was put back"
                }
                log.lines.forEach { it.second shouldNotContain secret }

                repo.drop()
            }

            "an index of our name with other fields and a type that cannot be put back is not dropped" {
                val log = CapturingLog()
                val repo = freshRepo("index_shape_not_restorable", log) {}
                repo.getArangoCollection().ensureGeoIndex(listOf("name"), GeoIndexOptions().name("idx")).await()
                val geo = repo.deployed("idx")

                repo.definition = { persistentIndex { name("idx"); field { details.title } } }
                definitionsOf(repo, repo.definition).single().create()
                    .shouldBeInstanceOf<KarangoIndexBuilder.EnsureResult.Error>().retryable shouldBe false

                repo.ensureIndexes()
                repo.deployed("idx").id shouldBe geo.id
                log.lines.any { it.first == LogLevel.ERROR && it.second.contains("is not dropped") } shouldBe true

                repo.drop()
            }

            "the restore puts an index back with the shape the server reported" {
                val repo = freshRepo("index_shape_restore") {}
                val coll = repo.getArangoCollection()
                coll.ensurePersistentIndex(
                    listOf("name"),
                    PersistentIndexOptions().name("p").unique(true).sparse(true).storedValues("books"),
                ).await()
                // Non-unique, as a unique index keeps estimates on whatever it is asked
                coll.ensurePersistentIndex(
                    listOf("details.title"),
                    PersistentIndexOptions().name("q").deduplicate(false).estimates(false).cacheEnabled(true),
                ).await()
                coll.ensureTtlIndex(listOf("addresses"), TtlIndexOptions().name("t").expireAfter(3600)).await()
                val reported = repo.deployed().associateBy { it.name }

                val builder = definitionsOf(repo) { persistentIndex { field { name } } }.single()
                reported.values.forEach { old ->
                    coll.deleteIndex(old.id).await()
                    with(builder) { coll.restore(old) }
                }

                repo.deployed("p").let {
                    it.fields.toList() shouldBe listOf("name")
                    it.unique shouldBe true
                    it.sparse shouldBe true
                    it.storedValues.toList() shouldBe listOf("books")
                    it.deduplicate shouldBe reported.getValue("p").deduplicate
                    it.estimates shouldBe reported.getValue("p").estimates
                    it.cacheEnabled shouldBe reported.getValue("p").cacheEnabled
                }
                repo.deployed("q").let {
                    it.fields.toList() shouldBe listOf("details.title")
                    it.deduplicate shouldBe false
                    it.estimates shouldBe false
                    it.cacheEnabled shouldBe true
                }
                repo.deployed("t").let {
                    it.type shouldBe IndexType.ttl
                    it.fields.toList() shouldBe listOf("addresses")
                    it.expireAfter shouldBe 3600
                }

                repo.drop()
            }

            "a re-create whose old index is already gone (a concurrent start dropped it) goes on" {
                val repo = freshRepo("index_shape_gone") { persistentIndex { name("idx"); field { name } } }
                repo.ensureIndexes()
                val stale = repo.deployed("idx")
                repo.getArangoCollection().deleteIndex(stale.id).await()

                val result = definitionsOf(repo) { persistentIndex { name("idx"); field { details.title } } }
                    .single().reCreate(stale)

                result.shouldBeInstanceOf<KarangoIndexBuilder.EnsureResult.ReCreated>()
                repo.deployed("idx").fields.toList() shouldBe listOf("details.title")

                repo.drop()
            }

            "unchanged definitions of every shape the repo declares are kept, not rebuilt" {
                // The shapes in use: plain, compound, nested field, unique, unique + sparse, TTL 0 and TTL n.
                val repo = freshRepo("index_shape_kept") {
                    persistentIndex { field { name } }
                    persistentIndex { field { name }; field { details.title } }
                    persistentIndex { field { details.title }; options { unique(true) } }
                    persistentIndex { field { details.middleName }; options { unique(true); sparse(true) } }
                    // Options away from the server default (none is declared in the repo today)
                    persistentIndex { field { details.middleName }; field { name }; options { deduplicate(false) } }
                    persistentIndex { field { details.title }; field { name }; options { estimates(false) } }
                    persistentIndex {
                        field { details.title }; field { details.middleName }; options { cacheEnabled(true) }
                    }
                    persistentIndex {
                        field { details.middleName }; field { details.title }; options { storedValues("books") }
                    }
                    ttlIndex { field { name } }
                }
                repo.ensureIndexes()
                val before = repo.deployed().associate { it.name to it.id }
                before.keys shouldContainExactlyInAnyOrder listOf(
                    "persistent-name",
                    "persistent-name-details_title",
                    "persistent-details_title",
                    "persistent-details_middleName",
                    "persistent-details_middleName-name",
                    "persistent-details_title-name",
                    "persistent-details_title-details_middleName",
                    "persistent-details_middleName-details_title",
                    "ttl-name",
                )

                repo.ensureIndexes()

                repo.deployed().associate { it.name to it.id } shouldBe before
                repo.validateIndexes().let {
                    it.healthyIndexes.map { i -> i.name } shouldContainExactlyInAnyOrder before.keys
                    it.missingIndexes.shouldBeEmpty()
                    it.excessIndexes.shouldBeEmpty()
                }

                // A TTL other than 0, kept as well.
                repo.definition = { ttlIndex { field { name }; options { expireAfter(2592000) } } }
                repo.recreateIndexes()
                repo.deployed("ttl-name").expireAfter shouldBe 2592000
                val ttlBefore = repo.deployed("ttl-name").id
                repo.ensureIndexes()
                repo.deployed("ttl-name").id shouldBe ttlBefore

                repo.drop()
            }
        }
    }
}
