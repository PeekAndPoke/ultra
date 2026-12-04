package io.peekandpoke.funktor.cluster.vault

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.peekandpoke.funktor.core.lifecycle.AppLifeCycleHooks
import io.peekandpoke.funktor.core.lifecycle.AppStartFindings
import io.peekandpoke.ultra.reflection.TypeRef
import io.peekandpoke.ultra.reflection.kType
import io.peekandpoke.ultra.vault.Database
import io.peekandpoke.ultra.vault.New
import io.peekandpoke.ultra.vault.RemoveResult
import io.peekandpoke.ultra.vault.Repository
import io.peekandpoke.ultra.vault.Stored

class EnsureRepositoriesOnAppStartingSpec : StringSpec({

    "each repository that fails is logged as it fails and reported as an error, every repository is tried" {
        val events = mutableListOf<String>()
        val findings = AppStartFindings()
        val database = Database.of { listOf(ErsFailingRepo(events), ErsHealthyRepo(events)) }

        EnsureRepositoriesOnAppStarting(database, findings).ensure { message, e ->
            events.add("$message <${e.message}>")
        }

        events shouldBe listOf(
            "ers_failing:create",
            "Repository 'ers_failing' could not be set up (IllegalStateException) <unreachable>",
            "ers_healthy:create",
        )
        findings.errors shouldBe listOf(
            AppStartFindings.Finding(
                source = EnsureRepositoriesOnAppStarting.SOURCE,
                message = "Repository 'ers_failing' could not be set up (IllegalStateException)",
            )
        )
    }

    "a start whose repositories are all ensured reports nothing" {
        val events = mutableListOf<String>()
        val findings = AppStartFindings()
        val database = Database.of { listOf(ErsHealthyRepo(events)) }

        EnsureRepositoriesOnAppStarting(database, findings).ensure { message, _ -> events.add(message) }

        events shouldBe listOf("ers_healthy:create")
        findings.errors.shouldBeEmpty()
        findings.warnings.shouldBeEmpty()
    }

    "with errors already reported, no repository is touched, and the skip is a warning" {
        val events = mutableListOf<String>()
        val findings = AppStartFindings().apply { error("Earlier check", "a problem") }
        val database = Database.of { listOf(ErsFailingRepo(events), ErsHealthyRepo(events)) }

        EnsureRepositoriesOnAppStarting(database, findings).ensure { message, _ -> events.add(message) }

        events.shouldBeEmpty()
        findings.errors.size shouldBe 1
        findings.warnings.single().source shouldBe EnsureRepositoriesOnAppStarting.SOURCE
    }

    "a failure outside the repositories is ONE error" {
        val events = mutableListOf<String>()
        val findings = AppStartFindings()
        val database = Database.of { error("x") }

        EnsureRepositoriesOnAppStarting(database, findings).ensure { message, _ -> events.add(message) }

        events shouldBe listOf("Repositories could not be set up")
        findings.errors shouldBe listOf(
            AppStartFindings.Finding(
                source = EnsureRepositoriesOnAppStarting.SOURCE,
                message = "Repositories could not be set up (IllegalStateException), see the log",
            )
        )
    }

    "runs after the start checks" {
        val ensure = EnsureRepositoriesOnAppStarting(Database.withNoRepos, AppStartFindings())
        val hookCheck = ValidateRepositoryHooksOnAppStarting(Database.withNoRepos, AppStartFindings())

        (ensure.executionOrder < AppLifeCycleHooks.ExecutionOrder.StartChecks) shouldBe true
        (hookCheck.executionOrder > ensure.executionOrder) shouldBe true
    }
})

// Test fixtures ///////////////////////////////////////////////////////////////////////////////////

private abstract class ErsRepo(override val name: String, val events: MutableList<String>) : Repository<String> {
    override val connection: String = "default"
    override val storedType: TypeRef<String> = kType()

    override suspend fun findById(id: String?): Stored<String>? = null
    override suspend fun <X : String> insert(new: New<X>): Stored<X> = error("not implemented")
    override suspend fun <X : String> save(stored: Stored<X>): Stored<X> = error("not implemented")
    override suspend fun remove(idOrKey: String): RemoveResult = RemoveResult.empty
    override suspend fun removeAll(): RemoveResult = RemoveResult.empty
}

private class ErsFailingRepo(events: MutableList<String>) : ErsRepo("ers_failing", events) {
    override suspend fun ensureRepository() {
        events.add("$name:create")
        error("unreachable")
    }
}

private class ErsHealthyRepo(events: MutableList<String>) : ErsRepo("ers_healthy", events) {
    override suspend fun ensureRepository() {
        events.add("$name:create")
    }
}
