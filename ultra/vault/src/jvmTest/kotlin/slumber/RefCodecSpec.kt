package io.peekandpoke.ultra.vault.slumber

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import io.peekandpoke.ultra.common.SimpleLookup
import io.peekandpoke.ultra.common.TypedAttributes
import io.peekandpoke.ultra.reflection.TypeRef
import io.peekandpoke.ultra.reflection.kType
import io.peekandpoke.ultra.slumber.AwakerException
import io.peekandpoke.ultra.slumber.Codec
import io.peekandpoke.ultra.slumber.SlumberConfig
import io.peekandpoke.ultra.slumber.awake
import io.peekandpoke.ultra.slumber.slumber
import io.peekandpoke.ultra.vault.Database
import io.peekandpoke.ultra.vault.DefaultEntityCache
import io.peekandpoke.ultra.vault.New
import io.peekandpoke.ultra.vault.Ref
import io.peekandpoke.ultra.vault.RemoveResult
import io.peekandpoke.ultra.vault.Repository
import io.peekandpoke.ultra.vault.SharedRepoClassLookup
import io.peekandpoke.ultra.vault.Stored
import io.peekandpoke.ultra.vault.VaultException

class RefCodecSpec : StringSpec({

    // Test fixtures ///////////////////////////////////////////////////////////////////////////////

    val entityId = "test_things/abc123"
    val entityKey = "abc123"
    val storedEntity = Stored(value = "hello-world", _id = entityId, _key = entityKey, _rev = "rev1")

    fun createCodec(
        stored: Stored<String>? = storedEntity,
        onFindById: () -> Unit = {},
        cache: DefaultEntityCache = DefaultEntityCache(),
        canonicalId: (String) -> String? = { it },
    ): Codec {
        val repo = TestStringRepo(stored, onFindById, canonicalId)
        val database = Database.of { listOf(repo) }

        val attributes = TypedAttributes.of {
            add(VaultSlumberModule.DatabaseKey, database)
            add(VaultSlumberModule.EntityCacheKey, cache)
        }

        // prepend, do not replace — this is how the drivers compose it, and the built-in
        // data-class awaker has to stay reachable
        return Codec(
            config = SlumberConfig.default
                .prependModules(VaultSlumberModule)
                .plusAttributes(attributes)
        )
    }

    // awake (Ref deserialization) //////////////////////////////////////////////////////////////////

    "awake with entity id returns a Ref" {
        val codec = createCodec()
        val result = codec.awake<Ref<String>>(entityId)

        result.shouldBeInstanceOf<Ref<*>>()
        result._id shouldBe entityId
    }

    "awake creates a lazy Ref — resolver not called during awake" {
        var findByIdCalled = false
        val codec = createCodec(onFindById = { findByIdCalled = true })

        codec.awake<Ref<String>>(entityId)

        findByIdCalled shouldBe false
    }

    "awake + resolve returns the stored entity value" {
        val codec = createCodec()
        val ref = codec.awake<Ref<String>>(entityId)!!

        val resolved = ref.resolve()

        resolved shouldBe "hello-world"
    }

    "awake + resolve throws VaultException when entity not found" {
        val codec = createCodec(stored = null)
        val ref = codec.awake<Ref<String>>(entityId)!!

        try {
            ref.resolve()
            error("Expected VaultException")
        } catch (e: VaultException) {
            e.message shouldBe "Referenced entity not found: $entityId"
        }
    }

    "awake + resolve uses EntityCache — second Ref with same id reuses cache" {
        var findByIdCount = 0
        val codec = createCodec(onFindById = { findByIdCount++ })

        val ref1 = codec.awake<Ref<String>>(entityId)!!
        ref1.resolve()

        val ref2 = codec.awake<Ref<String>>(entityId)!!
        ref2.resolve()

        // EntityCache deduplicates: findById called only once
        findByIdCount shouldBe 1
    }

    // malformed ids fail at resolve time, naming the wrong part (ULTRA-00374) ///////////////////////

    "resolve of a ref id without a collection prefix says so, without a lookup" {
        listOf("abc123", "/abc123", "").forEach { id ->
            var findByIdCount = 0
            val codec = createCodec(onFindById = { findByIdCount++ })
            val ref = codec.awake<Ref<String>>(id)!!

            val ex = shouldThrow<VaultException> { ref.resolve() }

            ex.message shouldBe "A ref id has no collection prefix"
            findByIdCount shouldBe 0
        }
    }

    "resolve of a ref id naming an unknown collection names the collection, not the key" {
        val codec = createCodec()
        val ref = codec.awake<Ref<String>>("nowhere/abc123")!!

        val ex = shouldThrow<VaultException> { ref.resolve() }

        ex.message shouldBe "A ref id names the collection 'nowhere', which has no repository"
        ex.message shouldNotContain "abc123"
    }

    "refs naming many distinct unknown collections leave the name cache at its size (ULTRA-00377)" {
        val lookup = SharedRepoClassLookup()
        val database = Database(
            repositories = SimpleLookup { listOf(TestStringRepo(storedEntity)) },
            repoClassLookup = lookup,
            hookMarkers = lazy { emptyList() },
        )
        val codec = Codec(
            config = SlumberConfig.default
                .prependModules(VaultSlumberModule)
                .plusAttributes(TypedAttributes.of { add(VaultSlumberModule.DatabaseKey, database) })
        )

        codec.awake<RefDoc>(mapOf("owner" to entityId, "label" to "known"))!!.owner.resolve() shouldBe "hello-world"
        lookup.cachedNameCount shouldBe 1

        (1..1000).forEach { i ->
            val doc = codec.awake<RefDoc>(mapOf("owner" to "unknown-$i/abc123", "label" to "unknown"))!!

            val ex = shouldThrow<VaultException> { doc.owner.resolve() }

            ex.message shouldBe "A ref id names the collection 'unknown-$i', which has no repository"
        }

        lookup.cachedNameCount shouldBe 1
        lookup.isNameCached("unknown-1") shouldBe false
        codec.awake<RefDoc>(mapOf("owner" to entityId, "label" to "known"))!!.owner.resolve() shouldBe "hello-world"
    }

    "resolve of a ref id with an empty key says so, without a lookup" {
        var findByIdCount = 0
        val codec = createCodec(onFindById = { findByIdCount++ })
        val ref = codec.awake<Ref<String>>("test_things/")!!

        val ex = shouldThrow<VaultException> { ref.resolve() }

        ex.message shouldBe "A ref id of the collection 'test_things' has an empty key"
        findByIdCount shouldBe 0
    }

    "resolve of a ref id with a slash in its key says so, without the key and without a lookup" {
        listOf("test_things/secret/token", "test_things//").forEach { id ->
            var findByIdCount = 0
            val codec = createCodec(onFindById = { findByIdCount++ })
            val ref = codec.awake<Ref<String>>(id)!!

            val ex = shouldThrow<VaultException> { ref.resolve() }

            ex.message shouldBe "A ref id of the collection 'test_things' has a slash in its key"
            ex.message shouldNotContain "secret"
            findByIdCount shouldBe 0
        }
    }

    "an unknown collection is reported before an empty key" {
        val codec = createCodec()
        val ref = codec.awake<Ref<String>>("nowhere/")!!

        val ex = shouldThrow<VaultException> { ref.resolve() }

        ex.message shouldBe "A ref id names the collection 'nowhere', which has no repository"
    }

    "a malformed ref id is refused even when the entity cache holds an entry under it" {
        val cases = mapOf(
            "abc123" to "A ref id has no collection prefix",
            "nowhere/abc123" to "A ref id names the collection 'nowhere', which has no repository",
            "test_things/" to "A ref id of the collection 'test_things' has an empty key",
            "test_things/a/b" to "A ref id of the collection 'test_things' has a slash in its key",
        )

        cases.forEach { (id, message) ->
            val cache = DefaultEntityCache().apply { put(id, storedEntity) }
            val codec = createCodec(cache = cache)
            val ref = codec.awake<Ref<String>>(id)!!

            val ex = shouldThrow<VaultException> { ref.resolve() }

            ex.message shouldBe message
        }
    }

    // slumber (Ref serialization) /////////////////////////////////////////////////////////////////

    "slumber Ref returns its _id" {
        val codec = createCodec()
        val ref = Ref.eager(value = "test", _id = entityId, _key = entityKey, _rev = "rev1")

        val result = codec.slumber(ref)

        result shouldBe entityId
    }

    "slumber Ref created via asRef returns its _id" {
        val codec = createCodec()
        val ref = storedEntity.asRef

        val result = codec.slumber(ref)

        result shouldBe entityId
    }
    // Non-null enforcement ////////////////////////////////////////////////////////////////////////

    "a non-nullable Ref field names itself when it cannot be read" {
        val codec = createCodec()

        val ex = shouldThrow<AwakerException> {
            codec.awake<RefDoc>(mapOf("owner" to null, "label" to "x"))
        }

        // without the non-null wrapper this reported only 'root', i.e. the whole document
        ex.message shouldContain "root.owner"
    }

    "a non-nullable Ref field of the wrong shape names itself too" {
        val codec = createCodec()

        val ex = shouldThrow<AwakerException> {
            codec.awake<RefDoc>(mapOf("owner" to 42, "label" to "x"))
        }

        ex.message shouldContain "root.owner"
    }

    "a nullable Ref field is still allowed to be null" {
        val codec = createCodec()

        val result = codec.awake<RefDocOptional>(mapOf("owner" to null, "label" to "x"))!!

        result.owner shouldBe null
    }

    "awaking a non-nullable Ref directly from null raises" {
        val codec = createCodec()

        shouldThrow<AwakerException> { codec.awake<Ref<String>>(null) }
    }

    // canonicalId (ULTRA-00376) ////////////////////////////////////////////////////////////////////

    "the entity cache is asked under the repository's canonical id, so two spellings share the entry" {
        var lookups = 0
        val cache = DefaultEntityCache()
        val codec = createCodec(onFindById = { lookups++ }, cache = cache, canonicalId = { it.lowercase() })

        // A write of the same request, cached under the canonical id
        val written = Stored(value = "written", _id = "test_things/abc123", _key = "abc123", _rev = "")
        cache.put("test_things/abc123", written)

        val ref = codec.awake<Ref<String>>("test_things/ABC123")!!
        ref.resolve() shouldBe "written"
        lookups shouldBe 0

        // The Ref keeps its own spelling, so a save through it goes where the Ref points
        ref._id shouldBe "test_things/ABC123"
        ref._key shouldBe "ABC123"
    }

    "an id without a shared entry (canonical id null) is looked up on every resolve, and nothing is cached" {
        var lookups = 0
        val cache = DefaultEntityCache()
        val codec = createCodec(onFindById = { lookups++ }, cache = cache, canonicalId = { null })

        codec.awake<Ref<String>>(entityId)!!.resolve() shouldBe "hello-world"
        codec.awake<Ref<String>>(entityId)!!.resolve() shouldBe "hello-world"
        lookups shouldBe 2
        cache.getOrPut<Stored<String>>(entityId) { null } shouldBe null
    }

    "with the default canonical id, the entity cache is asked under the id as given" {
        var lookups = 0
        val cache = DefaultEntityCache()
        val written = Stored(value = "written", _id = "test_things/abc123", _key = "abc123", _rev = "")
        cache.put("test_things/abc123", written)
        val codec = createCodec(onFindById = { lookups++ }, cache = cache)

        codec.awake<Ref<String>>("test_things/ABC123")!!.resolve() shouldBe "hello-world"
        lookups shouldBe 1
    }
})

// Test fixtures ///////////////////////////////////////////////////////////////////////////////////

/** `owner` is not nullable, so a reference that cannot be read must name the field. */
internal data class RefDoc(val owner: Ref<String>, val label: String)

internal data class RefDocOptional(val owner: Ref<String>?, val label: String)

private class TestStringRepo(
    private val storedResult: Stored<String>?,
    private val onFindById: () -> Unit = {},
    private val canonical: (String) -> String? = { it },
) : Repository<String> {
    override val name: String = "test_things"
    override val connection: String = "default"
    override val storedType: TypeRef<String> = kType()

    override fun canonicalId(id: String): String? = canonical(id)

    override suspend fun findById(id: String?): Stored<String>? {
        onFindById()
        return storedResult
    }

    override suspend fun <X : String> insert(new: New<X>): Stored<X> =
        error("Not implemented")

    override suspend fun <X : String> save(stored: Stored<X>): Stored<X> =
        error("Not implemented")

    override suspend fun remove(idOrKey: String): RemoveResult =
        error("Not implemented")

    override suspend fun removeAll(): RemoveResult =
        error("Not implemented")
}
