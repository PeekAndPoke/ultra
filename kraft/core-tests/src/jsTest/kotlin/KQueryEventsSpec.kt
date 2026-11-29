package io.peekandpoke.kraft.coretests

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.peekandpoke.kraft.components.Component
import io.peekandpoke.kraft.components.Ctx
import io.peekandpoke.kraft.components.NoProps
import io.peekandpoke.kraft.components.PureComponent
import io.peekandpoke.kraft.components.comp
import io.peekandpoke.kraft.dnd.DndManager
import io.peekandpoke.kraft.dnd.DndManager.Companion.dnd
import io.peekandpoke.kraft.dnd.dropZone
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
import io.peekandpoke.ultra.html.key
import io.peekandpoke.ultra.html.onPointerDown
import io.peekandpoke.ultra.html.onPointerMove
import io.peekandpoke.ultra.html.onPointerUp
import io.peekandpoke.ultra.streams.StreamSource
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.html.Tag
import kotlinx.html.div
import kotlinx.html.input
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
        if (event is MouseEvent && e.detail != 0) append(" detail ${e.detail}")
        if (event is PointerEvent) append(" ${e.pointerType} #${e.pointerId}${if (e.isPrimary == true) " primary" else ""}")
        if (event is PointerEvent) append(" pressure ${e.pressure}")
        if (event is KeyboardEvent) append(" key ${e.key} code ${e.code}")
        if (event.bubbles) append(" bubbles")
        if (event.cancelable) append(" cancelable")
        if (event.composed) append(" composed")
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

/** What the drag fixtures below heard, in order. */
private class Log {
    val events = mutableListOf<String>()
}

@Suppress("TestFunctionName")
private fun Tag.LogZone(name: String, log: Log, style: String) = comp(LogZone.Props(name, log, style)) { LogZone(it) }

/** A drop zone that logs its drops, and the pointerups it hears on its own element. */
private class LogZone(ctx: Ctx<Props>) : Component<LogZone.Props>(ctx) {
    data class Props(val name: String, val log: Log, val style: String)

    init {
        dropZone<String> { onDrop { drag -> props.log.events.add("${props.name}:drop ${drag.payload}") } }
    }

    override fun VDom.render() {
        div(classes = props.name) {
            style = props.style
            onPointerUp { props.log.events.add("${props.name}:pointerup") }
        }
    }
}

@Suppress("TestFunctionName")
private fun Tag.DndSource(log: Log, withInput: Boolean = false) = comp(DndSource.Props(log, withInput)) { DndSource(it) }

/** A DndManager source at (0, 0) 40x40 (it captures the pointer), optionally with a text field over its centre. */
private class DndSource(ctx: Ctx<Props>) : Component<DndSource.Props>(ctx) {
    data class Props(val log: Log, val withInput: Boolean)

    override fun VDom.render() {
        div(classes = "source") {
            style = box(0, 0, 40, 40)
            onPointerDown { event -> dnd.startDrag(event = event, payload = "card") }
            onPointerUp { props.log.events.add("source:pointerup") }

            if (props.withInput) input(classes = "name") { style = box(10, 10, 20, 20) }
        }
    }
}

@Suppress("TestFunctionName")
private fun Tag.Slider(log: Log) = comp(Slider.Props(log)) { Slider(it) }

/** A slider at (0, 0) 40x40 that captures the pointer on its press, as sliders do. */
private class Slider(ctx: Ctx<Props>) : Component<Slider.Props>(ctx) {
    data class Props(val log: Log)

    override fun VDom.render() {
        div(classes = "slider") {
            style = box(0, 0, 40, 40)

            onPointerDown { event ->
                val element = event.currentTarget as Element

                try {
                    element.setPointerCapture(event.pointerId)
                    props.log.events.add("captured ${element.hasPointerCapture(event.pointerId)}")
                } catch (e: Throwable) {
                    props.log.events.add("capture failed")
                }
            }
            onPointerMove { props.log.events.add("move") }
            onPointerUp { props.log.events.add("up") }
        }
    }
}

@Suppress("TestFunctionName")
private fun Tag.KeyedBoard(generation: StreamSource<Int>) = comp(KeyedBoard.Props(generation)) { KeyedBoard(it) }

/** A source at (0, 0) and a target at (200, 100), both 40x40; the target is keyed by the generation: a new one each. */
private class KeyedBoard(ctx: Ctx<Props>) : Component<KeyedBoard.Props>(ctx) {
    data class Props(val generation: StreamSource<Int>)

    private val generation by subscribingTo(props.generation)

    override fun VDom.render() {
        div(classes = "source") { style = box(0, 0, 40, 40) }
        div(classes = "target") {
            key = "target-$generation"
            style = box(200, 100, 40, 40)
        }
    }
}

@Suppress("TestFunctionName")
private fun Tag.HidingList(log: Log) = comp(HidingList.Props(log)) { HidingList(it) }

/** Rows a, b, c, d of 100x40 from (0, 0), each a source and a zone; the dragged row is hidden while it is dragged. */
private class HidingList(ctx: Ctx<Props>) : Component<HidingList.Props>(ctx) {
    data class Props(val log: Log)

    private val dragging by subscribingTo(dnd.current)

    override fun VDom.render() {
        div {
            style = "position: fixed; left: 0; top: 0; width: 100px;"

            listOf("a", "b", "c", "d").forEach { name -> ListRow(name, hidden = dragging?.payload == name, log = props.log) }
        }
    }
}

@Suppress("TestFunctionName")
private fun Tag.ListRow(name: String, hidden: Boolean, log: Log) = comp(ListRow.Props(name, hidden, log)) { ListRow(it) }

private class ListRow(ctx: Ctx<Props>) : Component<ListRow.Props>(ctx) {
    data class Props(val name: String, val hidden: Boolean, val log: Log)

    init {
        dropZone<String> { onDrop { drag -> props.log.events.add("${drag.payload} onto ${props.name}") } }
    }

    override fun VDom.render() {
        div(classes = "row-${props.name}") {
            style = "height: 40px;" + if (props.hidden) " display: none;" else ""
            onPointerDown { event -> dnd.startDrag(event = event, payload = props.name) }
            +props.name
        }
    }
}

/** The pointer, mouse, keyboard and drag helpers of kraft:testing (ULTRA-00279). */
class KQueryEventsSpec : StringSpec({

    // Pointer events ///////////////////////////////////////////////////////////////////////////////////////////////

    "pointer helpers dispatch a PointerEvent at the centre: the mouse's pointer 1, primary; held on down only, button -1 on moves and hovers" {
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
                "pointerdown PointerEvent at 120,50 button 0 buttons 1 mouse #1 primary pressure 0.5 bubbles cancelable composed",
                "pointermove PointerEvent at 120,50 button -1 buttons 0 mouse #1 primary pressure 0 bubbles cancelable composed",
                "pointerup PointerEvent at 120,50 button 0 buttons 0 mouse #1 primary pressure 0 bubbles cancelable composed",
                "pointercancel PointerEvent at 120,50 button 0 buttons 0 mouse #1 primary pressure 0 bubbles composed",
                "pointerover PointerEvent at 120,50 button -1 buttons 0 mouse #1 primary pressure 0 bubbles cancelable composed",
                "pointerout PointerEvent at 120,50 button -1 buttons 0 mouse #1 primary pressure 0 bubbles cancelable composed",
                "pointerenter PointerEvent at 120,50 button -1 buttons 0 mouse #1 primary pressure 0",
                "pointerleave PointerEvent at 120,50 button -1 buttons 0 mouse #1 primary pressure 0",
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
                "pointerdown PointerEvent at 105,45 button 2 buttons 2 pen #7 pressure 0.5 bubbles cancelable composed",
                "pointermove PointerEvent at 110.5,50 button -1 buttons 3 touch #1 primary pressure 0.5 bubbles cancelable composed +ctrl",
                "pointerup PointerEvent at 120,44 button 1 buttons 0 mouse #1 primary pressure 0 bubbles cancelable composed +shift",
                "pointerdown PointerEvent at 120,50 button 1 buttons 4 mouse #1 primary pressure 0.5 bubbles cancelable composed +alt",
                "pointercancel PointerEvent at 120,50 button 0 buttons 0 mouse #2 primary pressure 0 bubbles composed +meta",
                "pointerover PointerEvent at 120,50 button -1 buttons 1 mouse #1 primary pressure 0.5 bubbles cancelable composed +ctrl +shift +alt +meta",
            )
        }
    }

    // Mouse events /////////////////////////////////////////////////////////////////////////////////////////////////

    "mouse helpers dispatch a MouseEvent at the centre, button 0, held on down only; detail 1 on click, down, up and 2 on dblclick" {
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
                "click MouseEvent at 120,50 button 0 buttons 0 detail 1 bubbles cancelable composed",
                "dblclick MouseEvent at 120,50 button 0 buttons 0 detail 2 bubbles cancelable composed",
                "mousedown MouseEvent at 120,50 button 0 buttons 1 detail 1 bubbles cancelable composed",
                "mouseup MouseEvent at 120,50 button 0 buttons 0 detail 1 bubbles cancelable composed",
                "mousemove MouseEvent at 120,50 button 0 buttons 0 bubbles cancelable composed",
                "mouseover MouseEvent at 120,50 button 0 buttons 0 bubbles cancelable composed",
                "mouseout MouseEvent at 120,50 button 0 buttons 0 bubbles cancelable composed",
                "mouseenter MouseEvent at 120,50 button 0 buttons 0",
                "mouseleave MouseEvent at 120,50 button 0 buttons 0",
                "contextmenu MouseEvent at 120,50 button 0 buttons 0 bubbles cancelable composed",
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
                "click MouseEvent at 101,41 button 0 buttons 0 detail 1 bubbles cancelable composed +ctrl",
                "mousedown MouseEvent at 120,50 button 2 buttons 2 detail 1 bubbles cancelable composed +shift",
                "mousemove MouseEvent at 120,59 button 0 buttons 3 bubbles cancelable composed +alt",
                "contextmenu MouseEvent at 120,50 button 2 buttons 0 bubbles cancelable composed +meta",
                "mouseup MouseEvent at 120,50 button 1 buttons 0 detail 1 bubbles cancelable composed +ctrl +shift +alt +meta",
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
                "keydown KeyboardEvent key a code KeyA bubbles cancelable composed",
                "keydown KeyboardEvent key s code  bubbles cancelable composed +ctrl",
                "keyup KeyboardEvent key S code  bubbles cancelable composed +shift",
                "keydown KeyboardEvent key x code  bubbles cancelable composed +alt",
                "keyup KeyboardEvent key z code  bubbles cancelable composed +meta",
                "keydown KeyboardEvent key @ code  bubbles cancelable composed +altgraph",
                "keydown KeyboardEvent key q code  bubbles composed +ctrl +shift +alt +meta",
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

            describe(down.event) shouldBe
                "pointerdown PointerEvent at 20,20 button 0 buttons 1 mouse #1 primary pressure 0.5 bubbles cancelable composed"
            down.targetClass shouldBe "source"

            // A few steps, the first past the 4 px threshold of DndManager, the last at the target's centre
            (moves.size >= 3) shouldBe true
            // The button is held while the pointer moves; a move changes no button (-1)
            moves.all { it.event.type == "pointermove" && it.event.asDynamic().buttons == 1 } shouldBe true
            moves.all { it.event.asDynamic().button == -1 } shouldBe true
            (hypot(moves.first().x - 20, moves.first().y - 20) > 4.0) shouldBe true
            (moves.last().x to moves.last().y) shouldBe (220.0 to 120.0)
            moves.last().targetClass shouldBe "target"

            describe(up.event) shouldBe
                "pointerup PointerEvent at 220,120 button 0 buttons 0 mouse #1 primary pressure 0 bubbles cancelable composed"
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
                "4 pen #4 primary pressure 0.5 bubbles cancelable composed +ctrl +alt",
                "0 pen #4 primary pressure 0 bubbles cancelable composed +ctrl +alt",
            )
            first.map { "${it.event.type} ${it.event.asDynamic().button}" }.toSet() shouldBe
                setOf("pointerdown 1", "pointermove -1", "pointerup 1")

            val second = recording(pointerTypes) {
                selectCss(".source").dragTo(selectCss(".target"), shiftKey = true, metaKey = true)
            }

            second.map { describe(it.event).substringAfter(" #1 primary").replace(Regex(" pressure [0-9.]+"), "") }.toSet() shouldBe
                setOf(" bubbles cancelable composed +shift +meta")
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

    // Pointer capture ////////////////////////////////////////////////////////////////////////////////////////////

    "dragTo: the release goes to the source that captured the pointer, not to the zone under it (DndManager)" {
        val log = Log()

        TestBed.preact(view = { DndSource(log); LogZone("zone", log, box(100, 0, 100, 100)) }) { root ->
            root.selectCss(".source").dragTo(root.selectCss(".zone"))
        }

        log.events shouldBe listOf("zone:drop card", "source:pointerup")
    }

    "dragTo: a slider that captures the pointer gets the moves and the release after the pointer left its box" {
        val log = Log()

        TestBed.preact(view = { Slider(log) }) { root ->
            val seen = recording(pointerTypes) {
                root.selectCss(".slider").dragTo(x = 300, y = 200)
            }

            seen.map { it.targetClass }.toSet() shouldBe setOf("slider")
            log.events.first() shouldBe "captured true"
            log.events.count { it == "move" } shouldBe seen.count { it.event.type == "pointermove" }
            log.events.last() shouldBe "up"
        }
    }

    "dragTo: a touch is captured by the pressed element without setPointerCapture; a release of the capture ends that" {
        withDragBoard {
            val seen = recording(pointerTypes) {
                selectCss(".source").dragTo(x = 300, y = 200, pointerType = "touch")
            }

            seen.map { it.targetClass }.toSet() shouldBe setOf("source")

            // The page lets the touch go on its press: the moves go to the element under the pointer again
            val release: (Event) -> Unit = { event ->
                try {
                    (event.currentTarget as Element).releasePointerCapture((event as PointerEvent).pointerId)
                } catch (_: Throwable) {
                }
            }
            selectCss(".source")[0].addEventListener("pointerdown", release)

            val released = recording(pointerTypes) {
                selectCss(".source").dragTo(selectCss(".target"), pointerType = "touch")
            }

            released.last().targetClass shouldBe "target"
            released.drop(1).all { it.event.target === it.under } shouldBe true
        }
    }

    "dragTo puts the browser's capture functions back, also when the drag fails" {
        val prototype = js("Element.prototype")
        val before = listOf(prototype.setPointerCapture, prototype.releasePointerCapture, prototype.hasPointerCapture)

        withDragBoard {
            selectCss(".source").dragTo(selectCss(".target"))

            // The press moves the target out of the viewport: measured again after the start, it fails the drag midway
            selectCss(".source")[0].addEventListener("pointerdown", { (document.querySelector(".target") as HTMLElement).style.left = "-100px" })
            shouldThrow<IllegalStateException> { selectCss(".source").dragTo(selectCss(".target")) }.message shouldContain "the end"
        }

        val after = listOf(prototype.setPointerCapture, prototype.releasePointerCapture, prototype.hasPointerCapture)
        after.indices.all { after[it] === before[it] } shouldBe true
    }

    "overlapping drags of two pointers each keep their own capture, and put the capture functions back whichever ends first" {
        val prototype = js("Element.prototype")
        val before = listOf(prototype.setPointerCapture, prototype.releasePointerCapture, prototype.hasPointerCapture)

        withDragBoard {
            // The second drag's pen is captured on each of its moves, and asks for it: also after the first drag ended
            val target = selectCss(".target")[0]
            val held = mutableListOf<Boolean>()
            target.addEventListener("pointermove", { event ->
                val id = (event as PointerEvent).pointerId

                try {
                    target.setPointerCapture(id)
                } catch (_: Throwable) {
                }

                held.add(target.hasPointerCapture(id))
            })

            val seen = recording(pointerTypes) {
                // The first drag starts first and, with fewer steps, ends first
                coroutineScope {
                    launch { selectCss(".source").dragTo(x = 300, y = 200, pointerType = "touch", pointerId = 1, steps = 1) }
                    launch { selectCss(".target").dragTo(x = 300, y = 250, pointerType = "pen", pointerId = 2, steps = 8) }
                }
            }

            seen.filter { it.event.asDynamic().pointerId == 1 }.map { it.targetClass }.toSet() shouldBe setOf("source")
            seen.filter { it.event.asDynamic().pointerId == 2 }.map { it.targetClass }.toSet() shouldBe setOf("target")
            held shouldBe List(9) { true }
        }

        val after = listOf(prototype.setPointerCapture, prototype.releasePointerCapture, prototype.hasPointerCapture)
        after.indices.all { after[it] === before[it] } shouldBe true
    }

    "a capturing element taken out of the document loses the capture for good, also when it is put back" {
        withDragBoard {
            val source = selectCss(".source")[0]
            var moved = false

            source.addEventListener("pointerdown", { event -> source.setPointerCapture((event as PointerEvent).pointerId) })
            source.addEventListener("pointermove", {
                // Moved within the page (appendChild removes it first): in a browser that ends the capture
                if (!moved) {
                    moved = true
                    source.parentNode!!.appendChild(source)
                }
            })

            val seen = recording(pointerTypes) {
                selectCss(".source").dragTo(x = 300, y = 200)
            }

            seen[1].targetClass shouldBe "source"
            seen.drop(2).none { it.targetClass == "source" } shouldBe true
            seen.drop(2).all { it.event.target === it.under } shouldBe true
        }
    }

    "a drag whose end leaves the viewport midway is cancelled with a pointercancel: no drag stays behind" {
        val log = Log()

        TestBed.preact(view = { DndSource(log); LogZone("zone", log, box(100, 0, 100, 100)) }) { root ->
            root.selectCss(".source")[0].addEventListener("pointerdown", {
                (document.querySelector(".zone") as HTMLElement).style.left = "-200px"
            })

            val seen = recording(pointerTypes) {
                shouldThrow<IllegalStateException> { root.selectCss(".source").dragTo(root.selectCss(".zone")) }
                    .message shouldContain "the end"
            }

            // To the source, which DndManager made capture the pointer
            describe(seen.last().event).replace(Regex(" at [0-9.,]+"), "") shouldBe
                "pointercancel PointerEvent button 0 buttons 0 mouse #1 primary pressure 0 bubbles composed"
            seen.last().targetClass shouldBe "source"
            (app.appAttributes[DndManager.key]!!.current() == null) shouldBe true
        }
    }

    "dragTo fails before any event on a target or source no longer in the document or not rendered" {
        val generation = StreamSource(0)

        TestBed.preact(view = { KeyedBoard(generation) }) { root ->
            val stale = root.selectCss(".target")
            generation(1)
            eventually { (root.selectCss(".target")[0] !== stale[0]) shouldBe true }

            val seen = recording(pointerTypes) {
                shouldThrow<IllegalStateException> { root.selectCss(".source").dragTo(stale) }
                    .message shouldContain "the target is no longer in the document or not rendered"

                (root.selectCss(".source")[0] as HTMLElement).style.display = "none"
                shouldThrow<IllegalStateException> { root.selectCss(".source").dragTo(x = 100, y = 100) }
                    .message shouldContain "the source is no longer in the document or not rendered"
            }

            seen shouldBe emptyList()
        }
    }

    // Press, target and viewport //////////////////////////////////////////////////////////////////////////////////

    "dragTo presses the element under the pointer: a text field at the source's centre does not start a drag" {
        val log = Log()

        TestBed.preact(view = { DndSource(log, withInput = true); LogZone("zone", log, box(100, 0, 100, 100)) }) { root ->
            val seen = recording(listOf("pointerdown")) {
                root.selectCss(".source").dragTo(root.selectCss(".zone"))
            }

            seen.single().targetClass shouldBe "name"
        }

        log.events.none { it.endsWith(":drop card") } shouldBe true
    }

    "dragTo(target) measures the target again once the drag started: a list that hides the dragged row drops on the intended row" {
        val log = Log()

        TestBed.preact(view = { HidingList(log) }) { root ->
            root.selectCss(".row-a").dragTo(root.selectCss(".row-c"))
        }

        log.events shouldBe listOf("a onto c")
    }

    "dragTo to a point outside the viewport fails naming the point, before any event" {
        withDragBoard {
            val seen = recording(pointerTypes) {
                val error = shouldThrow<IllegalStateException> { selectCss(".source").dragTo(x = -10, y = 5) }
                error.message shouldContain "(-10, 5)"
            }

            seen shouldBe emptyList()
        }
    }
})
