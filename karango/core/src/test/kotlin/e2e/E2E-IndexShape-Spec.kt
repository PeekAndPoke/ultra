package io.peekandpoke.karango.e2e

import com.arangodb.entity.IndexEntity
import com.arangodb.entity.IndexType
import com.arangodb.model.PersistentIndexOptions
import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.peekandpoke.karango.testdomain.TestPerson
import io.peekandpoke.karango.testdomain.details
import io.peekandpoke.karango.testdomain.middleName
import io.peekandpoke.karango.testdomain.name
import io.peekandpoke.karango.testdomain.title
import io.peekandpoke.karango.vault.EntityRepository
import io.peekandpoke.karango.vault.KarangoDriver
import io.peekandpoke.karango.vault.KarangoIndexBuilder
import io.peekandpoke.karango.vault.KarangoIndexBuilder.Companion.matches
import io.peekandpoke.ultra.reflection.kType
import kotlinx.coroutines.future.await

/**
 * Index definitions are compared by their full shape (type, fields, unique, sparse, TTL, ...), not by name and
 * fields only: validateIndexes() reports a changed index, ensureIndexes() rebuilds it on an existing collection,
 * and an unchanged one is kept (ULTRA-00141).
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

    /** A fresh collection: dropped if present, then created. */
    private suspend fun freshRepo(name: String, definition: KarangoIndexBuilder<TestPerson>.() -> Unit): ShapeRepo {
        val coll = karangoDriver.arangoDb.collection(name)
        if (coll.exists().await()) coll.drop().await()

        return ShapeRepo(karangoDriver, name, definition).also { it.ensureRepository() }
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

            "a definition that became unique is reported by validateIndexes() and rebuilt by ensureIndexes()" {
                val repo = freshRepo("index_shape_unique") { persistentIndex { field { name } } }
                repo.ensureIndexes()
                val before = repo.deployed("persistent-name")
                before.unique shouldBe false

                repo.definition = { persistentIndex { field { name }; options { unique(true) } } }

                repo.validateIndexes().let {
                    it.healthyIndexes.shouldBeEmpty()
                    it.missingIndexes.map { i -> i.name } shouldContainExactly listOf("persistent-name")
                    it.excessIndexes.map { i -> i.name } shouldContainExactly listOf("persistent-name")
                }

                repo.ensureIndexes()

                val after = repo.deployed("persistent-name")
                after.unique shouldBe true
                after.id shouldNotBe before.id
                repo.validateIndexes().let {
                    it.healthyIndexes.map { i -> i.name } shouldContainExactly listOf("persistent-name")
                    it.missingIndexes.shouldBeEmpty()
                    it.excessIndexes.shouldBeEmpty()
                }

                repo.drop()
            }

            "a definition that became sparse is rebuilt by ensureIndexes()" {
                val repo = freshRepo("index_shape_sparse") {
                    persistentIndex { field { name }; options { unique(true) } }
                }
                repo.ensureIndexes()
                val before = repo.deployed("persistent-name")
                before.sparse shouldBe false

                repo.definition = { persistentIndex { field { name }; options { unique(true); sparse(true) } } }
                repo.ensureIndexes()

                val after = repo.deployed("persistent-name")
                after.sparse shouldBe true
                after.unique shouldBe true
                after.id shouldNotBe before.id

                repo.drop()
            }

            "a definition with another TTL is rebuilt by ensureIndexes()" {
                val repo = freshRepo("index_shape_ttl") { ttlIndex { field { name } } }
                repo.ensureIndexes()
                val before = repo.deployed("ttl-name")
                before.expireAfter shouldBe 0

                repo.definition = { ttlIndex { field { name }; options { expireAfter(3600) } } }
                repo.ensureIndexes()

                val after = repo.deployed("ttl-name")
                after.expireAfter shouldBe 3600
                after.id shouldNotBe before.id

                repo.drop()
            }

            "a definition with another deduplicate flag is rebuilt by ensureIndexes()" {
                // The server answers this one without an error: it hands back the existing index unchanged.
                val repo = freshRepo("index_shape_dedup") { persistentIndex { field { name } } }
                repo.ensureIndexes()
                val before = repo.deployed("persistent-name")
                before.deduplicate shouldBe true

                repo.definition = { persistentIndex { field { name }; options { deduplicate(false) } } }
                repo.ensureIndexes()

                val after = repo.deployed("persistent-name")
                after.deduplicate shouldBe false
                after.id shouldNotBe before.id

                // Converged: the next start keeps it.
                repo.ensureIndexes()
                repo.deployed("persistent-name").id shouldBe after.id

                repo.drop()
            }

            "an index under another name with the same definition is left alone" {
                val repo = freshRepo("index_shape_foreign_name") {}
                repo.getArangoCollection()
                    .ensurePersistentIndex(listOf("name"), PersistentIndexOptions().name("foo").deduplicate(false)).await()
                val foo = repo.deployed("foo")

                // The server hands back `foo` for this definition; it is not ours to drop.
                repo.definition = { persistentIndex { field { name } } }
                repo.ensureIndexes()

                repo.deployed("foo").id shouldBe foo.id
                repo.deployed().map { it.name } shouldContainExactly listOf("foo")

                repo.drop()
            }

            "a rebuild the server refuses puts the old index back" {
                val repo = freshRepo("index_shape_refused") { persistentIndex { field { name } } }
                repo.ensureIndexes()
                // Two documents with the same name: a unique index cannot be built over them.
                repo.insert(TestPerson(name = "twin"))
                repo.insert(TestPerson(name = "twin"))
                repo.deployed("persistent-name").unique shouldBe false

                repo.definition = { persistentIndex { field { name }; options { unique(true) } } }
                val result = definitionsOf(repo, repo.definition).single().create()

                result.shouldBeInstanceOf<KarangoIndexBuilder.EnsureResult.Error>().let {
                    it.error.errorNum shouldBe 1210
                    it.restoredIdx.shouldNotBeNull().unique shouldBe false
                    it.restoreError shouldBe null
                }

                // ensureIndexes() as well: the old index survives, validateIndexes() reports the new one missing.
                repo.ensureIndexes()
                repo.deployed("persistent-name").let {
                    it.unique shouldBe false
                    it.deduplicate shouldBe true
                }
                repo.validateIndexes().missingIndexes.map { it.name } shouldContainExactly listOf("persistent-name")

                repo.drop()
            }

            "a re-create whose old index is already gone (a concurrent start dropped it) goes on" {
                val repo = freshRepo("index_shape_gone") { persistentIndex { field { name } } }
                repo.ensureIndexes()
                val stale = repo.deployed("persistent-name")
                repo.getArangoCollection().deleteIndex(stale.id).await()

                val result = definitionsOf(repo) { persistentIndex { field { name }; options { unique(true) } } }
                    .single().reCreate(stale)

                result.shouldBeInstanceOf<KarangoIndexBuilder.EnsureResult.ReCreated>()
                repo.deployed("persistent-name").unique shouldBe true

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
                repo.ensureIndexes()
                val ttlBefore = repo.deployed("ttl-name").id
                repo.ensureIndexes()
                repo.deployed("ttl-name").id shouldBe ttlBefore

                repo.drop()
            }
        }
    }
}
