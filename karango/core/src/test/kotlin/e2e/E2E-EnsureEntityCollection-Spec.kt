package io.peekandpoke.karango.e2e

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.future.await

@Suppress("ClassName")
class `E2E-EnsureEntityCollection-Spec` : StringSpec({

    "ensureEntityCollection awaits creation, so the collection exists as soon as it returns" {
        // Regression: when karango moved to the async Arango driver, createCollection(...) was left
        // fire-and-forget (its future not awaited). ensureEntityCollection returned before the
        // collection existed, so ensureIndexes() ran against a missing collection and failed with
        // 404 (collection or view not found) on the FIRST run of any brand-new collection.

        val name = "regression_ensure_entity_collection"
        val coll = karangoDriver.arangoDb.collection(name)

        // Arrange: guarantee the first-run condition — a collection that does not exist yet.
        if (coll.exists().await()) {
            coll.drop().await()
        }
        coll.exists().await() shouldBe false

        // Act
        karangoDriver.ensureEntityCollection(name)

        // Assert: with the fix the creation future is awaited, so the collection is guaranteed to
        // exist the moment ensureEntityCollection returns (before the fix this was racily false).
        coll.exists().await() shouldBe true

        // Cleanup
        coll.drop().await()
    }

    "two instances ensuring a new collection at the same time both succeed" {
        // exists() then createCollection() is not atomic: the slower one gets 1207 (duplicate name). Raced a few
        // times, each round on a collection that does not exist yet.
        val name = "regression_ensure_entity_collection_race"
        val coll = karangoDriver.arangoDb.collection(name)

        repeat(10) {
            if (coll.exists().await()) coll.drop().await()

            coroutineScope {
                (1..8).map { async(Dispatchers.IO) { karangoDriver.ensureEntityCollection(name) } }.awaitAll()
            }

            coll.exists().await() shouldBe true
        }

        coll.drop().await()
    }
})
