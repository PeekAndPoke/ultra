package io.peekandpoke.ultra.vault.cli

import com.github.ajalt.clikt.core.CliktCommand
import io.peekandpoke.ultra.vault.Database
import io.peekandpoke.ultra.vault.VaultException
import kotlinx.coroutines.runBlocking

/**
 * CLI command `vault:indexes:re-create` — drops every non-primary index and re-creates it from the
 * current definitions, via [Database.recreateIndexes].
 *
 * Destructive: on a live database, queries lose index support for the window between drop and
 * re-create. Throws a [VaultException] naming the failed repositories after trying all of them; the CLI then exits
 * non-zero. Each failure is printed to stderr as it happens. Index refusals inside a repository are logged, not thrown.
 */
class VaultIndexesRecreateCommand(
    database: Lazy<Database>,
) : CliktCommand(name = "vault:indexes:re-create") {

    private val database: Database by database

    override fun run() {
        runBlocking {
            database.recreateIndexes { repo, e -> echoFailure(repo, e) }
        }
    }
}
