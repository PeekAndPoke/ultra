package io.peekandpoke.ultra.vault.cli

import com.github.ajalt.clikt.core.CliktCommand
import io.peekandpoke.ultra.vault.Repository

/** Prints a repository that failed to stderr, as it fails; the command then ends with the summary. */
internal fun CliktCommand.echoFailure(repository: Repository<*>, error: Throwable) {
    echo("Repository '${repository.name}' failed: ${error::class.simpleName}: ${error.message}", err = true)
}
