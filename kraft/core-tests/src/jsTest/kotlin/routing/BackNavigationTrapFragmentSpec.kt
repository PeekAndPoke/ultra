package io.peekandpoke.kraft.coretests.routing

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.peekandpoke.kraft.components.NoProps
import io.peekandpoke.kraft.components.PureComponent
import io.peekandpoke.kraft.components.comp
import io.peekandpoke.kraft.routing.BackNavigationTrap
import io.peekandpoke.kraft.routing.BackNavigationTrap.Companion.trapBackNavigation
import io.peekandpoke.kraft.routing.Router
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

    /** The trap of the [CountingTrap] that counts here, once mounted. */
    var trap: BackNavigationTrap? = null
}

@Suppress("TestFunctionName")
private fun Tag.CountingTrap(calls: TrapCalls, css: String) = comp { CountingTrap(it, calls, css) }

/** A Back trap that counts its calls and keeps the user on the page. */
private class CountingTrap(ctx: NoProps, calls: TrapCalls, private val css: String) : PureComponent(ctx) {
    @Suppress("unused")
    private val trap = trapBackNavigation {
        calls.count++
        BackNavigationTrap.TrapResult.Stop
    }.also { calls.trap = it }

    override fun VDom.render() {
        div(classes = css) { }
    }
}

/** The page's two traps: [lower] opens first, [upper] stacks on it (a modal on a modal). */
private class Traps {
    val lower = StreamSource(false)
    val upper = StreamSource(false)
    val lowerCalls = TrapCalls()
    val upperCalls = TrapCalls()
}

@Suppress("TestFunctionName")
private fun Tag.AnchorPage(traps: Traps) = comp { AnchorPage(it, traps) }

private class AnchorPage(ctx: NoProps, private val traps: Traps) : PureComponent(ctx) {
    private val lowerOpen by subscribingTo(traps.lower)
    private val upperOpen by subscribingTo(traps.upper)

    override fun VDom.render() {
        div(classes = "page") {
            a(href = "#section", classes = "anchor") { +"to the section" }
            a(href = "#/other", classes = "route-link") { +"to another route (hash routing)" }
            div { id = "section" }
            if (lowerOpen) CountingTrap(traps.lowerCalls, "trapped")
            if (upperOpen) CountingTrap(traps.upperCalls, "trapped-upper")
        }
    }
}

/** A layout around the router: its trap ([Traps.lower]) outlives the pages. */
@Suppress("TestFunctionName")
private fun Tag.TrapLayout(traps: Traps) = comp { TrapLayout(it, traps) }

private class TrapLayout(ctx: NoProps, private val traps: Traps) : PureComponent(ctx) {
    private val lowerOpen by subscribingTo(traps.lower)

    override fun VDom.render() {
        div {
            if (lowerOpen) CountingTrap(traps.lowerCalls, "trapped")
            RouterComponent()
        }
    }
}

/** A page with a modal-like trap ([Traps.upper]). */
@Suppress("TestFunctionName")
private fun Tag.ModalPage(traps: Traps) = comp { ModalPage(it, traps) }

private class ModalPage(ctx: NoProps, private val traps: Traps) : PureComponent(ctx) {
    private val upperOpen by subscribingTo(traps.upper)

    override fun VDom.render() {
        div(classes = "modal-page") {
            if (upperOpen) CountingTrap(traps.upperCalls, "trapped-upper")
        }
    }
}

private enum class FragmentTrapStrategy { Hash, Path }

/**
 * ULTRA-00203: an in-page anchor pushes a fragment-only history entry and fires popstate. An active Back trap must not
 * take that for leaving the page; a real Back out of the trap must still reach it.
 */
class BackNavigationTrapFragmentSpec : StringSpec({

    /**
     * Opens the lower trap on `/list?f=1` and runs [test]; with [startAt], that page comes first in the history, and
     * [belowState] is the history state of the entry below the trap. Goes back to where it began afterwards.
     */
    suspend fun withTrap(
        strategy: FragmentTrapStrategy,
        startAt: String? = null,
        belowState: String? = null,
        test: suspend (traps: Traps, router: Router) -> Unit,
    ) {
        val originalHref = window.location.href
        val traps = Traps()

        try {
            TestBed.preact(
                appSetup = {
                    routing {
                        if (strategy == FragmentTrapStrategy.Path) usePathStrategy()
                        mount(Static("/list")) { AnchorPage(traps) }
                        mount(Static("/other")) { }
                    }
                },
                view = { RouterComponent() },
            ) {
                if (startAt != null) {
                    router.navToUri(startAt)
                    router.awaitUri(startAt)
                    window.history.replaceState(START_MARKER, "", window.location.href)
                }

                router.navToUri("/list?f=1")
                router.awaitUri("/list?f=1")
                eventually { (document.querySelector(".page") != null) shouldBe true }
                if (startAt == null) window.history.replaceState(START_MARKER, "", window.location.href)
                if (belowState != null) window.history.replaceState(belowState, "", window.location.href)

                traps.lower(true)
                eventually { (document.querySelector(".trapped") != null) shouldBe true }

                test(traps, router)

                traps.upper(false)
                traps.lower(false)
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

    "Path: after a replaceUri while the trap is up, an anchor click does not invoke the trap" {
        withTrap(FragmentTrapStrategy.Path) { traps, router ->
            router.replaceUri("/list?f=2")
            router.awaitUri("/list?f=2")

            clickAnchor()
            eventually { window.location.hash shouldBe "#section" }
            delay(100)

            traps.lowerCalls.count shouldBe 0
        }
    }

    "Path: Back onto an entry with a trap marker of an earlier page load invokes the trap" {
        withTrap(FragmentTrapStrategy.Path, startAt = "/list?f=0", belowState = "--navigation-trap-999--") { traps, _ ->
            window.history.back()
            eventually { traps.lowerCalls.count shouldBe 1 }
            delay(100)
            traps.lowerCalls.count shouldBe 1
        }
    }

    "Path: Back onto an entry with a trap marker of another page load invokes the trap" {
        withTrap(
            FragmentTrapStrategy.Path,
            startAt = "/list?f=0",
            belowState = "--navigation-trap-otherload-999--",
        ) { traps, _ ->
            window.history.back()
            eventually { traps.lowerCalls.count shouldBe 1 }
            delay(100)
            traps.lowerCalls.count shouldBe 1
        }
    }

    "Path: Back from the upper trap's entry invokes the upper trap and not the lower one" {
        withTrap(FragmentTrapStrategy.Path) { traps, _ ->
            traps.upper(true)
            eventually { (document.querySelector(".trapped-upper") != null) shouldBe true }

            window.history.back()
            eventually { traps.upperCalls.count shouldBe 1 }
            delay(100)
            traps.upperCalls.count shouldBe 1
            traps.lowerCalls.count shouldBe 0

            traps.upper(false)
            eventually { (document.querySelector(".trapped-upper") == null) shouldBe true }
            delay(100)
        }
    }

    "Path: deactivate and activate in one tick leaves the new entry alone" {
        withTrap(FragmentTrapStrategy.Path) { traps, _ ->
            val trap = traps.lowerCalls.trap!!

            // The queued back of the deactivation runs on a later tick, after the activation
            trap.deactivate()
            trap.activate()
            val state = window.history.state
            val href = window.location.href
            delay(100)

            traps.lowerCalls.count shouldBe 0
            window.history.state shouldBe state
            window.location.href shouldBe href
        }
    }

    "Path: Back onto the marker of a closed later trap reaches a layout trap" {
        val originalHref = window.location.href
        val traps = Traps()

        try {
            TestBed.preact(
                appSetup = {
                    routing {
                        usePathStrategy()
                        mount(Static("/list")) { div(classes = "list-page") { } }
                        mount(Static("/other")) { ModalPage(traps) }
                        mount(Static("/third")) { div(classes = "third-page") { } }
                    }
                },
                view = { TrapLayout(traps) },
            ) {
                router.navToUri("/list?f=1")
                router.awaitUri("/list?f=1")
                window.history.replaceState(START_MARKER, "", window.location.href)

                // The layout's trap, then a page change under it
                traps.lower(true)
                eventually { (document.querySelector(".trapped") != null) shouldBe true }
                router.navToUri("/other")
                router.awaitUri("/other")

                // A modal on that page, left by a pushed navigation: its marker stays in the history, the trap is gone
                traps.upper(true)
                eventually { (document.querySelector(".trapped-upper") != null) shouldBe true }
                router.navToUri("/third")
                router.awaitUri("/third")
                traps.upper(false)
                eventually { (document.querySelector(".trapped-upper") == null) shouldBe true }
                delay(100)

                window.history.back()
                eventually { traps.lowerCalls.count shouldBe 1 }
                traps.upperCalls.count shouldBe 0

                traps.lower(false)
                eventually { (document.querySelector(".trapped") == null) shouldBe true }
                delay(100)

                backTo(START_MARKER)
            }
        } finally {
            window.history.replaceState(null, "", originalHref.substringBefore('#'))
        }
    }

    "Path: history.go(-2) to an earlier address of the same page invokes the trap" {
        withTrap(FragmentTrapStrategy.Path, startAt = "/list?f=0") { traps, _ ->
            window.history.go(-2)
            eventually { traps.lowerCalls.count shouldBe 1 }
        }
    }

    "Hash: a route link with the trap up invokes the trap" {
        withTrap(FragmentTrapStrategy.Hash) { traps, _ ->
            (document.querySelector(".route-link") as HTMLElement).click()
            eventually { traps.lowerCalls.count shouldBe 1 }
        }
    }

    "Path: Back from an anchor inside an upper trap lands on its entry and runs neither trap" {
        withTrap(FragmentTrapStrategy.Path) { traps, _ ->
            traps.upper(true)
            eventually { (document.querySelector(".trapped-upper") != null) shouldBe true }

            clickAnchor()
            eventually { window.location.hash shouldBe "#section" }

            window.history.back()
            eventually { window.location.hash shouldBe "" }
            delay(100)

            traps.lowerCalls.count shouldBe 0
            traps.upperCalls.count shouldBe 0

            traps.upper(false)
            eventually { (document.querySelector(".trapped-upper") == null) shouldBe true }
            delay(100)
        }
    }

    "Path: an in-page anchor click with an active trap does not invoke the trap" {
        withTrap(FragmentTrapStrategy.Path) { traps, _ ->
            clickAnchor()
            eventually { window.location.hash shouldBe "#section" }
            // popstate is dispatched after the navigation
            delay(100)

            traps.lowerCalls.count shouldBe 0
        }
    }

    "Path: Back out of the trap still invokes it" {
        withTrap(FragmentTrapStrategy.Path) { traps, _ ->
            window.history.back()
            eventually { traps.lowerCalls.count shouldBe 1 }
        }
    }

    "Path: after an anchor, Back returns to the trap's entry, and the next Back invokes the trap" {
        withTrap(FragmentTrapStrategy.Path) { traps, _ ->
            clickAnchor()
            eventually { window.location.hash shouldBe "#section" }

            window.history.back()
            eventually { window.location.hash shouldBe "" }
            delay(100)
            traps.lowerCalls.count shouldBe 0

            window.history.back()
            eventually { traps.lowerCalls.count shouldBe 1 }
        }
    }

    "Hash: Back out of the trap still invokes it" {
        withTrap(FragmentTrapStrategy.Hash) { traps, _ ->
            window.history.back()
            eventually { traps.lowerCalls.count shouldBe 1 }
        }
    }
})
