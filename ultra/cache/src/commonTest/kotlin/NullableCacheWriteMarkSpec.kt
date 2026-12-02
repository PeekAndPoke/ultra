package io.peekandpoke.ultra.cache

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/** [NullableCache.putIfUnwritten]: a value read before a write never overwrites that write (ULTRA-00372). */
class NullableCacheWriteMarkSpec : StringSpec({
    timeout = TEST_TIMEOUT_MS

    "a read with no write since its mark is cached" {
        val cache = NullableCache<String, String>()
        val mark = cache.writeMark()

        cache.putIfUnwritten("k", mark, "read") shouldBe true

        cache.get("k") shouldBe "read"
    }

    "a put of the key after the mark wins over the older read" {
        val cache = NullableCache<String, String>()
        val mark = cache.writeMark()

        cache.put("k", null)

        cache.putIfUnwritten("k", mark, "read before the remove") shouldBe false
        cache.has("k") shouldBe true
        cache.get("k") shouldBe null
    }

    "a put of another key after the mark does not stop the read" {
        val cache = NullableCache<String, String>()
        val mark = cache.writeMark()

        cache.put("other", "written")

        cache.putIfUnwritten("k", mark, "read") shouldBe true
        cache.get("k") shouldBe "read"
    }

    "a clear after the mark stops the read, for every key" {
        val cache = NullableCache<String, String>()
        val mark = cache.writeMark()

        cache.clear()

        cache.putIfUnwritten("k", mark, "read before the clear") shouldBe false
        cache.has("k") shouldBe false
    }

    "a read whose mark was taken after the put and the clear is cached" {
        val cache = NullableCache<String, String>()

        cache.put("k", "written")
        cache.clear()
        cache.put("k", null)
        val mark = cache.writeMark()

        cache.putIfUnwritten("k", mark, "read") shouldBe true
        cache.get("k") shouldBe "read"
    }

    "a read with an older mark does not overwrite one with a newer mark" {
        val cache = NullableCache<String, String>()
        // no write between the two reads: the database may still have changed between them
        val older = cache.writeMark()
        val newer = cache.writeMark()

        cache.putIfUnwritten("k", newer, "newer read") shouldBe true
        cache.putIfUnwritten("k", older, "older read") shouldBe false

        cache.get("k") shouldBe "newer read"
    }

    "a getOrPutAsync that found nothing counts as a newer read: an older read does not overwrite it" {
        val cache = NullableCache<String, String>()
        val older = cache.writeMark()

        // e.g. a Ref resolved after the document was deleted elsewhere
        cache.getOrPutAsync("k") { null } shouldBe null

        cache.putIfUnwritten("k", older, "read before the delete") shouldBe false
        cache.has("k") shouldBe true
        cache.get("k") shouldBe null
    }

    "a provider that found nothing wins over an older read that landed while it ran" {
        val cache = NullableCache<String, String>()
        val older = cache.writeMark()
        val gate = CompletableDeferred<Unit>()

        coroutineScope {
            // UNDISPATCHED: the provider has claimed the key (and taken its mark) before the older read lands
            val resolving = async(start = CoroutineStart.UNDISPATCHED) {
                cache.getOrPutAsync("k") { gate.await(); null }
            }

            cache.putIfUnwritten("k", older, "read before the delete") shouldBe true
            gate.complete(Unit)

            resolving.await() shouldBe null
        }

        cache.has("k") shouldBe true
        cache.get("k") shouldBe null
    }

    "a write that landed while the provider ran still wins over the provider's result" {
        val cache = NullableCache<String, String>()
        val gate = CompletableDeferred<Unit>()

        coroutineScope {
            val resolving = async(start = CoroutineStart.UNDISPATCHED) {
                cache.getOrPutAsync("k") { gate.await(); "loaded before the write" }
            }

            cache.put("k", "written")
            gate.complete(Unit)

            resolving.await() shouldBe "written"
        }

        cache.get("k") shouldBe "written"
    }

    "a newer read that landed while the provider ran wins over the provider's result" {
        val cache = NullableCache<String, String>()
        val gate = CompletableDeferred<Unit>()

        coroutineScope {
            val resolving = async(start = CoroutineStart.UNDISPATCHED) {
                cache.getOrPutAsync("k") { gate.await(); null }
            }

            // a read started after the provider's claim
            cache.putIfUnwritten("k", cache.writeMark(), "newer read") shouldBe true
            gate.complete(Unit)

            resolving.await() shouldBe "newer read"
        }

        cache.get("k") shouldBe "newer read"
    }

    "a getOrPut that found nothing counts as a newer read too" {
        val cache = NullableCache<String, String>()
        val older = cache.writeMark()

        cache.getOrPut("k") { null } shouldBe null

        cache.putIfUnwritten("k", older, "read before the delete") shouldBe false
        cache.get("k") shouldBe null
    }

    "two reads with the same mark both get in: nothing was written between them" {
        val cache = NullableCache<String, String>()
        val mark = cache.writeMark()

        cache.putIfUnwritten("k", mark, "first") shouldBe true
        cache.putIfUnwritten("k", mark, "second") shouldBe true

        cache.get("k") shouldBe "second"
    }
})
