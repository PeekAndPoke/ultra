package io.peekandpoke.ultra.vault

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

class EntityCacheSpec : StringSpec({

    // NullEntityCache //////////////////////////////////////////////////////////////////////////

    "NullEntityCache.getOrPut always calls the provider" {
        var callCount = 0

        val result1 = NullEntityCache.getOrPut("id1") { callCount++; "value" }
        val result2 = NullEntityCache.getOrPut("id1") { callCount++; "value" }

        result1 shouldBe "value"
        result2 shouldBe "value"
        callCount shouldBe 2
    }

    "NullEntityCache.put returns the value" {
        val result = NullEntityCache.put("id1", "hello")

        result shouldBe "hello"
    }

    // DefaultEntityCache ///////////////////////////////////////////////////////////////////////

    "DefaultEntityCache.getOrPut caches on first call and returns cached on second" {
        val cache = DefaultEntityCache()
        var callCount = 0

        val result1 = cache.getOrPut("id1") { callCount++; "value" }
        val result2 = cache.getOrPut("id1") { callCount++; "other" }

        result1 shouldBe "value"
        result2 shouldBe "value"
        callCount shouldBe 1
    }

    "DefaultEntityCache.put stores value retrievable by getOrPut" {
        val cache = DefaultEntityCache()

        cache.put("id1", "stored")

        var providerCalled = false
        val result = cache.getOrPut("id1") { providerCalled = true; "from-provider" }

        result shouldBe "stored"
        providerCalled shouldBe false
    }

    "DefaultEntityCache.put returns the value" {
        val cache = DefaultEntityCache()

        val result = cache.put("id1", 42)

        result shouldBe 42
    }

    "DefaultEntityCache.clear empties the cache" {
        val cache = DefaultEntityCache()

        cache.put("id1", "value")
        cache.clear()

        var providerCalled = false
        val result = cache.getOrPut("id1") { providerCalled = true; "fresh" }

        result shouldBe "fresh"
        providerCalled shouldBe true
    }

    // Negative caching ///////////////////////////////////////////////////////////////////////////

    "DefaultEntityCache remembers that an id resolved to nothing" {
        val cache = DefaultEntityCache()
        var callCount = 0

        // 200 refs to the same deleted document must cost one lookup, not 200
        repeat(3) { cache.getOrPut<String>("gone") { callCount++; null } shouldBe null }

        callCount shouldBe 1
    }

    "DefaultEntityCache remembers a negative result across the async path" {
        val cache = DefaultEntityCache()
        var callCount = 0

        repeat(3) { cache.getOrPutAsync<String>("gone") { callCount++; null } shouldBe null }

        callCount shouldBe 1
    }

    "a cached negative is replaced once the entity is put" {
        val cache = DefaultEntityCache()

        cache.getOrPut<String>("id1") { null } shouldBe null
        cache.put("id1", "now-here")

        cache.getOrPut<String>("id1") { "from-provider" } shouldBe "now-here"
    }

    "a null put while getOrPutAsync's provider still runs wins over the provider's result (ULTRA-00372)" {
        val cache = DefaultEntityCache()
        val gate = CompletableDeferred<Unit>()

        coroutineScope {
            // UNDISPATCHED: the lookup has claimed the id and waits in its provider before the removal is put
            val loading = async(start = CoroutineStart.UNDISPATCHED) {
                cache.getOrPutAsync<String>("id1") { gate.await(); "loaded before the removal" }
            }

            cache.put("id1", null)
            gate.complete(Unit)

            loading.await() shouldBe null
        }

        cache.getOrPutAsync<String>("id1") { "from-provider" } shouldBe null
    }

    "a read put after a removal, with a mark from before it, does not undo the removal (ULTRA-00372)" {
        val cache = DefaultEntityCache()
        val mark = cache.writeMark()

        cache.put("id1", null)

        cache.putIfUnwritten("id1", mark, "read before the removal") shouldBe false
        cache.getOrPutAsync<String>("id1") { "from-provider" } shouldBe null
    }

    "a read put with no write since its mark is cached" {
        val cache = DefaultEntityCache()
        val mark = cache.writeMark()

        cache.putIfUnwritten("id1", mark, "read") shouldBe true
        cache.getOrPut<String>("id1") { "from-provider" } shouldBe "read"
    }

    "NullEntityCache.putIfUnwritten caches nothing" {
        NullEntityCache.putIfUnwritten("id1", NullEntityCache.writeMark(), "read") shouldBe false
    }

    "DefaultEntityCache.getOrPut with different keys stores independently" {
        val cache = DefaultEntityCache()

        cache.getOrPut("id1") { "value1" }
        cache.getOrPut("id2") { "value2" }

        val result1 = cache.getOrPut("id1") { "other" }
        val result2 = cache.getOrPut("id2") { "other" }

        result1 shouldBe "value1"
        result2 shouldBe "value2"
    }

    // getOrPutAsync //////////////////////////////////////////////////////////////////////////////

    "NullEntityCache.getOrPutAsync always calls the provider" {
        var callCount = 0

        val result1 = NullEntityCache.getOrPutAsync("id1") { callCount++; "value" }
        val result2 = NullEntityCache.getOrPutAsync("id1") { callCount++; "value" }

        result1 shouldBe "value"
        result2 shouldBe "value"
        callCount shouldBe 2
    }

    "DefaultEntityCache.getOrPutAsync caches on first call" {
        val cache = DefaultEntityCache()
        var callCount = 0

        val result1 = cache.getOrPutAsync("id1") { callCount++; "value" }
        val result2 = cache.getOrPutAsync("id1") { callCount++; "other" }

        result1 shouldBe "value"
        result2 shouldBe "value"
        callCount shouldBe 1
    }

    "DefaultEntityCache.getOrPutAsync returns value stored by sync put" {
        val cache = DefaultEntityCache()

        cache.put("id1", "stored")

        var providerCalled = false
        val result = cache.getOrPutAsync("id1") { providerCalled = true; "from-provider" }

        result shouldBe "stored"
        providerCalled shouldBe false
    }

    "DefaultEntityCache.getOrPutAsync is safe under concurrent access" {
        val cache = DefaultEntityCache()
        var callCount = 0

        coroutineScope {
            val results = (1..100).map {
                async {
                    cache.getOrPutAsync("id1") {
                        callCount++
                        "resolved"
                    }
                }
            }.awaitAll()

            results.forEach { it shouldBe "resolved" }
        }

        callCount shouldBe 1
    }
})
