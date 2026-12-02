package io.peekandpoke.funktor.core.fixtures

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.peekandpoke.ultra.reflection.TypeRef
import io.peekandpoke.ultra.reflection.kType
import io.peekandpoke.ultra.vault.BatchInsertRepository
import io.peekandpoke.ultra.vault.New
import io.peekandpoke.ultra.vault.RemoveResult
import io.peekandpoke.ultra.vault.Repository
import io.peekandpoke.ultra.vault.Stored

class RepoFixtureLoaderSpec : StringSpec({

    "batch-inserted fixtures are matched to their results by position" {
        val repo = BatchRepo(answer = Int.MAX_VALUE)
        val loader = TwoFixtures(repo)

        loader.load(FixtureLoader.MutableResult(loader))

        loader.a.get()._id shouldBe "letters/a"
        loader.b.get()._id shouldBe "letters/b"
        repo.singleInserts.shouldBeEmpty()
    }

    "a batch insert that answers with fewer results than it was given fails the load" {
        val repo = BatchRepo(answer = 1)
        val loader = TwoFixtures(repo)

        val error = shouldThrow<IllegalStateException> {
            loader.load(FixtureLoader.MutableResult(loader))
        }

        error.message shouldContain "letters"
        // Without the check the unmatched fixture was inserted again, one by one
        repo.singleInserts.shouldBeEmpty()
    }
})

// Test fixtures ///////////////////////////////////////////////////////////////////////////////////

private class TwoFixtures(repo: BatchRepo) : RepoFixtureLoader<String>(repo) {
    val a = fix { "a" to "A" }
    val b = fix { "b" to "B" }
}

/** Answers a batch insert with at most [answer] results; records single inserts. */
private class BatchRepo(private val answer: Int) : Repository<String>, BatchInsertRepository<String> {
    override val name: String = "letters"
    override val connection: String = "default"
    override val storedType: TypeRef<String> = kType()

    val singleInserts = mutableListOf<String>()

    override suspend fun <X : String> batchInsert(values: List<New<X>>): List<Stored<X>> =
        values.take(answer).map { Stored(value = it.resolve(), _id = "$name/${it._key}") }

    override suspend fun <X : String> insert(new: New<X>): Stored<X> {
        singleInserts.add(new._key)
        return Stored(value = new.resolve(), _id = "$name/${new._key}")
    }

    override suspend fun findById(id: String?): Stored<String>? = null
    override suspend fun <X : String> save(stored: Stored<X>): Stored<X> = error("not implemented")
    override suspend fun remove(idOrKey: String): RemoveResult = RemoveResult.empty
    override suspend fun removeAll(): RemoveResult = RemoveResult.empty
}
