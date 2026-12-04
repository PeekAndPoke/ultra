package io.peekandpoke.ultra.vault

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import io.peekandpoke.ultra.reflection.TypeRef
import io.peekandpoke.ultra.reflection.kType

class SharedRepoClassLookupSpec : StringSpec({

    "getOrPut by Type caches the first value and does not call provider again" {
        val lookup = SharedRepoClassLookup()
        var callCount = 0

        val first = lookup.getOrPut(String::class) {
            callCount++
            StubRepo::class
        }
        val second = lookup.getOrPut(String::class) {
            callCount++
            StubRepo::class
        }

        callCount shouldBe 1
        first shouldBe StubRepo::class
        second shouldBe StubRepo::class
    }

    "getOrPut by Type stores independently for different types" {
        val lookup = SharedRepoClassLookup()

        lookup.getOrPut(String::class) { StubRepo::class }
        lookup.getOrPut(Int::class) { StubRepo::class }

        // Both calls should succeed without conflict
        val fromString = lookup.getOrPut(String::class) { error("should not be called") }
        val fromInt = lookup.getOrPut(Int::class) { error("should not be called") }

        fromString shouldBe StubRepo::class
        fromInt shouldBe StubRepo::class
    }

    "getOrPut by name caches the first value" {
        val lookup = SharedRepoClassLookup()
        var callCount = 0

        val first = lookup.getOrPut("repo-name") {
            callCount++
            StubRepo::class
        }
        val second = lookup.getOrPut("repo-name") {
            callCount++
            StubRepo::class
        }

        callCount shouldBe 1
        first shouldBe StubRepo::class
        second shouldBe StubRepo::class
    }

    "getOrPut by name and by type use independent caches" {
        val lookup = SharedRepoClassLookup()
        var typeCallCount = 0
        var nameCallCount = 0

        lookup.getOrPut(String::class) {
            typeCallCount++
            StubRepo::class
        }
        lookup.getOrPut("String") {
            nameCallCount++
            StubRepo::class
        }

        typeCallCount shouldBe 1
        nameCallCount shouldBe 1
    }

    "getOrPut by Type caches a null provider result without NPE" {
        val lookup = SharedRepoClassLookup()
        var callCount = 0

        val first = lookup.getOrPut(String::class) {
            callCount++
            null
        }
        val second = lookup.getOrPut(String::class) {
            callCount++
            null
        }

        // The negative result is cached -- the provider is only called once.
        first shouldBe null
        second shouldBe null
        callCount shouldBe 1
    }

    "getOrPut by name does not cache a miss: the provider answers each time (ULTRA-00377)" {
        val lookup = SharedRepoClassLookup()
        var callCount = 0

        val first = lookup.getOrPut("missing") {
            callCount++
            null
        }
        val second = lookup.getOrPut("missing") {
            callCount++
            null
        }

        first shouldBe null
        second shouldBe null
        callCount shouldBe 2
        lookup.cachedNameCount shouldBe 0
    }

    "many distinct unknown names leave the name cache at its size, known names still resolve (ULTRA-00377)" {
        val lookup = SharedRepoClassLookup()

        lookup.getOrPut("stub") { StubRepo::class } shouldBe StubRepo::class
        lookup.cachedNameCount shouldBe 1
        lookup.isNameCached("stub") shouldBe true

        (1..1000).forEach { i ->
            lookup.getOrPut("unknown-$i") { null } shouldBe null
        }

        lookup.cachedNameCount shouldBe 1
        lookup.isNameCached("unknown-1") shouldBe false
        lookup.getOrPut("stub") { error("a cached name must not be computed again") } shouldBe StubRepo::class
    }

    "concurrent lookups from many threads keep one entry per known name and the right values (ULTRA-00377)" {
        val lookup = SharedRepoClassLookup()
        val known = (1..50).map { "known-$it" }
        val threads = 8
        val pool = Executors.newFixedThreadPool(threads)
        val start = CountDownLatch(1)

        val futures = (1..threads).map { t ->
            pool.submit<List<Boolean>> {
                start.await()
                (1..200).flatMap { round ->
                    known.map { name -> lookup.getOrPut(name) { StubRepo::class } == StubRepo::class } +
                        (lookup.getOrPut("unknown-$t-$round") { null } == null)
                }
            }
        }
        start.countDown()

        val results = futures.flatMap { it.get(30, TimeUnit.SECONDS) }
        pool.shutdown()

        results.all { it } shouldBe true
        lookup.cachedNameCount shouldBe known.size
        known.all { lookup.isNameCached(it) } shouldBe true
    }
})

// Test fixtures ///////////////////////////////////////////////////////////////////////////////////

private class StubRepo : Repository<String> {
    override val name: String = "stub"
    override val connection: String = "default"
    override val storedType: TypeRef<String> = kType()

    override suspend fun findById(id: String?): Stored<String>? = null
    override suspend fun <X : String> insert(new: New<X>): Stored<X> = error("not implemented")
    override suspend fun <X : String> save(stored: Stored<X>): Stored<X> = error("not implemented")
    override suspend fun remove(idOrKey: String): RemoveResult = RemoveResult.empty
    override suspend fun removeAll(): RemoveResult = RemoveResult.empty
}
