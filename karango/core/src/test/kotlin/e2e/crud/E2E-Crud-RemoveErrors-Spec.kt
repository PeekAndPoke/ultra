package io.peekandpoke.karango.e2e.crud

import com.arangodb.ArangoDB
import com.arangodb.ArangoDBException
import com.arangodb.model.DocumentDeleteOptions
import com.arangodb.model.StreamTransactionOptions
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.peekandpoke.karango.KarangoQueryException
import io.peekandpoke.karango.e2e.createDatabase
import io.peekandpoke.karango.slumber.KarangoCodec
import io.peekandpoke.karango.testdomain.TestPerson
import io.peekandpoke.karango.testdomain.TestPersonsRepository
import io.peekandpoke.karango.vault.EntityRepository
import io.peekandpoke.karango.vault.KarangoDriver
import io.peekandpoke.ultra.reflection.kType
import io.peekandpoke.ultra.slumber.SlumberConfig
import io.peekandpoke.ultra.vault.Database
import io.peekandpoke.ultra.vault.DefaultEntityCache
import io.peekandpoke.ultra.vault.Repository
import io.peekandpoke.ultra.vault.Repository.Hooks
import io.peekandpoke.ultra.vault.Stored
import io.peekandpoke.ultra.vault.slumber.VaultSlumberModule
import kotlinx.coroutines.future.await

/**
 * `remove` reports count 0 only when the document is already gone (1202) or the key is empty; every other Arango
 * error is thrown.
 */
@Suppress("ClassName")
class `E2E-Crud-RemoveErrors-Spec` : StringSpec() {

    class RecordingDeleteHook : Hooks.OnAfterDelete<TestPerson> {
        val received = mutableListOf<Stored<*>>()

        override suspend fun <X : TestPerson> onAfterDelete(repo: Repository<TestPerson>, deleted: Stored<X>) {
            received.add(deleted)
        }
    }

    /** A repository whose collection is never created, so every query on it fails with 1203. */
    class NeverCreatedRepository(driver: KarangoDriver, hook: RecordingDeleteHook) : EntityRepository<TestPerson>(
        name = "karango-remove-errors-never-created",
        storedType = kType(),
        driver = driver,
        hooks = Hooks.of(hook),
    )

    private fun createRepo(): Pair<TestPersonsRepository, KarangoDriver> {
        val (_, driver) = createDatabase { driver ->
            listOf(TestPersonsRepository(driver = driver))
        }

        return TestPersonsRepository(driver = driver).apply { testHooks.reset() } to driver
    }

    /** A driver whose Arango is unreachable (nothing listens on port 1): every query fails without an errorNum. */
    private fun createUnreachableDriver(): KarangoDriver {
        val unreachable = ArangoDB.Builder().host("127.0.0.1", 1).timeout(2000).build().async().db("unreachable")

        val codec = KarangoCodec(
            config = SlumberConfig.default.prependModules(VaultSlumberModule),
            database = Database.withNoRepos,
            entityCache = DefaultEntityCache(),
        )

        return KarangoDriver(lazyCodec = lazy { codec }, lazyArangoDb = lazy { unreachable })
    }

    private fun TestPersonsRepository.deleteHookCalls(): List<Int> =
        testHooks.onAfterDelete.map { it.received.size }

    private fun KarangoQueryException.arangoErrorNum(): Int? =
        generateSequence(cause) { it.cause }.filterIsInstance<ArangoDBException>().firstNotNullOfOrNull { it.errorNum }

    init {
        "a missing document gives count 0 and no exception (1202)" {
            val (repo, _) = createRepo()
            repo.removeAll()
            val stored = repo.insert(JonBonJovi)
            repo.remove(stored._key).count shouldBe 1

            repo.remove(stored._key).count shouldBe 0
            repo.remove(stored).count shouldBe 0
            repo.deleteHookCalls() shouldBe listOf(0, 0)
        }

        "an empty key gives count 0, no exception and no hook, like Monko" {
            val (repo, _) = createRepo()
            repo.removeAll()
            val stored = repo.insert(JonBonJovi)

            repo.remove("").count shouldBe 0
            repo.remove("test-persons/").count shouldBe 0
            repo.remove(Stored(JonBonJovi, _id = "test-persons/")).count shouldBe 0
            repo.deleteHookCalls() shouldBe listOf(0, 0)
            repo.findById(stored._id).shouldNotBeNull()
        }

        "a delete blocked by another transaction's lock throws and runs no hook (1200)" {
            val (repo, driver) = createRepo()
            repo.removeAll()
            val stored = repo.insert(JonBonJovi)

            val db = driver.arangoDb
            val tx = db.beginStreamTransaction(StreamTransactionOptions().writeCollections(repo.name)).await()

            try {
                db.collection(repo.name)
                    .deleteDocument(stored._key, DocumentDeleteOptions().streamTransactionId(tx.id))
                    .await()

                shouldThrow<KarangoQueryException> { repo.remove(stored._key) }.arangoErrorNum() shouldBe 1200
                shouldThrow<KarangoQueryException> { repo.remove(stored) }.arangoErrorNum() shouldBe 1200
                repo.deleteHookCalls() shouldBe listOf(0, 0)

                // Outside the transaction the document is still there until it commits
                repo.findById(stored._id).shouldNotBeNull()
            } finally {
                db.commitStreamTransaction(tx.id).await()
            }

            repo.findById(stored._id).shouldBeNull()
            repo.remove(stored).count shouldBe 0
            repo.deleteHookCalls() shouldBe listOf(0, 0)
        }

        "a connection failure (no errorNum) is thrown and runs no hook" {
            val (persons, _) = createRepo()
            persons.removeAll()
            val stored = persons.insert(JonBonJovi)

            val repo = TestPersonsRepository(driver = createUnreachableDriver())

            shouldThrow<KarangoQueryException> { repo.remove(stored._key) }.arangoErrorNum().shouldBeNull()
            shouldThrow<KarangoQueryException> { repo.remove(stored) }.arangoErrorNum().shouldBeNull()
            repo.deleteHookCalls() shouldBe listOf(0, 0)
            persons.findById(stored._id).shouldNotBeNull()
        }

        "any other query error is thrown by remove(idOrKey) (1203)" {
            val (_, driver) = createRepo()
            val repo = NeverCreatedRepository(driver = driver, hook = RecordingDeleteHook())

            val error = shouldThrow<KarangoQueryException> {
                repo.remove("some-key")
            }

            error.arangoErrorNum() shouldBe 1203
        }

        "any other query error is thrown by remove(entity) and runs no hook (1203)" {
            val (persons, driver) = createRepo()
            persons.removeAll()
            val stored = persons.insert(JonBonJovi)

            val hook = RecordingDeleteHook()
            val repo = NeverCreatedRepository(driver = driver, hook = hook)

            val error = shouldThrow<KarangoQueryException> {
                repo.remove(stored)
            }

            error.arangoErrorNum() shouldBe 1203
            hook.received.size shouldBe 0
            persons.findById(stored._id).shouldNotBeNull()
        }
    }
}
