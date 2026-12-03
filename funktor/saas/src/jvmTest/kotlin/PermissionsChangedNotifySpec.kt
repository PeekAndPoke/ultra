package io.peekandpoke.funktor.saas

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.peekandpoke.funktor.core.security.PermissionsChangedListener
import io.peekandpoke.funktor.saas.storage.notifyAll
import io.peekandpoke.ultra.security.user.UserId
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.milliseconds

/** How the saas storages tell the permission listeners: all of them, bounded in time, the first failure thrown. */
class PermissionsChangedNotifySpec : StringSpec({

    "every listener hears, though one fails before it; the first failure is thrown at the end" {
        val heard = mutableListOf<String>()
        val listeners = listOf(
            PermissionsChangedListener { error("the first one fails") },
            PermissionsChangedListener { ids -> heard += ids.map { it.value } },
        )

        shouldThrow<IllegalStateException> { listeners.notifyAll(setOf(UserId("u1"))) }.message shouldBe
                "the first one fails"
        heard shouldBe listOf("u1")
    }

    "a hung listener cannot hold the write forever: the bound fires as an ordinary failure" {
        val listeners = listOf(PermissionsChangedListener { delay(60_000) })

        val started = System.currentTimeMillis()
        shouldThrow<IllegalStateException> { listeners.notifyAll(setOf(UserId("u1")), timeout = 200.milliseconds) }

        (System.currentTimeMillis() - started < 10_000) shouldBe true
    }
})
