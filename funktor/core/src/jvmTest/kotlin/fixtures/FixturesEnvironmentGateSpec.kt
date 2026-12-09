package io.peekandpoke.funktor.core.fixtures

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import io.peekandpoke.funktor.core.config.AppConfig
import io.peekandpoke.funktor.core.config.ktor.KtorConfig
import io.peekandpoke.funktor.core.fixtures.cli.InstallFixturesCliCommand
import io.peekandpoke.funktor.core.fixtures.cli.ListFixturesCliCommand
import io.peekandpoke.ultra.kontainer.Kontainer
import io.peekandpoke.ultra.kontainer.kontainer
import io.peekandpoke.ultra.log.Log
import io.peekandpoke.ultra.log.NullLog

/**
 * ULTRA-00056: fixture loaders wipe whole repos (auth records, organisations), so fixtures install only on the
 * development allow-list. Every other environment, known or unknown, gets the [NullFixtureInstaller].
 */
class FixturesEnvironmentGateSpec : StringSpec({

    fun configFor(environment: String) = AppConfig.of(
        ktor = KtorConfig(deployment = KtorConfig.Deployment(environment = environment))
    )

    /** A loader that records whether anything ran it. */
    class WipingLoader : FixtureLoader {
        var prepared = 0
        var loaded = 0

        override suspend fun prepare(result: FixtureLoader.MutableResult) {
            prepared++
        }

        override suspend fun load(result: FixtureLoader.MutableResult) {
            loaded++
        }
    }

    fun kontainerFor(config: AppConfig, loader: FixtureLoader = WipingLoader()): Kontainer = kontainer {
        instance(config)
        instance(Log::class, NullLog)
        instance(FixtureLoader::class, loader)
        funktorFixtures(config)
    }.create()

    val development = listOf("dev", "DEV", "test", "qa", "qa-eu", "qa2")

    val notDevelopment = listOf(
        "prod", "live", "production", "PROD",
        "staging", "prd", "preprod", "production-eu", " dev", "qatar",
        "", "\${ENV}",
    )

    "development environments get the SimpleFixtureInstaller and the fixture CLI commands" {
        development.forEach { env ->
            withClue("environment '$env'") {
                val kontainer = kontainerFor(configFor(env))

                kontainer.get(FixtureInstaller::class).shouldBeInstanceOf<SimpleFixtureInstaller>()
                kontainer.getOrNull(InstallFixturesCliCommand::class).shouldNotBeNull()
                kontainer.getOrNull(ListFixturesCliCommand::class).shouldNotBeNull()
            }
        }
    }

    "every other environment gets the NullFixtureInstaller and no fixture CLI commands" {
        notDevelopment.forEach { env ->
            withClue("environment '$env'") {
                val kontainer = kontainerFor(configFor(env))

                kontainer.get(FixtureInstaller::class).shouldBeInstanceOf<NullFixtureInstaller>()
                kontainer.getOrNull(InstallFixturesCliCommand::class).shouldBeNull()
                kontainer.getOrNull(ListFixturesCliCommand::class).shouldBeNull()
            }
        }
    }

    "the default configuration gets the NullFixtureInstaller" {
        kontainerFor(AppConfig.of()).get(FixtureInstaller::class).shouldBeInstanceOf<NullFixtureInstaller>()
    }

    "a SimpleFixtureInstaller registered outside development refuses to clear or install" {
        notDevelopment.forEach { env ->
            withClue("environment '$env'") {
                val loader = WipingLoader()
                val installer = SimpleFixtureInstaller(
                    allLoaders = listOf(loader),
                    log = NullLog,
                    config = configFor(env),
                )

                val refusal = "Refusing to run fixtures"

                shouldThrow<IllegalStateException> { installer.clear() }.message shouldContain refusal
                shouldThrow<IllegalStateException> { installer.install() }.message shouldContain refusal
                shouldThrow<IllegalStateException> { installer.installSelected(loader) }.message shouldContain refusal
                shouldThrow<IllegalStateException> { installer.clearAndInstall() }.message shouldContain refusal

                loader.prepared shouldBe 0
                loader.loaded shouldBe 0

                // Read-only, so it stays available (the superuser introspection lists loaders)
                installer.getLoaders() shouldBe listOf(loader)
            }
        }
    }

    "a SimpleFixtureInstaller in development clears and installs" {
        val loader = WipingLoader()
        val installer = SimpleFixtureInstaller(allLoaders = listOf(loader), log = NullLog, config = configFor("test"))

        installer.clear()
        loader.prepared shouldBe 1

        installer.install().successful shouldBe true
        loader.loaded shouldBe 1

        installer.installSelected(loader).successful shouldBe true
        loader.loaded shouldBe 2
    }
})
