package io.peekandpoke.ultra.vault

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

class BatchInsertRepositorySpec : StringSpec({

    /** A batch inserter that is no [Repository]: it has no name to check an id against. */
    class Recording : BatchInsertRepository<String> {
        val keys = mutableListOf<String>()

        override suspend fun <X : String> batchInsert(values: List<New<X>>): List<Stored<X>> =
            values.map { new ->
                keys.add(new._key)
                Stored(value = new.resolve(), _id = "c/${new._key}")
            }
    }

    "batchInsertPairs without a repository name takes bare keys" {
        val subject = Recording()

        subject.batchInsertPairs(listOf("k1" to "a", "k2" to "b"))

        subject.keys shouldBe listOf("k1", "k2")
    }

    "batchInsertPairs without a repository name refuses anything with a slash, instead of dropping a prefix" {
        val subject = Recording()

        shouldThrow<IllegalArgumentException> { subject.batchInsertPairs(listOf("other/k1" to "a")) }

        subject.keys shouldBe emptyList()
    }
})
