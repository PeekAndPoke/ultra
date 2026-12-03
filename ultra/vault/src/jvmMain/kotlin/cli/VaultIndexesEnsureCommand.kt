package io.peekandpoke.ultra.vault.cli

import com.github.ajalt.clikt.core.CliktCommand
import io.peekandpoke.ultra.vault.Database
import io.peekandpoke.ultra.vault.VaultException
import kotlinx.coroutines.runBlocking

/**
 * CLI command `vault:indexes:ensure` — brings indexes in line with their definitions, via
 * [Database.ensureIndexes].
 *
 * Not purely additive: missing indexes are created, and an index whose fields changed is dropped
 * and re-created. One whose type or options changed is kept, with a warning (`vault:indexes:re-create`
 * rebuilds it). Throws a [VaultException] naming the failed repositories after trying all of them; the CLI then exits
 * non-zero. Each failure is printed to stderr as it happens. Index refusals inside a repository are logged, not thrown.
 */
class VaultIndexesEnsureCommand(
    database: Lazy<Database>,
) : CliktCommand(name = "vault:indexes:ensure") {

    private val database: Database by database

    override fun run() {
        runBlocking {
            database.ensureIndexes { repo, e -> echoFailure(repo, e) }
        }
    }
}
