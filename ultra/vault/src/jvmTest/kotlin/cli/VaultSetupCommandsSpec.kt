package io.peekandpoke.ultra.vault.cli

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.context
import com.github.ajalt.clikt.core.parse
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.peekandpoke.ultra.reflection.TypeRef
import io.peekandpoke.ultra.reflection.kType
import io.peekandpoke.ultra.vault.Database
import io.peekandpoke.ultra.vault.New
import io.peekandpoke.ultra.vault.RemoveResult
import io.peekandpoke.ultra.vault.Repository
import io.peekandpoke.ultra.vault.Stored
import io.peekandpoke.ultra.vault.VaultException

/** The setup commands print each failed repository to stderr as it fails, then exit through the summary. */
class VaultSetupCommandsSpec : StringSpec({

    val db = Database.of { listOf(CliFailingRepo(), CliHealthyRepo()) }

    fun CliktCommand.runCapturing(): List<String> {
        val echoed = mutableListOf<String>()

        context {
            echoMessage = { _, message, _, err -> echoed.add("${if (err) "err" else "out"}: $message") }
        }

        shouldThrow<VaultException> { parse(emptyList()) }

        return echoed
    }

    "vault:repositories:ensure" {
        VaultRepositoriesEnsureCommand(lazy { db }).runCapturing() shouldBe
                listOf("err: Repository 'cli_failing' failed: IllegalStateException: create failed")
    }

    "vault:indexes:ensure" {
        VaultIndexesEnsureCommand(lazy { db }).runCapturing() shouldBe
                listOf("err: Repository 'cli_failing' failed: IllegalStateException: ensure failed")
    }

    "vault:indexes:re-create" {
        VaultIndexesRecreateCommand(lazy { db }).runCapturing() shouldBe
                listOf("err: Repository 'cli_failing' failed: IllegalStateException: recreate failed")
    }
})

// Test fixtures ///////////////////////////////////////////////////////////////////////////////////

private abstract class CliRepo(override val name: String) : Repository<String> {
    override val connection: String = "default"
    override val storedType: TypeRef<String> = kType()

    override suspend fun findById(id: String?): Stored<String>? = null
    override suspend fun <X : String> insert(new: New<X>): Stored<X> = error("not implemented")
    override suspend fun <X : String> save(stored: Stored<X>): Stored<X> = error("not implemented")
    override suspend fun remove(idOrKey: String): RemoveResult = RemoveResult.empty
    override suspend fun removeAll(): RemoveResult = RemoveResult.empty
}

private class CliFailingRepo : CliRepo("cli_failing") {
    override suspend fun ensureRepository() = error("create failed")
    override suspend fun ensureIndexes() = error("ensure failed")
    override suspend fun recreateIndexes() = error("recreate failed")
}

private class CliHealthyRepo : CliRepo("cli_healthy")
