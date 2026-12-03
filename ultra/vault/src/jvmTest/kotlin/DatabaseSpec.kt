package io.peekandpoke.ultra.vault

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import io.peekandpoke.ultra.common.SimpleLookup
import io.peekandpoke.ultra.datetime.Kronos
import io.peekandpoke.ultra.kontainer.kontainer
import io.peekandpoke.ultra.log.ultraLogging
import io.peekandpoke.ultra.reflection.TypeRef
import io.peekandpoke.ultra.reflection.kType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext

class DatabaseSpec : StringSpec() {

    private val k
        get() = kontainer {
            singleton(Kronos::class) { Kronos.systemUtc }

            ultraLogging()
            ultraVault(VaultConfig())
        }.create()

    init {
        "Simple creation of a Database" {
            k.get(Database::class).shouldBeInstanceOf<Database>()
        }

        // Database.withNoRepos ////////////////////////////////////////////////////////////////////

        "Database.withNoRepos has no repositories" {
            val db = Database.withNoRepos

            db.getRepositories().shouldBeEmpty()
        }

        // Database.of /////////////////////////////////////////////////////////////////////////////

        "Database.of creates a Database with given repos" {
            val repo = TestStringRepo()
            val db = Database.of { listOf(repo) }

            db.getRepositories() shouldHaveSize 1
            db.getRepositories().shouldContain(repo)
        }

        // getRepositories /////////////////////////////////////////////////////////////////////////

        "getRepositories returns all registered repositories" {
            val repo1 = TestStringRepo()
            val repo2 = TestIntRepo()
            val db = Database.of { listOf(repo1, repo2) }

            val repos = db.getRepositories()
            repos shouldHaveSize 2
        }

        // getRepository by name ///////////////////////////////////////////////////////////////////

        "getRepository by name returns matching repo" {
            val repo = TestStringRepo()
            val db = Database.of { listOf(repo) }

            val found = db.getRepository("test_strings")
            found shouldBe repo
        }

        "getRepository by name throws VaultException when not found" {
            val db = Database.withNoRepos

            shouldThrow<VaultException> {
                db.getRepository("missing")
            }
        }

        "getRepository by name throws cleanly for a missing name on every call" {
            val db = Database.of { listOf(TestStringRepo()) }

            // Two consecutive lookups for a missing name must both throw cleanly.
            shouldThrow<VaultException> { db.getRepository("missing") }
            shouldThrow<VaultException> { db.getRepository("missing") }
        }

        "many distinct unknown names leave the name cache at the registered names (ULTRA-00377)" {
            val lookup = SharedRepoClassLookup()
            val db = Database(
                repositories = SimpleLookup { listOf(TestStringRepo(), TestIntRepo()) },
                repoClassLookup = lookup,
                hookMarkers = lazy { emptyList() },
            )

            db.getRepository("test_strings").shouldBeInstanceOf<TestStringRepo>()
            lookup.cachedNameCount shouldBe 1

            (1..1000).forEach { i ->
                db.getRepositoryOrNull("unknown-$i") shouldBe null
            }

            val ex = shouldThrow<VaultException> { db.getRepository("unknown-1") }
            ex.message shouldBe "No repository with name 'unknown-1' was found"

            lookup.cachedNameCount shouldBe 1
            lookup.isNameCached("unknown-1") shouldBe false

            // Known names still resolve, the one cached before the unknown ones and one cached after them
            db.getRepository("test_strings").shouldBeInstanceOf<TestStringRepo>()
            db.getRepository("test_ints").shouldBeInstanceOf<TestIntRepo>()
            lookup.cachedNameCount shouldBe 2
        }

        // getRepository by class //////////////////////////////////////////////////////////////////

        "getRepository by class returns matching repo" {
            val repo = TestStringRepo()
            val db = Database.of { listOf(repo) }

            val found = db.getRepository(TestStringRepo::class)
            found shouldBe repo
        }

        "getRepository by class throws when not found" {
            val db = Database.withNoRepos

            shouldThrow<VaultException> {
                db.getRepository(TestStringRepo::class)
            }
        }

        // hasRepositoryStoring ////////////////////////////////////////////////////////////////////

        "hasRepositoryStoring returns true for stored type" {
            val repo = TestStringRepo()
            val db = Database.of { listOf(repo) }

            db.hasRepositoryStoring(String::class) shouldBe true
        }

        "hasRepositoryStoring returns false for unknown type" {
            val db = Database.of { listOf(TestStringRepo()) }

            db.hasRepositoryStoring(Int::class) shouldBe false
        }

        "hasRepositoryStoring caches negative lookups without NPE" {
            val db = Database.of { listOf(TestStringRepo()) }

            // Two consecutive lookups for a missing type must return false without throwing.
            db.hasRepositoryStoring(Int::class) shouldBe false
            db.hasRepositoryStoring(Int::class) shouldBe false
        }

        // getRepositoryStoring / getRepositoryStoringOrNull ///////////////////////////////////////

        "getRepositoryStoring returns the repo that stores the given type" {
            val repo = TestStringRepo()
            val db = Database.of { listOf(repo) }

            db.getRepositoryStoring(String::class) shouldBe repo
        }

        "getRepositoryStoring throws VaultException when no repo stores the type" {
            val db = Database.of { listOf(TestStringRepo()) }

            shouldThrow<VaultException> {
                db.getRepositoryStoring(Int::class)
            }
        }

        "getRepositoryStoringOrNull returns null when no repo stores the type" {
            val db = Database.of { listOf(TestStringRepo()) }

            db.getRepositoryStoringOrNull(Int::class) shouldBe null
        }

        // index operations ////////////////////////////////////////////////////////////////////////

        "validateIndexes returns one info per repository and changes nothing" {
            val log = mutableListOf<String>()
            val db = Database.of { listOf(RecordingRepoA(log), RecordingRepoB(log)) }

            db.validateIndexes().map { it.healthyIndexes.single().name } shouldBe listOf("a", "b")
            log shouldBe listOf("a:validate", "b:validate")
        }

        "ensureIndexes ensures every repo, then reports the state afterwards" {
            val log = mutableListOf<String>()
            val db = Database.of { listOf(RecordingRepoA(log), RecordingRepoB(log)) }

            val result = db.ensureIndexes()

            result.map { it.healthyIndexes.single().name } shouldBe listOf("a", "b")
            // all repos are ensured before anything is validated
            log shouldBe listOf("a:ensure", "b:ensure", "a:validate", "b:validate")
        }

        "recreateIndexes recreates every repo, then reports the state afterwards" {
            val log = mutableListOf<String>()
            val db = Database.of { listOf(RecordingRepoA(log), RecordingRepoB(log)) }

            val result = db.recreateIndexes()

            result.map { it.healthyIndexes.single().name } shouldBe listOf("a", "b")
            log shouldBe listOf("a:recreate", "b:recreate", "a:validate", "b:validate")
        }

        "ensureIndexes reports indexes that are still missing" {
            val log = mutableListOf<String>()
            val db = Database.of { listOf(RecordingRepoA(log, missing = true)) }

            val result = db.ensureIndexes().single()

            result.missingIndexes.single().name shouldBe "a"
            result.healthyIndexes.shouldBeEmpty()
        }

        // one failing repository does not leave the others untouched //////////////////////////////

        "ensureRepositories tries every repository when one fails, then throws naming the failed one" {
            val log = mutableListOf<String>()
            val db = Database.of { listOf(RecordingRepoA(log, failing = true), RecordingRepoB(log)) }

            val error = shouldThrow<VaultException> { db.ensureRepositories() }

            log shouldBe listOf("a:create", "b:create", "b:ensure")
            error.message shouldContain "1 of 2"
            error.message shouldContain "'a'"
            error.message shouldNotContain "'b'"
            error.cause!!.message shouldBe "a:create failed"
        }

        "ensureIndexes tries every repository when one fails, then throws naming the failed one" {
            val log = mutableListOf<String>()
            val db = Database.of { listOf(RecordingRepoA(log, failing = true), RecordingRepoB(log)) }

            val error = shouldThrow<VaultException> { db.ensureIndexes() }

            log shouldBe listOf("a:ensure", "b:ensure")
            error.message shouldContain "1 of 2"
            error.message shouldContain "'a'"
            error.cause!!.message shouldBe "a:ensure failed"
        }

        "recreateIndexes tries every repository when one fails, then throws naming the failed one" {
            val log = mutableListOf<String>()
            val db = Database.of { listOf(RecordingRepoA(log, failing = true), RecordingRepoB(log)) }

            val error = shouldThrow<VaultException> { db.recreateIndexes() }

            log shouldBe listOf("a:recreate", "b:recreate")
            error.message shouldContain "1 of 2"
            error.message shouldContain "'a'"
            error.cause!!.message shouldBe "a:recreate failed"
        }

        "recreateIndexes reports every failed repository, each cause attached" {
            val log = mutableListOf<String>()
            val db = Database.of { listOf(RecordingRepoA(log, failing = true), RecordingRepoB(log, failing = true)) }

            val error = shouldThrow<VaultException> { db.recreateIndexes() }

            error.message shouldContain "2 of 2"
            error.message shouldContain "'a', 'b'"
            error.cause!!.message shouldBe "a:recreate failed"
            error.suppressed.map { it.message } shouldBe listOf("b:recreate failed")
        }

        "each failure is reported as it happens, before the next repository is tried" {
            val log = mutableListOf<String>()
            val db = Database.of { listOf(RecordingRepoA(log, failing = true), RecordingRepoB(log, failing = true)) }
            val report: (Repository<*>, Throwable) -> Unit = { repo, e -> log.add("reported ${repo.name}: ${e.message}") }

            shouldThrow<VaultException> { db.ensureRepositories(onFailure = report) }
            shouldThrow<VaultException> { db.ensureIndexes(onFailure = report) }
            shouldThrow<VaultException> { db.recreateIndexes(onFailure = report) }

            log shouldBe listOf(
                "a:create", "reported a: a:create failed", "b:create", "reported b: b:create failed",
                "a:ensure", "reported a: a:ensure failed", "b:ensure", "reported b: b:ensure failed",
                "a:recreate", "reported a: a:recreate failed", "b:recreate", "reported b: b:recreate failed",
            )
        }

        "a cancelled caller stops recreateIndexes at once, unwrapped" {
            val log = mutableListOf<String>()
            val db = Database.of { listOf(RecordingRepoA(log, cancelling = true), RecordingRepoB(log)) }

            shouldThrow<CancellationException> {
                coroutineScope {
                    async { db.recreateIndexes() }.await()
                }
            }

            log shouldBe listOf("a:recreate")
        }

        // ensureId ////////////////////////////////////////////////////////////////////////////////

        "Repository.ensureId returns idOrKey unchanged if it contains a slash" {
            val repo = TestStringRepo()

            repo.ensureId("collection/key123") shouldBe "collection/key123"
        }

        "Repository.ensureId prepends repo name if idOrKey has no slash" {
            val repo = TestStringRepo()

            repo.ensureId("key123") shouldBe "test_strings/key123"
        }

        "Repository.ensureId round-trips with ensureKey" {
            val repo = TestStringRepo()

            repo.ensureId("key123") shouldBe "test_strings/key123"
            repo.ensureId("key123").ensureKey shouldBe "key123"
        }
    }
}

// Test fixtures ///////////////////////////////////////////////////////////////////////////////////

private class TestStringRepo : Repository<String> {
    override val name: String = "test_strings"
    override val connection: String = "default"
    override val storedType: TypeRef<String> = kType()

    override suspend fun findById(id: String?): Stored<String>? = null
    override suspend fun <X : String> insert(new: New<X>): Stored<X> = error("not implemented")
    override suspend fun <X : String> save(stored: Stored<X>): Stored<X> = error("not implemented")
    override suspend fun remove(idOrKey: String): RemoveResult = RemoveResult.empty
    override suspend fun removeAll(): RemoveResult = RemoveResult.empty
}

/**
 * Records index operations into a shared [log] so their order across repositories is observable.
 *
 * Subclassed per repository because `SimpleLookup` keys repositories by their runtime class — two
 * instances of the same class would collapse into one.
 */
private open class RecordingRepo(
    override val name: String,
    private val log: MutableList<String>,
    private val missing: Boolean,
    private val failing: Boolean,
    private val cancelling: Boolean,
) : Repository<String> {
    override val connection: String = "default"
    override val storedType: TypeRef<String> = kType()

    /** Records [op], then fails or cancels the caller when asked to. */
    private suspend fun record(op: String) {
        log.add("$name:$op")

        if (failing) error("$name:$op failed")

        if (cancelling) {
            currentCoroutineContext().cancel()
            awaitCancellation()
        }
    }

    override suspend fun ensureRepository() {
        record("create")
    }

    override suspend fun ensureIndexes() {
        record("ensure")
    }

    override suspend fun recreateIndexes() {
        record("recreate")
    }

    override suspend fun validateIndexes(): VaultModels.IndexesInfo {
        log.add("$name:validate")

        val index = VaultModels.IndexInfo(name = name, type = "persistent", fields = listOf("field"))

        return VaultModels.IndexesInfo(
            healthyIndexes = if (missing) emptyList() else listOf(index),
            missingIndexes = if (missing) listOf(index) else emptyList(),
            excessIndexes = emptyList(),
        )
    }

    override suspend fun findById(id: String?): Stored<String>? = null
    override suspend fun <X : String> insert(new: New<X>): Stored<X> = error("not implemented")
    override suspend fun <X : String> save(stored: Stored<X>): Stored<X> = error("not implemented")
    override suspend fun remove(idOrKey: String): RemoveResult = RemoveResult.empty
    override suspend fun removeAll(): RemoveResult = RemoveResult.empty
}

private class RecordingRepoA(
    log: MutableList<String>,
    missing: Boolean = false,
    failing: Boolean = false,
    cancelling: Boolean = false,
) : RecordingRepo(name = "a", log = log, missing = missing, failing = failing, cancelling = cancelling)

private class RecordingRepoB(
    log: MutableList<String>,
    missing: Boolean = false,
    failing: Boolean = false,
    cancelling: Boolean = false,
) : RecordingRepo(name = "b", log = log, missing = missing, failing = failing, cancelling = cancelling)

private class TestIntRepo : Repository<Int> {
    override val name: String = "test_ints"
    override val connection: String = "default"
    override val storedType: TypeRef<Int> = kType()

    override suspend fun findById(id: String?): Stored<Int>? = null
    override suspend fun <X : Int> insert(new: New<X>): Stored<X> = error("not implemented")
    override suspend fun <X : Int> save(stored: Stored<X>): Stored<X> = error("not implemented")
    override suspend fun remove(idOrKey: String): RemoveResult = RemoveResult.empty
    override suspend fun removeAll(): RemoveResult = RemoveResult.empty
}
