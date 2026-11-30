package io.peekandpoke.ultra.vault

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.peekandpoke.ultra.datetime.Kronos
import io.peekandpoke.ultra.kontainer.ServiceKind
import io.peekandpoke.ultra.kontainer.ServiceType
import io.peekandpoke.ultra.kontainer.kontainer
import io.peekandpoke.ultra.log.ultraLogging
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.seconds

class VaultHookScopeWiringSpec : StringSpec({

    "the hook scope must be shared across kontainers created from one blueprint" {
        val blueprint = kontainer {
            singleton(Kronos::class) { Kronos.systemUtc }

            ultraLogging()
            ultraVault(VaultConfig())
        }

        // The binder binds the app scope on the startup kontainer, while every request creates its
        // own. If these were different instances, bind() would be invisible to all requests and
        // the deferred path would silently never run.
        val fromSystemKontainer = blueprint.create().get(VaultHookScope::class)
        val fromRequestKontainer = blueprint.create().get(VaultHookScope::class)

        (fromSystemKontainer === fromRequestKontainer) shouldBe true
    }

    "the hook scope must be a true singleton, not semi-dynamic" {
        val blueprint = kontainer {
            singleton(Kronos::class) { Kronos.systemUtc }

            ultraLogging()
            ultraVault(VaultConfig())
        }

        // Guards the root cause directly: any (transitively) dynamic constructor dependency
        // promotes this to SemiDynamic, which is one instance per kontainer
        val provider = blueprint.create().getProvider(DeferredVaultHookScope::class)

        provider.type shouldBe ServiceType.Singleton
        provider.kind shouldBe ServiceKind.Static
    }

    "the hook scope uses the depth limit from the VaultConfig" {
        val blueprint = kontainer {
            singleton(Kronos::class) { Kronos.systemUtc }

            ultraLogging()
            ultraVault(VaultConfig(maxHookDepth = 2))
        }

        // Unbound, so hooks run inline and the chain is done when save() returns
        val scope = blueprint.create().get(VaultHookScope::class)
        var saves = 0
        lateinit var save: suspend () -> Unit
        save = {
            saves++
            if (saves < 100) scope.runHook("a.onAfterSave") { save() }
        }

        withTimeout(10.seconds) { save() }

        saves shouldBe 3
    }
})
