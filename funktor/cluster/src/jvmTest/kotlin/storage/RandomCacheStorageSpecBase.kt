package io.peekandpoke.funktor.cluster.storage

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.peekandpoke.funktor.inspect.cluster.storage.RawCacheDataModel
import io.peekandpoke.ultra.kontainer.Kontainer
import java.util.UUID

/** A data class held in the cache: on Monko the saved entity holds it typed, not as a map. */
data class RcsItem(val name: String, val tags: List<String>, val inner: RcsInner)

data class RcsInner(val n: Int)

/** The random cache with a data-class category, run against each backend (ULTRA-00340 strict gate, MAJOR B). */
abstract class RandomCacheStorageSpecBase : StringSpec() {

    abstract val kontainer: Kontainer

    private val storage: RandomCacheStorage get() = kontainer.get(RandomCacheStorage::class)

    private val adapter: RandomCacheStorage.Adapter get() = kontainer.get(RandomCacheStorage.Adapter::class)

    private val items = RandomCacheStorage.category<RcsItem>(
        id = "rcs-items",
        policy = RawCacheDataModel.Policy.ServeCacheAndRefresh(ttl = 3_600L, refreshAfter = 3_600L),
    )

    private fun item(name: String) = RcsItem(name = name, tags = listOf("a", "b"), inner = RcsInner(7))

    init {
        "the cache is backed by the database" {
            (adapter is RandomCacheStorage.Adapter.Vault) shouldBe true
        }

        "put of a data class returns the entry holding the value, then get reads it back" {
            val dataId = UUID.randomUUID().toString()

            val put = adapter.put(items, dataId, item("one"))

            put?.data shouldBe item("one")
            put?.category shouldBe "rcs-items"
            put?.dataId shouldBe dataId

            adapter.get(items, dataId)?.data shouldBe item("one")
        }

        "put of a data class over an existing entry returns the new value" {
            val dataId = UUID.randomUUID().toString()

            adapter.put(items, dataId, item("one"))
            adapter.put(items, dataId, item("two"))?.data shouldBe item("two")

            adapter.get(items, dataId)?.data shouldBe item("two")
        }

        "getOrPut produces once, then serves the cached data class" {
            val bound = items.bind(UUID.randomUUID().toString())
            var produced = 0

            storage.getOrPut(bound) { produced++; item("made") } shouldBe item("made")
            storage.getOrPut(bound) { produced++; item("again") } shouldBe item("made")

            produced shouldBe 1
        }

        "storage put does not throw after its write" {
            val bound = items.bind(UUID.randomUUID().toString())

            storage.put(bound, item("direct"))

            adapter.get(items, bound.dataId)?.data shouldBe item("direct")
        }
    }
}
