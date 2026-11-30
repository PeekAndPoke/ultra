package io.peekandpoke.ultra.vault.cli

import com.github.ajalt.clikt.core.CliktCommand
import io.peekandpoke.ultra.vault.Database
import kotlinx.coroutines.runBlocking

/**
 * CLI command `vault:indexes:ensure` — brings indexes in line with their definitions, via
 * [Database.ensureIndexes].
 *
 * Not purely additive: missing indexes are created, and an index whose fields changed is dropped
 * and re-created. One whose type or options changed is kept, with a warning (`vault:indexes:re-create`
 * rebuilds it). Always exits 0 and prints nothing itself; check the driver's log output for failures
 * and warnings.
 */
class VaultIndexesEnsureCommand(
    database: Lazy<Database>,
) : CliktCommand(name = "vault:indexes:ensure") {

    private val database: Database by database

    override fun run() {
        runBlocking {
            database.ensureIndexes()
        }
    }
}
