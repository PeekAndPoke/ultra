package io.peekandpoke.funktor.testing

import io.kotest.assertions.shouldFail
import io.kotest.core.listeners.BeforeSpecListener
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.string.shouldContain
import io.ktor.server.testing.TestApplication
import io.peekandpoke.funktor.core.App
import io.peekandpoke.funktor.core.AppArgs
import io.peekandpoke.funktor.core.AppKontainers
import io.peekandpoke.funktor.core.config.AppConfig
import io.peekandpoke.funktor.core.config.funktor.FunktorConfig
import io.peekandpoke.funktor.core.config.ktor.KtorConfig
import io.peekandpoke.funktor.core.fixtures.FixtureInstaller
import io.peekandpoke.funktor.core.fixtures.FixtureLoader
import io.peekandpoke.funktor.core.fixtures.NullFixtureInstaller
import io.peekandpoke.funktor.core.funktorApp
import io.peekandpoke.ultra.common.model.Redacted
import io.peekandpoke.ultra.kontainer.kontainer as blueprint

data class FixtureListenersTestConfig(
    override val ktor: KtorConfig = KtorConfig(deployment = KtorConfig.Deployment(environment = "staging")),
    override val funktor: FunktorConfig = FunktorConfig(),
    override val keys: Map<String, Redacted<String>> = emptyMap(),
) : AppConfig

/** An [AppSpec] on a non-development environment: its kontainer binds the [NullFixtureInstaller]. Never run itself. */
private class NullInstallerAppSpec : AppSpec<FixtureListenersTestConfig>(
    funktorApp<FixtureListenersTestConfig>(kontainers = { error("not used: createTestBed is overridden") })
) {
    override fun createTestBed(): TestBed<FixtureListenersTestConfig> {
        val config = FixtureListenersTestConfig()
        val kontainers = AppKontainers(blueprint { singleton(FixtureInstaller::class, NullFixtureInstaller::class) })
        val app = App(args = AppArgs(emptyList()), config = config, kontainers = kontainers)

        return TestBed(app = app, kontainer = kontainers.create(), engine = TestApplication {})
    }

    /** Registers what [register] registers and returns the one [BeforeSpecListener] it added. */
    fun listenerOf(register: NullInstallerAppSpec.() -> Unit): BeforeSpecListener {
        val before = extensions().toSet()
        register()

        return extensions().filter { it !in before }.filterIsInstance<BeforeSpecListener>().also { it shouldHaveSize 1 }
            .single()
    }
}

/** A loader that must never run. */
private object NeverLoaded : FixtureLoader

/** ULTRA-00056: the fixture listeners of [AppSpec] fail the spec when the bound installer is the Null one. */
class AppSpecFixtureListenersSpec : StringSpec({

    "installAllFixturesBeforeSpec fails the spec on a NullFixtureInstaller" {
        val spec = NullInstallerAppSpec()
        val listener = spec.listenerOf { installAllFixturesBeforeSpec() }

        shouldFail { listener.beforeSpec(spec) }.message shouldContain "is the NullFixtureInstaller (environment 'staging'"
    }

    "installFixturesBeforeSpec fails the spec on a NullFixtureInstaller" {
        val spec = NullInstallerAppSpec()
        val listener = spec.listenerOf { installFixturesBeforeSpec(NeverLoaded) }

        shouldFail { listener.beforeSpec(spec) }.message shouldContain "is the NullFixtureInstaller (environment 'staging'"
    }
})
