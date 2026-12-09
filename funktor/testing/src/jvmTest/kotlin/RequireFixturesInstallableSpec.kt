package io.peekandpoke.funktor.testing

import io.kotest.assertions.shouldFail
import io.kotest.assertions.throwables.shouldNotThrowAny
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.string.shouldContain
import io.peekandpoke.funktor.core.config.AppConfig
import io.peekandpoke.funktor.core.config.ktor.KtorConfig
import io.peekandpoke.funktor.core.fixtures.NullFixtureInstaller
import io.peekandpoke.funktor.core.fixtures.SimpleFixtureInstaller
import io.peekandpoke.ultra.log.NullLog

/** ULTRA-00056: a spec that asks for fixtures on a non-development environment fails loudly instead of running empty. */
class RequireFixturesInstallableSpec : StringSpec({

    fun configFor(environment: String) = AppConfig.of(
        ktor = KtorConfig(deployment = KtorConfig.Deployment(environment = environment))
    )

    "the NullFixtureInstaller fails the spec and names the environment" {
        val error = shouldFail { requireFixturesInstallable(NullFixtureInstaller(), configFor("staging")) }

        error.message shouldContain "the bound FixtureInstaller is the NullFixtureInstaller (environment 'staging'"
    }

    "a real installer, or none at all, passes" {
        val config = configFor("test")

        shouldNotThrowAny {
            requireFixturesInstallable(SimpleFixtureInstaller(emptyList(), NullLog, config), config)
            requireFixturesInstallable(null, config)
        }
    }
})
