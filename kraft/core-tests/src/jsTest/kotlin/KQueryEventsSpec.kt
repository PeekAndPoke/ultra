package io.peekandpoke.kraft.coretests

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.peekandpoke.kraft.components.NoProps
import io.peekandpoke.kraft.components.PureComponent
import io.peekandpoke.kraft.components.comp
import io.peekandpoke.kraft.testing.KQuery
import io.peekandpoke.kraft.testing.TestBed
import io.peekandpoke.kraft.testing.click
import io.peekandpoke.kraft.testing.contextMenu
import io.peekandpoke.kraft.testing.dblClick
import io.peekandpoke.kraft.testing.dispatchKeyboard
import io.peekandpoke.kraft.testing.dragTo
import io.peekandpoke.kraft.testing.eventually
import io.peekandpoke.kraft.testing.keyDown
import io.peekandpoke.kraft.testing.keyUp
import io.peekandpoke.kraft.testing.mouseDown
import io.peekandpoke.kraft.testing.mouseEnter
import io.peekandpoke.kraft.testing.mouseLeave
import io.peekandpoke.kraft.testing.mouseMove
import io.peekandpoke.kraft.testing.mouseOut
import io.peekandpoke.kraft.testing.mouseOver
import io.peekandpoke.kraft.testing.mouseUp
import io.peekandpoke.kraft.testing.pointerCancel
import io.peekandpoke.kraft.testing.pointerDown
import io.peekandpoke.kraft.testing.pointerEnter
import io.peekandpoke.kraft.testing.pointerLeave
import io.peekandpoke.kraft.testing.pointerMove
import io.peekandpoke.kraft.testing.pointerOut
import io.peekandpoke.kraft.testing.pointerOver
import io.peekandpoke.kraft.testing.pointerUp
import io.peekandpoke.kraft.testing.selectCss
import io.peekandpoke.kraft.vdom.VDom
import io.peekandpoke.ultra.html.onPointerDown
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.html.Tag
import kotlinx.html.div
import kotlinx.html.style
import org.w3c.dom.Element
import org.w3c.dom.HTMLAnchorElement
import org.w3c.dom.HTMLButtonElement
import org.w3c.dom.HTMLElement
import org.w3c.dom.HTMLFormElement
import org.w3c.dom.HTMLInputElement
import org.w3c.dom.events.Event
import org.w3c.dom.events.KeyboardEvent
import org.w3c.dom.events.MouseEvent
import org.w3c.dom.pointerevents.PointerEvent
import kotlin.math.hypot

// ////////////////////////////////////////////////////////////////////////////////////////////////////////////////////
// Fixture: a target at (100, 40) 40x20, its centre at (120, 50); for drags a source at (0, 0) 40x40 (centre (20, 20))
// and a target at (200, 100) 40x40 (centre (220, 120)).
// ////////////////////////////////////////////////////////////////////////////////////////////////////////////////////

private fun box(left: Int, top: Int, width: Int, height: Int): String =
    "position: fixed; left: ${left}px; top: ${top}px; width: ${width}px; height: ${height}px;"

private val pointerTypes = listOf(
    "pointerdown", "pointermove", "pointerup", "pointercancel", "pointerover", "pointerout", "pointerenter", "pointerleave",
)

private val mouseTypes = listOf(
    "click", "dblclick", "mousedown", "mouseup", "mousemove", "mouseover", "mouseout", "mouseenter", "mouseleave", "contextmenu",
)

/** One line per event: its type, class, coordinates, buttons, pointer, flags and modifiers. */
private fun describe(event: Event): String {
    val e = event.asDynamic()

    val kind = when (event) {
        is PointerEvent -> "PointerEvent"
        is MouseEvent -> "MouseEvent"
        is KeyboardEvent -> "KeyboardEvent"
        else -> "Event"
    }

    return buildString {
        append("${event.type} $kind")
        if (event is MouseEvent) append(" at ${e.clientX},${e.clientY} button ${e.button} buttons ${e.buttons}")
        if (event is PointerEvent) append(" ${e.pointerType} #${e.pointerId}${if (e.isPrimary == true) " primary" else ""}")
        if (event is KeyboardEvent) append(" key ${e.key} code ${e.code}")
        if (event.bubbles) append(" bubbles")
        if (event.cancelable) append(" cancelable")
        if (e.ctrlKey == true) append(" +ctrl")
        if (e.shiftKey == true) append(" +shift")
        if (e.altKey == true) append(" +alt")
        if (e.metaKey == true) append(" +meta")
        if (event is KeyboardEvent && event.getModifierState("AltGraph")) append(" +altgraph")
    }
}

/** An event as the window's capture phase saw it, with the element under the pointer at that moment. */
private class Seen(val event: Event, val under: Element?) {
    val x: Double get() = event.asDynamic().clientX.unsafeCast<Double>()
    val y: Double get() = event.asDynamic().clientY.unsafeCast<Double>()
    val targetClass: String get() = (event.target as? Element)?.getAttribute("class") ?: (event.target as? Element)?.tagName ?: "?"
}

/** Records the events of [types] the window hears in the capture phase while [block] runs. */
private suspend fun recording(types: List<String>, block: suspend () -> Unit): List<Seen> {
    val seen = mutableListOf<Seen>()
    val listener: (Event) -> Unit = { event ->
        val at = event.asDynamic()
        val under = (at.clientX as? Number)?.let { x -> document.elementFromPoint(x.toDouble(), (at.clientY as Number).toDouble()) }
        seen.add(Seen(event, under))
    }

    types.forEach { window.addEventListener(it, listener, true) }

    try {
        block()
    } finally {
        types.forEach { window.removeEventListener(it, listener, true) }
    }

    return seen
}

private suspend fun withTarget(test: suspend (target: KQuery<Element>) -> Unit) {
    TestBed.preact(view = { div(classes = "target") { style = box(100, 40, 40, 20) } }) { root ->
        test(root.selectCss(".target"))
    }
}

private suspend fun withDragBoard(test: suspend KQuery<Element>.() -> Unit) {
    TestBed.preact(
        view = {
            div(classes = "source") { style = box(0, 0, 40, 40) }
            div(classes = "target") { style = box(200, 100, 40, 40) }
        },
    ) { root ->
        root.test()
    }
}

@Suppress("TestFunctionName")
private fun Tag.Arming() = comp { Arming(it) }

/** A source at (0, 0) 40x40 whose press renders an overlay over the page: what lies under the pointer changes. */
private class Arming(ctx: NoProps) : PureComponent(ctx) {
    private var armed by value(false)

    override fun VDom.render() {
        div(classes = "source") {
            style = box(0, 0, 40, 40)
            onPointerDown { armed = true }
        }

        if (armed) div(classes = "overlay") { style = box(0, 0, 400, 300) + " z-index: 10;" }
    }
}

/** Plain DOM, no app: a router of a TestBed app would take the link's click. */
private suspend fun <T : HTMLElement> mount(element: T, block: suspend (T) -> Unit) {
    document.body!!.appendChild(element)

    try {
        block(element)
    } finally {
        element.remove()
    }
}

/** The pointer, mouse, keyboard and drag helpers of kraft:testing (ULTRA-00279). */
class KQueryEventsSpec : StringSpec({

    // Pointer events ///////////////////////////////////////////////////////////////////////////////////////////////

    "pointer helpers dispatch a PointerEvent at the centre: the mouse's pointer 1, primary, button 0, held from down to up" {
        withTarget { target ->
            val seen = recording(pointerTypes) {
                target.pointerDown()
                target.pointerMove()
                target.pointerUp()
                target.pointerCancel()
                target.pointerOver()
                target.pointerOut()
                target.pointerEnter()
                target.pointerLeave()
            }

            seen.map { describe(it.event) } shouldBe listOf(
                "pointerdown PointerEvent at 120,50 button 0 buttons 1 mouse #1 primary bubbles cancelable",
                "pointermove PointerEvent at 120,50 button 0 buttons 1 mouse #1 primary bubbles cancelable",
                "pointerup PointerEvent at 120,50 button 0 buttons 0 mouse #1 primary bubbles cancelable",
                "pointercancel PointerEvent at 120,50 button 0 buttons 0 mouse #1 primary bubbles",
                "pointerover PointerEvent at 120,50 button 0 buttons 0 mouse #1 primary bubbles cancelable",
                "pointerout PointerEvent at 120,50 button 0 buttons 0 mouse #1 primary bubbles cancelable",
                "pointerenter PointerEvent at 120,50 button 0 buttons 0 mouse #1 primary",
                "pointerleave PointerEvent at 120,50 button 0 buttons 0 mouse #1 primary",
            )
        }
    }

    "pointer helpers take coordinates, the pointer, the button, buttons and each modifier" {
        withTarget { target ->
            val seen = recording(pointerTypes) {
                target.pointerDown(x = 105, y = 45, pointerType = "pen", pointerId = 7, isPrimary = false, button = 2)
                target.pointerMove(x = 110.5, pointerType = "touch", buttons = 3, ctrlKey = true)
                target.pointerUp(y = 44, button = 1, shiftKey = true)
                target.pointerDown(button = 1, altKey = true)
                target.pointerCancel(pointerId = 2, metaKey = true)
                target.pointerOver(buttons = 1, ctrlKey = true, shiftKey = true, altKey = true, metaKey = true)
            }

            seen.map { describe(it.event) } shouldBe listOf(
                "pointerdown PointerEvent at 105,45 button 2 buttons 2 pen #7 bubbles cancelable",
                "pointermove PointerEvent at 110.5,50 button 0 buttons 3 touch #1 primary bubbles cancelable +ctrl",
                "pointerup PointerEvent at 120,44 button 1 buttons 0 mouse #1 primary bubbles cancelable +shift",
                "pointerdown PointerEvent at 120,50 button 1 buttons 4 mouse #1 primary bubbles cancelable +alt",
                "pointercancel PointerEvent at 120,50 button 0 buttons 0 mouse #2 primary bubbles +meta",
                "pointerover PointerEvent at 120,50 button 0 buttons 1 mouse #1 primary bubbles cancelable +ctrl +shift +alt +meta",
            )
        }
    }

    // Mouse events /////////////////////////////////////////////////////////////////////////////////////////////////

    "mouse helpers dispatch a MouseEvent at the centre, button 0, held on down and move" {
        withTarget { target ->
            val seen = recording(mouseTypes) {
                target.click(button = 0)
                target.dblClick()
                target.mouseDown()
                target.mouseUp()
                target.mouseMove()
                target.mouseOver()
                target.mouseOut()
                target.mouseEnter()
                target.mouseLeave()
                target.contextMenu()
            }

            seen.map { describe(it.event) } shouldBe listOf(
                "click MouseEvent at 120,50 button 0 buttons 0 bubbles cancelable",
                "dblclick MouseEvent at 120,50 button 0 buttons 0 bubbles cancelable",
                "mousedown MouseEvent at 120,50 button 0 buttons 1 bubbles cancelable",
                "mouseup MouseEvent at 120,50 button 0 buttons 0 bubbles cancelable",
                "mousemove MouseEvent at 120,50 button 0 buttons 1 bubbles cancelable",
                "mouseover MouseEvent at 120,50 button 0 buttons 0 bubbles cancelable",
                "mouseout MouseEvent at 120,50 button 0 buttons 0 bubbles cancelable",
                "mouseenter MouseEvent at 120,50 button 0 buttons 0",
                "mouseleave MouseEvent at 120,50 button 0 buttons 0",
                "contextmenu MouseEvent at 120,50 button 0 buttons 0 bubbles cancelable",
            )
        }
    }

    "mouse helpers take coordinates, the button, buttons and each modifier" {
        withTarget { target ->
            val seen = recording(mouseTypes) {
                target.click(x = 101, y = 41, ctrlKey = true)
                target.mouseDown(button = 2, shiftKey = true)
                target.mouseMove(y = 59, buttons = 3, altKey = true)
                target.contextMenu(button = 2, metaKey = true)
                target.mouseUp(button = 1, ctrlKey = true, shiftKey = true, altKey = true, metaKey = true)
            }

            seen.map { describe(it.event) } shouldBe listOf(
                "click MouseEvent at 101,41 button 0 buttons 0 bubbles cancelable +ctrl",
                "mousedown MouseEvent at 120,50 button 2 buttons 2 bubbles cancelable +shift",
                "mousemove MouseEvent at 120,59 button 0 buttons 3 bubbles cancelable +alt",
                "contextmenu MouseEvent at 120,50 button 2 buttons 0 bubbles cancelable +meta",
                "mouseup MouseEvent at 120,50 button 1 buttons 0 bubbles cancelable +ctrl +shift +alt +meta",
            )
        }
    }

    // Click ////////////////////////////////////////////////////////////////////////////////////////////////////////

    "click() without arguments goes through HTMLElement.click(); click with options dispatches a MouseEvent instead" {
        val button = document.createElement("button") as HTMLButtonElement
        var calls = 0
        button.asDynamic().click = { calls++ }

        mount(button) {
            val seen = recording(listOf("click")) {
                KQuery(listOf(it)).click()
                calls shouldBe 1

                KQuery(listOf(it)).click(shiftKey = true)
                calls shouldBe 1
            }

            seen.map { s -> describe(s.event).substringBefore(" at ") } shouldBe listOf("click MouseEvent")
        }
    }

    "click() without arguments activates: a checkbox toggles, a link is followed, a submit button submits" {
        val checkbox = (document.createElement("input") as HTMLInputElement).apply { type = "checkbox" }

        mount(checkbox) {
            KQuery(listOf(it)).click()
            it.checked shouldBe true
            KQuery(listOf(it)).click()
            it.checked shouldBe false
        }

        val link = (document.createElement("a") as HTMLAnchorElement).apply { href = "#ultra-00279-link"; textContent = "go" }
        val before = window.location.href

        try {
            mount(link) {
                KQuery(listOf(it)).click()
            }

            eventually { window.location.hash shouldBe "#ultra-00279-link" }
        } finally {
            window.history.replaceState(null, "", before)
        }

        val form = document.createElement("form") as HTMLFormElement
        val submit = (document.createElement("button") as HTMLButtonElement).apply { type = "submit" }
        form.appendChild(submit)
        var submits = 0
        form.addEventListener("submit", { event -> event.preventDefault(); submits++ })

        mount(form) {
            KQuery(listOf(submit)).click()
            submits shouldBe 1
        }
    }

    "click with options activates as well: a checkbox toggles, a submit button submits" {
        val checkbox = (document.createElement("input") as HTMLInputElement).apply { type = "checkbox" }

        mount(checkbox) {
            KQuery(listOf(it)).click(shiftKey = true)
            it.checked shouldBe true
        }

        val form = document.createElement("form") as HTMLFormElement
        val submit = (document.createElement("button") as HTMLButtonElement).apply { type = "submit" }
        form.appendChild(submit)
        var submits = 0
        form.addEventListener("submit", { event -> event.preventDefault(); submits++ })

        mount(form) {
            KQuery(listOf(submit)).click(ctrlKey = true)
            submits shouldBe 1
        }
    }

    // Keyboard events //////////////////////////////////////////////////////////////////////////////////////////////

    "keyboard helpers take the key, the code and each modifier" {
        withTarget { target ->
            val seen = recording(listOf("keydown", "keyup")) {
                target.keyDown(key = "a", code = "KeyA")
                target.keyDown(key = "s", ctrlKey = true)
                target.keyUp(key = "S", shiftKey = true)
                target.keyDown(key = "x", altKey = true)
                target.keyUp(key = "z", metaKey = true)
                target.keyDown(key = "@", altGraphKey = true)
                target.dispatchKeyboard("keydown", key = "q", ctrlKey = true, shiftKey = true, altKey = true, metaKey = true)
            }

            seen.map { describe(it.event) } shouldBe listOf(
                "keydown KeyboardEvent key a code KeyA bubbles cancelable",
                "keydown KeyboardEvent key s code  bubbles cancelable +ctrl",
                "keyup KeyboardEvent key S code  bubbles cancelable +shift",
                "keydown KeyboardEvent key x code  bubbles cancelable +alt",
                "keyup KeyboardEvent key z code  bubbles cancelable +meta",
                "keydown KeyboardEvent key @ code  bubbles cancelable +altgraph",
                "keydown KeyboardEvent key q code  bubbles +ctrl +shift +alt +meta",
            )

            // A chord handler may ask the event itself
            val chord = seen[1].event as KeyboardEvent
            chord.getModifierState("Control") shouldBe true
            chord.getModifierState("Shift") shouldBe false
        }
    }

    // Pointer drag /////////////////////////////////////////////////////////////////////////////////////////////////

    "dragTo: down at the source's centre, moves past the threshold to the target's centre, up there; each on the element under the pointer" {
        withDragBoard {
            val seen = recording(pointerTypes) {
                selectCss(".source").dragTo(selectCss(".target"))
            }

            val down = seen.first()
            val moves = seen.drop(1).dropLast(1)
            val up = seen.last()

            describe(down.event) shouldBe "pointerdown PointerEvent at 20,20 button 0 buttons 1 mouse #1 primary bubbles cancelable"
            down.targetClass shouldBe "source"

            // A few steps, the first past the 4 px threshold of DndManager, the last at the target's centre
            (moves.size >= 3) shouldBe true
            moves.all { it.event.type == "pointermove" && it.event.asDynamic().buttons == 1 } shouldBe true
            (hypot(moves.first().x - 20, moves.first().y - 20) > 4.0) shouldBe true
            (moves.last().x to moves.last().y) shouldBe (220.0 to 120.0)
            moves.last().targetClass shouldBe "target"

            describe(up.event) shouldBe "pointerup PointerEvent at 220,120 button 0 buttons 0 mouse #1 primary bubbles cancelable"
            up.targetClass shouldBe "target"

            // As a browser does: each move and the release go to the element under the pointer
            (moves + up).all { it.event.target === it.under } shouldBe true
        }
    }

    "dragTo(x, y) drags to a spot in client coordinates" {
        withDragBoard {
            val seen = recording(pointerTypes) {
                selectCss(".source").dragTo(x = 215, y = 105)
            }

            (seen.last().x to seen.last().y) shouldBe (215.0 to 105.0)
            seen.last().event.type shouldBe "pointerup"
            seen.last().targetClass shouldBe "target"
        }
    }

    "dragTo a spot within the threshold still moves past it first" {
        withDragBoard {
            val seen = recording(pointerTypes) {
                selectCss(".source").dragTo(x = 22, y = 21)
            }

            val moves = seen.filter { it.event.type == "pointermove" }
            moves.any { hypot(it.x - 20, it.y - 20) > 4.0 } shouldBe true
            (moves.last().x to moves.last().y) shouldBe (22.0 to 21.0)
            (seen.last().x to seen.last().y) shouldBe (22.0 to 21.0)
            seen.last().event.type shouldBe "pointerup"
        }
    }

    "dragTo passes the pointer, the button and each modifier to every event" {
        withDragBoard {
            val first = recording(pointerTypes) {
                selectCss(".source").dragTo(selectCss(".target"), pointerType = "pen", pointerId = 4, button = 1, ctrlKey = true, altKey = true)
            }

            first.map { describe(it.event).substringAfter(" buttons ") }.toSet() shouldBe setOf(
                "4 pen #4 primary bubbles cancelable +ctrl +alt",
                "0 pen #4 primary bubbles cancelable +ctrl +alt",
            )
            first.all { it.event.asDynamic().button == 1 } shouldBe true

            val second = recording(pointerTypes) {
                selectCss(".source").dragTo(selectCss(".target"), shiftKey = true, metaKey = true)
            }

            second.map { describe(it.event).substringAfter(" buttons ").drop(2) }.toSet() shouldBe
                setOf("mouse #1 primary bubbles cancelable +shift +meta")
        }
    }

    "dragTo waits for a re-render after each event: the moves go to what the press rendered" {
        TestBed.preact(view = { Arming() }) { root ->
            val seen = recording(pointerTypes) {
                root.selectCss(".source").dragTo(x = 220, y = 120)
            }

            seen.drop(1).map { it.targetClass }.toSet() shouldBe setOf("overlay")
        }
    }
})
