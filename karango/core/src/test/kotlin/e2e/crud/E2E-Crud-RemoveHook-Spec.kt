package io.peekandpoke.karango.e2e.crud

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.peekandpoke.karango.e2e.createDatabase
import io.peekandpoke.karango.testdomain.TestPerson
import io.peekandpoke.karango.testdomain.TestPersonsRepository
import io.peekandpoke.ultra.vault.Repository

/**
 * `remove(entity)` fires OnAfterDelete exactly once when it deleted something, whichever reference type it is
 * called through, and not at all when nothing was deleted.
 */
@Suppress("ClassName")
class `E2E-Crud-RemoveHook-Spec` : StringSpec() {

    private fun createRepo(): TestPersonsRepository {
        val (_, driver) = createDatabase { driver ->
            listOf(TestPersonsRepository(driver = driver))
        }

        return TestPersonsRepository(driver = driver).apply { testHooks.reset() }
    }

    private fun TestPersonsRepository.deleteHookCalls(): List<Int> =
        testHooks.onAfterDelete.map { it.received.size }

    init {
        "remove(entity) on the repository fires OnAfterDelete once" {
            val repo = createRepo().apply { removeAll() }
            val stored = repo.insert(JonBonJovi)

            val result = repo.remove(stored)

            result.count shouldBe 1
            repo.findById(stored._id).shouldBeNull()
            repo.deleteHookCalls() shouldBe listOf(1, 1)
            repo.testHooks.onAfterDelete.forEach { it.received.single()._id shouldBe stored._id }
        }

        "remove(entity) through a Repository<T> reference fires OnAfterDelete once" {
            val repo = createRepo().apply { removeAll() }
            val stored = repo.insert(JonBonJovi)

            val asRepository: Repository<TestPerson> = repo
            val result = asRepository.remove(stored)

            result.count shouldBe 1
            repo.findById(stored._id).shouldBeNull()
            repo.deleteHookCalls() shouldBe listOf(1, 1)
        }

        "remove(entity) of an entity that is already gone fires no OnAfterDelete" {
            val repo = createRepo().apply { removeAll() }
            val stored = repo.insert(JonBonJovi)

            repo.remove(stored).count shouldBe 1
            repo.deleteHookCalls() shouldBe listOf(1, 1)

            val second = repo.remove(stored)

            second.count shouldBe 0
            repo.deleteHookCalls() shouldBe listOf(1, 1)
        }

        "remove(entity) through a Repository<T> reference of an entity that is already gone fires no OnAfterDelete" {
            val repo = createRepo().apply { removeAll() }
            val stored = repo.insert(JonBonJovi)

            val asRepository: Repository<TestPerson> = repo
            asRepository.remove(stored).count shouldBe 1
            repo.deleteHookCalls() shouldBe listOf(1, 1)

            val second = asRepository.remove(stored)

            second.count shouldBe 0
            repo.deleteHookCalls() shouldBe listOf(1, 1)
        }

        "remove(idOrKey), remove(entities) and removeAll() fire no OnAfterDelete" {
            val repo = createRepo().apply { removeAll() }
            val first = repo.insert(JonBonJovi)
            val second = repo.insert(EdgarAllanPoe)
            val third = repo.insert(JonBonJovi)

            repo.remove(first._key).count shouldBe 1
            repo.remove(listOf(second)).count shouldBe 1
            repo.removeAll().count shouldBe 1

            repo.findById(third._id).shouldBeNull()
            repo.deleteHookCalls() shouldBe listOf(0, 0)
        }
    }
}
