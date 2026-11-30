package io.peekandpoke.ultra.vault

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.throwables.shouldThrowAny
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.peekandpoke.ultra.slumber.Codec
import io.peekandpoke.ultra.slumber.awake

class VaultConfigSpec : StringSpec({

    "VaultConfig default has profile=false and explain=false" {
        val config = VaultConfig()

        config.profile shouldBe false
        config.explain shouldBe false
    }

    "VaultConfig.default companion returns same defaults" {
        val config = VaultConfig.default

        config.profile shouldBe false
        config.explain shouldBe false
    }

    "VaultConfig copy changes only specified fields" {
        val original = VaultConfig(profile = true, explain = true)
        val copied = original.copy(explain = false)

        copied.profile shouldBe true
        copied.explain shouldBe false
    }

    "VaultConfig default hook depth limit is 5" {
        VaultConfig().maxHookDepth shouldBe 5
        VaultConfig.default.maxHookDepth shouldBe VaultHookScope.DEFAULT_MAX_HOOK_DEPTH
    }

    "VaultConfig maxHookDepth is optional when read from config" {
        // An app config's vault block that predates the setting must still load
        val config = Codec.default.awake(VaultConfig::class, mapOf("profile" to true, "explain" to false))

        config shouldBe VaultConfig(profile = true, explain = false, maxHookDepth = 5)
    }

    "VaultConfig maxHookDepth is read from config" {
        val config = Codec.default.awake(VaultConfig::class, mapOf("maxHookDepth" to 8))

        config?.maxHookDepth shouldBe 8
    }

    "VaultConfig rejects a hook depth limit below 1" {
        shouldThrow<IllegalArgumentException> { VaultConfig(maxHookDepth = 0) }
    }

    "VaultConfig fails fast on a hook depth limit below 1 read from config" {
        val error = shouldThrowAny { Codec.default.awake(VaultConfig::class, mapOf("maxHookDepth" to 0)) }

        generateSequence(error) { it.cause }.any { it is IllegalArgumentException } shouldBe true
    }
})
