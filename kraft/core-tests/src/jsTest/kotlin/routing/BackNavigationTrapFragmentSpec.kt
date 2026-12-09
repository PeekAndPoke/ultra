package io.peekandpoke.kraft.coretests.routing

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.peekandpoke.kraft.components.NoProps
import io.peekandpoke.kraft.components.PureComponent
import io.peekandpoke.kraft.components.comp
import io.peekandpoke.kraft.routing.BackNavigationTrap
import io.peekandpoke.kraft.routing.BackNavigationTrap.Companion.trapBackNavigation
import io.peekandpoke.kraft.routing.RouterComponent
import io.peekandpoke.kraft.routing.Static
import io.peekandpoke.kraft.testing.TestBed
import io.peekandpoke.kraft.testing.awaitUri
import io.peekandpoke.kraft.testing.eventually
import io.peekandpoke.kraft.vdom.VDom
import io.peekandpoke.ultra.streams.StreamSource
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.delay
import kotlinx.html.Tag
import kotlinx.html.a
import kotlinx.html.div
import kotlinx.html.id
import org.w3c.dom.HTMLElement

private const val START_MARKER = "--fragment-spec-start--"

/** Goes back entry by entry until the history state is [marker]. */
private suspend fun backTo(marker: String) {
    repeat(10) {
        if (window.history.state == marker) return

        val before = window.location.href to window.history.state
        window.history.back()
        // A traversal is asynchronous: wait until it landed
        var waited = 0
        while ((window.location.href to window.history.state) == before && waited++ < 50) delay(10)
        delay(20)
    }

    (window.history.state == marker) shouldBe true
}

/** How often a trap's block ran. */
private class TrapCalls {
    var count = 0
}

@Suppress("TestFunctionName")
private fun Tag.CountingTrap(calls: TrapCalls) = comp { CountingTrap(it, calls) }

/** A Back trap that counts its calls and keeps the user on the page. */
private class CountingTrap(ctx: NoProps, calls: TrapCalls) : PureComponent(ctx) {
    @Suppress("unused")
    private val trap = trapBackNavigation {
        calls.count++
        BackNavigationTrap.TrapResult.Stop
    }

    override fun VDom.render() {
        div(classes = "trapped") { }
    }
}

@Suppress("TestFunctionName")
private fun Tag.AnchorPage(open: StreamSource<Boolean>, calls: TrapCalls) = comp { AnchorPage(it, open, calls) }

private class AnchorPage(ctx: NoProps, open: StreamSource<Boolean>, private val calls: TrapCalls) : PureComponent(ctx) {
    private val isOpen by subscribingTo(open)

    override fun VDom.render() {
        div(classes = "page") {
            a(href = "#section", classes = "anchor") { +"to the section" }
            div { id = "section" }
            if (isOpen) CountingTrap(calls)
        }
    }
}

private enum class FragmentTrapStrategy { Hash, Path }

/**
 * ULTRA-00203: an in-page anchor pushes a fragment-only history entry and fires popstate. An active Back trap must not
 * take that for leaving the page; a real Back out of the trap must still reach it.
 */
class BackNavigationTrapFragmentSpec : StringSpec({

    suspend fun withTrap(
        strategy: FragmentTrapStrategy,
        test: suspend (calls: TrapCalls) -> Unit,
    ) {
        val originalHref = window.location.href
        val open = StreamSource(false)
        val calls = TrapCalls()

        try {
            TestBed.preact(
                appSetup = {
                    routing {
                        if (strategy == FragmentTrapStrategy.Path) usePathStrategy()
                        mount(Static("/list")) { AnchorPage(open, calls) }
                    }
                },
                view = { RouterComponent() },
            ) {
                router.navToUri("/list?f=1")
                router.awaitUri("/list?f=1")
                eventually { (document.querySelector(".page") != null) shouldBe true }
                window.history.replaceState(START_MARKER, "", window.location.href)

                open(true)
                eventually { (document.querySelector(".trapped") != null) shouldBe true }

                test(calls)

                open(false)
                eventually { (document.querySelector(".trapped") == null) shouldBe true }
                // The trap's back runs on a queue of its own
                delay(100)

                // Back to where the test began, so the next spec's pushState drops the entries this one left
                backTo(START_MARKER)
            }
        } finally {
            window.history.replaceState(null, "", originalHref.substringBefore('#'))
        }
    }

    fun clickAnchor() {
        (document.querySelector(".anchor") as HTMLElement).click()
    }

    "Path: an in-page anchor click with an active trap does not invoke the trap" {
        withTrap(FragmentTrapStrategy.Path) { calls ->
            clickAnchor()
            eventually { window.location.hash shouldBe "#section" }
            // popstate is dispatched after the navigation
            delay(100)

            calls.count shouldBe 0
        }
    }

    "Path: Back out of the trap still invokes it" {
        withTrap(FragmentTrapStrategy.Path) { calls ->
            window.history.back()
            eventually { calls.count shouldBe 1 }
        }
    }

    "Path: after an anchor, Back returns to the trap's entry, and the next Back invokes the trap" {
        withTrap(FragmentTrapStrategy.Path) { calls ->
            clickAnchor()
            eventually { window.location.hash shouldBe "#section" }

            window.history.back()
            eventually { window.location.hash shouldBe "" }
            delay(100)
            calls.count shouldBe 0

            window.history.back()
            eventually { calls.count shouldBe 1 }
        }
    }

    "Hash: Back out of the trap still invokes it" {
        withTrap(FragmentTrapStrategy.Hash) { calls ->
            window.history.back()
            eventually { calls.count shouldBe 1 }
        }
    }
})
