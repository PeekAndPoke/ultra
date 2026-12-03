package io.peekandpoke.ultra.vault.cli

import com.github.ajalt.clikt.core.CliktCommand
import io.peekandpoke.ultra.vault.Database
import io.peekandpoke.ultra.vault.VaultException
import kotlinx.coroutines.runBlocking

/**
 * CLI command `vault:repositories:ensure` — creates any missing repository collections and ensures
 * their indexes, via [Database.ensureRepositories].
 *
 * Index handling is not purely additive: an index whose fields changed is dropped and re-created;
 * one whose type or options changed is kept, with a warning (see [Database.ensureIndexes]).
 * Throws a [VaultException] naming the failed repositories after trying all of them; the CLI then exits
 * non-zero. Each failure is printed to stderr as it happens. Index refusals inside a repository are logged, not thrown.
 */
class VaultRepositoriesEnsureCommand(
    database: Lazy<Database>,
) : CliktCommand(name = "vault:repositories:ensure") {

    private val database: Database by database

    override fun run() = runBlocking {
        database.ensureRepositories { repo, e -> echoFailure(repo, e) }
    }
}
