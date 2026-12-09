package io.peekandpoke.funktor.core.fixtures

import io.peekandpoke.funktor.core.config.AppConfig
import io.peekandpoke.funktor.core.config.ktor.KtorConfig
import io.peekandpoke.funktor.core.fixtures.cli.InstallFixturesCliCommand
import io.peekandpoke.funktor.core.fixtures.cli.ListFixturesCliCommand
import io.peekandpoke.ultra.kontainer.KontainerBuilder
import io.peekandpoke.ultra.kontainer.module

internal fun KontainerBuilder.funktorFixtures(config: AppConfig) = module(Funktor_Fixtures, config)

/**
 * Funktor_Fixtures kontainer module. Fixtures wipe whole repos, so they install only on the development allow-list
 * ([KtorConfig.isDevelopment]); every other environment gets the [NullFixtureInstaller] and no CLI commands.
 */
internal val Funktor_Fixtures = module { config: AppConfig ->

    if (config.ktor.isDevelopment) {

        singleton(FixtureInstaller::class, SimpleFixtureInstaller::class)

        // Cli commands
        dynamic(InstallFixturesCliCommand::class)
        dynamic(ListFixturesCliCommand::class)
    } else {

        singleton(FixtureInstaller::class, NullFixtureInstaller::class)
    }
}
