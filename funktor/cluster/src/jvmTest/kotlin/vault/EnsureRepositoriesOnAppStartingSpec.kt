package io.peekandpoke.funktor.cluster.vault

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import io.peekandpoke.funktor.core.lifecycle.AppStartException
import io.peekandpoke.ultra.reflection.TypeRef
import io.peekandpoke.ultra.reflection.kType
import io.peekandpoke.ultra.vault.Database
import io.peekandpoke.ultra.vault.New
import io.peekandpoke.ultra.vault.RemoveResult
import io.peekandpoke.ultra.vault.Repository
import io.peekandpoke.ultra.vault.Stored
import io.peekandpoke.ultra.vault.VaultException

class EnsureRepositoriesOnAppStartingSpec : StringSpec({

    "each repository that fails is logged as it fails, every repository is tried, then the start stops" {
        val events = mutableListOf<String>()
        val database = Database.of { listOf(ErsFailingRepo(events), ErsHealthyRepo(events)) }

        val thrown = shouldThrow<AppStartException> {
            EnsureRepositoriesOnAppStarting(database).ensureOrThrow { message, e ->
                events.add("$message <${e.message}>")
            }
        }

        events shouldBe listOf(
            "ers_failing:create",
            "Repository 'ers_failing' could not be set up <unreachable>",
            "ers_healthy:create",
        )
        thrown.message shouldContain "'ers_failing'"
        thrown.cause.shouldBeInstanceOf<VaultException>()
    }

    "a start whose repositories are all ensured goes on" {
        val events = mutableListOf<String>()
        val database = Database.of { listOf(ErsHealthyRepo(events)) }

        EnsureRepositoriesOnAppStarting(database).ensureOrThrow { message, _ -> events.add(message) }

        events shouldBe listOf("ers_healthy:create")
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
