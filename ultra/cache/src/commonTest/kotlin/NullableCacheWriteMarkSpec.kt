package io.peekandpoke.ultra.cache

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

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
