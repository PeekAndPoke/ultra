package io.peekandpoke.kraft.testing

import kotlinx.browser.document
import kotlinx.browser.window
import org.w3c.dom.Element
import org.w3c.dom.HTMLElement
import org.w3c.dom.MutationObserver
import org.w3c.dom.MutationObserverInit
import org.w3c.dom.MutationRecord
import org.w3c.dom.asList
import org.w3c.dom.events.Event
import org.w3c.dom.events.KeyboardEvent
import org.w3c.dom.events.MouseEvent
import org.w3c.dom.pointerevents.PointerEvent
import kotlin.math.hypot

// =====================================================================================================================
// Low-level dispatch helpers
// =====================================================================================================================

private fun eventInit(bubbles: Boolean = false, cancelable: Boolean = false): dynamic {
    val o = js("{}")
    o.bubbles = bubbles
    o.cancelable = cancelable
    return o
}

/** The `buttons` bit of a held [button]: 0 (primary) is 1, 1 (auxiliary) is 4, 2 (secondary) is 2. */
private fun held(button: Int): Int = when (button) {
    0 -> 1
    1 -> 4
    2 -> 2
    3, 4 -> 1 shl button
    else -> 0
}

/**
 * The init of a mouse or pointer event of [type] on [element]: at [x] / [y] in client coordinates, by default its
 * centre; composed when it bubbles, and the click count in `detail` as a browser sets it.
 */
private fun mouseInit(
    type: String,
    element: Element,
    bubbles: Boolean,
    cancelable: Boolean,
    x: Number?,
    y: Number?,
    button: Int,
    buttons: Int,
    ctrlKey: Boolean,
    shiftKey: Boolean,
    altKey: Boolean,
    metaKey: Boolean,
): dynamic {
    val box = element.getBoundingClientRect()
    val init: dynamic = eventInit(bubbles, cancelable)

    init.composed = bubbles
    init.view = window
    init.detail = when (type) {
        "click", "mousedown", "mouseup" -> 1
        "dblclick" -> 2
        else -> 0
    }
    init.clientX = x?.toDouble() ?: (box.left + box.width / 2)
    init.clientY = y?.toDouble() ?: (box.top + box.height / 2)
    init.button = button
    init.buttons = buttons
    init.ctrlKey = ctrlKey
    init.shiftKey = shiftKey
    init.altKey = altKey
    init.metaKey = metaKey

    return init
}

/** Dispatches a generic [Event] on all matched elements. */
fun <E : Element> KQuery<E>.dispatch(type: String, bubbles: Boolean = false, cancelable: Boolean = false): KQuery<E> =
    apply { forEach { it.dispatchEvent(Event(type, eventInit(bubbles, cancelable))) } }

/** Dispatches a [MouseEvent] on all matched elements, at [x] / [y] in client coordinates (default: each one's centre). */
fun <E : Element> KQuery<E>.dispatchMouse(
    type: String,
    bubbles: Boolean = false,
    cancelable: Boolean = false,
    x: Number? = null,
    y: Number? = null,
    button: Int = 0,
    buttons: Int = 0,
    ctrlKey: Boolean = false,
    shiftKey: Boolean = false,
    altKey: Boolean = false,
    metaKey: Boolean = false,
): KQuery<E> = apply {
    forEach {
        val init = mouseInit(type, it, bubbles, cancelable, x, y, button, buttons, ctrlKey, shiftKey, altKey, metaKey)
        it.dispatchEvent(MouseEvent(type, init))
    }
}

/** Dispatches a [PointerEvent] on all matched elements, at [x] / [y] in client coordinates (default: each one's centre). */
fun <E : Element> KQuery<E>.dispatchPointer(
    type: String,
    bubbles: Boolean = false,
    cancelable: Boolean = false,
    x: Number? = null,
    y: Number? = null,
    pointerType: String = "mouse",
    pointerId: Int = 1,
    isPrimary: Boolean = true,
    button: Int = 0,
    buttons: Int = 0,
    ctrlKey: Boolean = false,
    shiftKey: Boolean = false,
    altKey: Boolean = false,
    metaKey: Boolean = false,
): KQuery<E> = apply {
    forEach {
        val init = mouseInit(type, it, bubbles, cancelable, x, y, button, buttons, ctrlKey, shiftKey, altKey, metaKey)
        init.pointerType = pointerType
        init.pointerId = pointerId
        init.isPrimary = isPrimary
        // What a pointer without pressure sensing reports: half while a button is held
        init.pressure = if (buttons != 0) 0.5 else 0.0
        it.dispatchEvent(PointerEvent(type, init))
    }
}

/** Dispatches a [KeyboardEvent] on all matched elements; [altGraphKey] is read with `getModifierState("AltGraph")`. */
fun <E : Element> KQuery<E>.dispatchKeyboard(
    type: String,
    key: String = "",
    code: String = "",
    bubbles: Boolean = true,
    cancelable: Boolean = false,
    ctrlKey: Boolean = false,
    shiftKey: Boolean = false,
    altKey: Boolean = false,
    metaKey: Boolean = false,
    altGraphKey: Boolean = false,
): KQuery<E> = apply {
    val init: dynamic = eventInit(bubbles, cancelable)
    init.composed = bubbles
    init.view = window
    init.key = key
    init.code = code
    init.ctrlKey = ctrlKey
    init.shiftKey = shiftKey
    init.altKey = altKey
    init.metaKey = metaKey
    init.modifierAltGraph = altGraphKey
    forEach { it.dispatchEvent(KeyboardEvent(type, init)) }
}

// =====================================================================================================================
// Click
// =====================================================================================================================

/** Simulates a click on all HTML elements in this query through [HTMLElement.click]. Returns this query for chaining. */
fun <E : Element> KQuery<E>.click(): KQuery<E> = apply {
    filterIsInstance<HTMLElement>()
        .forEach { it.click() }
}

/**
 * Dispatches a `click` [MouseEvent] on all matched elements, at [x] / [y] (default: each one's centre), with the given
 * button and modifiers. A checkbox, a link or a submit button acts on it as on [HTMLElement.click].
 */
fun <E : Element> KQuery<E>.click(
    x: Number? = null,
    y: Number? = null,
    button: Int = 0,
    buttons: Int = 0,
    ctrlKey: Boolean = false,
    shiftKey: Boolean = false,
    altKey: Boolean = false,
    metaKey: Boolean = false,
): KQuery<E> = dispatchMouse("click", true, true, x, y, button, buttons, ctrlKey, shiftKey, altKey, metaKey)

// =====================================================================================================================
// Mouse events
//
// At [x] / [y] in client coordinates (default: each element's centre); [buttons] holds [button] on mousedown only (a
// bare move is a hover: pass buttons for a held one), and is 0 otherwise.
// =====================================================================================================================

/** Dispatches a `dblclick` event on all matched elements. */
fun <E : Element> KQuery<E>.dblClick(
    x: Number? = null,
    y: Number? = null,
    button: Int = 0,
    buttons: Int = 0,
    ctrlKey: Boolean = false,
    shiftKey: Boolean = false,
    altKey: Boolean = false,
    metaKey: Boolean = false,
): KQuery<E> = dispatchMouse("dblclick", true, true, x, y, button, buttons, ctrlKey, shiftKey, altKey, metaKey)

/** Dispatches a `mousedown` event on all matched elements. */
fun <E : Element> KQuery<E>.mouseDown(
    x: Number? = null,
    y: Number? = null,
    button: Int = 0,
    buttons: Int = held(button),
    ctrlKey: Boolean = false,
    shiftKey: Boolean = false,
    altKey: Boolean = false,
    metaKey: Boolean = false,
): KQuery<E> = dispatchMouse("mousedown", true, true, x, y, button, buttons, ctrlKey, shiftKey, altKey, metaKey)

/** Dispatches a `mouseup` event on all matched elements. */
fun <E : Element> KQuery<E>.mouseUp(
    x: Number? = null,
    y: Number? = null,
    button: Int = 0,
    buttons: Int = 0,
    ctrlKey: Boolean = false,
    shiftKey: Boolean = false,
    altKey: Boolean = false,
    metaKey: Boolean = false,
): KQuery<E> = dispatchMouse("mouseup", true, true, x, y, button, buttons, ctrlKey, shiftKey, altKey, metaKey)

/** Dispatches a `mouseenter` event on all matched elements. Does not bubble. */
fun <E : Element> KQuery<E>.mouseEnter(
    x: Number? = null,
    y: Number? = null,
    button: Int = 0,
    buttons: Int = 0,
    ctrlKey: Boolean = false,
    shiftKey: Boolean = false,
    altKey: Boolean = false,
    metaKey: Boolean = false,
): KQuery<E> = dispatchMouse("mouseenter", false, false, x, y, button, buttons, ctrlKey, shiftKey, altKey, metaKey)

/** Dispatches a `mouseleave` event on all matched elements. Does not bubble. */
fun <E : Element> KQuery<E>.mouseLeave(
    x: Number? = null,
    y: Number? = null,
    button: Int = 0,
    buttons: Int = 0,
    ctrlKey: Boolean = false,
    shiftKey: Boolean = false,
    altKey: Boolean = false,
    metaKey: Boolean = false,
): KQuery<E> = dispatchMouse("mouseleave", false, false, x, y, button, buttons, ctrlKey, shiftKey, altKey, metaKey)

/** Dispatches a `mousemove` event on all matched elements. */
fun <E : Element> KQuery<E>.mouseMove(
    x: Number? = null,
    y: Number? = null,
    button: Int = 0,
    buttons: Int = 0,
    ctrlKey: Boolean = false,
    shiftKey: Boolean = false,
    altKey: Boolean = false,
    metaKey: Boolean = false,
): KQuery<E> = dispatchMouse("mousemove", true, true, x, y, button, buttons, ctrlKey, shiftKey, altKey, metaKey)

/** Dispatches a `mouseover` event on all matched elements. Bubbles. */
fun <E : Element> KQuery<E>.mouseOver(
    x: Number? = null,
    y: Number? = null,
    button: Int = 0,
    buttons: Int = 0,
    ctrlKey: Boolean = false,
    shiftKey: Boolean = false,
    altKey: Boolean = false,
    metaKey: Boolean = false,
): KQuery<E> = dispatchMouse("mouseover", true, true, x, y, button, buttons, ctrlKey, shiftKey, altKey, metaKey)

/** Dispatches a `mouseout` event on all matched elements. Bubbles. */
fun <E : Element> KQuery<E>.mouseOut(
    x: Number? = null,
    y: Number? = null,
    button: Int = 0,
    buttons: Int = 0,
    ctrlKey: Boolean = false,
    shiftKey: Boolean = false,
    altKey: Boolean = false,
    metaKey: Boolean = false,
): KQuery<E> = dispatchMouse("mouseout", true, true, x, y, button, buttons, ctrlKey, shiftKey, altKey, metaKey)

/** Dispatches a `contextmenu` event on all matched elements. */
fun <E : Element> KQuery<E>.contextMenu(
    x: Number? = null,
    y: Number? = null,
    button: Int = 0,
    buttons: Int = 0,
    ctrlKey: Boolean = false,
    shiftKey: Boolean = false,
    altKey: Boolean = false,
    metaKey: Boolean = false,
): KQuery<E> = dispatchMouse("contextmenu", true, true, x, y, button, buttons, ctrlKey, shiftKey, altKey, metaKey)

/** Dispatches a `wheel` event on all matched elements. */
fun <E : Element> KQuery<E>.wheel(): KQuery<E> = dispatch("wheel", bubbles = true)

// =====================================================================================================================
// Keyboard events
// =====================================================================================================================

/** Dispatches a `keydown` event on all matched elements, with the given modifiers held. */
fun <E : Element> KQuery<E>.keyDown(
    key: String = "",
    code: String = "",
    ctrlKey: Boolean = false,
    shiftKey: Boolean = false,
    altKey: Boolean = false,
    metaKey: Boolean = false,
    altGraphKey: Boolean = false,
): KQuery<E> = dispatchKeyboard("keydown", key, code, true, true, ctrlKey, shiftKey, altKey, metaKey, altGraphKey)

/** Dispatches a `keyup` event on all matched elements, with the given modifiers held. */
fun <E : Element> KQuery<E>.keyUp(
    key: String = "",
    code: String = "",
    ctrlKey: Boolean = false,
    shiftKey: Boolean = false,
    altKey: Boolean = false,
    metaKey: Boolean = false,
    altGraphKey: Boolean = false,
): KQuery<E> = dispatchKeyboard("keyup", key, code, true, true, ctrlKey, shiftKey, altKey, metaKey, altGraphKey)

// =====================================================================================================================
// Focus events
// =====================================================================================================================

/** Calls [HTMLElement.focus] on all matched elements. */
fun <E : Element> KQuery<E>.focus(): KQuery<E> = apply {
    filterIsInstance<HTMLElement>().forEach { it.focus() }
}

/** Returns true when one of the matched elements has the focus (`document.activeElement`). */
fun <E : Element> KQuery<E>.hasFocus(): Boolean = any { it == document.activeElement }

/** Calls [HTMLElement.blur] on all matched elements. */
fun <E : Element> KQuery<E>.blur(): KQuery<E> = apply {
    filterIsInstance<HTMLElement>().forEach { it.blur() }
}

// =====================================================================================================================
// Form / Input events
// =====================================================================================================================

/** Dispatches an `input` event on all matched elements. */
fun <E : Element> KQuery<E>.input(): KQuery<E> = dispatch("input", bubbles = true)

/** Dispatches a `change` event on all matched elements. */
fun <E : Element> KQuery<E>.change(): KQuery<E> = dispatch("change", bubbles = true)

/** Dispatches a `select` event on all matched elements. */
fun <E : Element> KQuery<E>.select(): KQuery<E> = dispatch("select", bubbles = true)

/** Dispatches a `submit` event on all matched elements. */
fun <E : Element> KQuery<E>.submit(): KQuery<E> = dispatch("submit", bubbles = true, cancelable = true)

// =====================================================================================================================
// Drag events
// =====================================================================================================================

/** Dispatches a `dragstart` event on all matched elements. */
fun <E : Element> KQuery<E>.dragStart(): KQuery<E> = dispatch("dragstart", bubbles = true)

/** Dispatches a `drag` event on all matched elements. */
fun <E : Element> KQuery<E>.drag(): KQuery<E> = dispatch("drag", bubbles = true)

/** Dispatches a `dragend` event on all matched elements. */
fun <E : Element> KQuery<E>.dragEnd(): KQuery<E> = dispatch("dragend", bubbles = true)

/** Dispatches a `dragenter` event on all matched elements. */
fun <E : Element> KQuery<E>.dragEnter(): KQuery<E> = dispatch("dragenter", bubbles = true)

/** Dispatches a `dragover` event on all matched elements. */
fun <E : Element> KQuery<E>.dragOver(): KQuery<E> = dispatch("dragover", bubbles = true)

/** Dispatches a `dragleave` event on all matched elements. */
fun <E : Element> KQuery<E>.dragLeave(): KQuery<E> = dispatch("dragleave", bubbles = true)

/** Dispatches a `drop` event on all matched elements. */
fun <E : Element> KQuery<E>.drop(): KQuery<E> = dispatch("drop", bubbles = true)

// =====================================================================================================================
// Pointer events
//
// A real PointerEvent, at [x] / [y] in client coordinates (default: each element's centre), of the mouse with pointer
// id 1 by default; [buttons] holds [button] on pointerdown only (a bare move is a hover: pass buttons for a held one),
// and is 0 otherwise. Moves and enter / leave / over / out change no button: [button] is -1 there, as in a browser.
// No pointer capture here: each event goes to the matched elements (dragTo models capture).
// =====================================================================================================================

/** Dispatches a `pointerdown` event on all matched elements. */
fun <E : Element> KQuery<E>.pointerDown(
    x: Number? = null,
    y: Number? = null,
    pointerType: String = "mouse",
    pointerId: Int = 1,
    isPrimary: Boolean = true,
    button: Int = 0,
    buttons: Int = held(button),
    ctrlKey: Boolean = false,
    shiftKey: Boolean = false,
    altKey: Boolean = false,
    metaKey: Boolean = false,
): KQuery<E> = dispatchPointer(
    "pointerdown", true, true, x, y, pointerType, pointerId, isPrimary, button, buttons, ctrlKey, shiftKey, altKey, metaKey,
)

/** Dispatches a `pointerup` event on all matched elements. */
fun <E : Element> KQuery<E>.pointerUp(
    x: Number? = null,
    y: Number? = null,
    pointerType: String = "mouse",
    pointerId: Int = 1,
    isPrimary: Boolean = true,
    button: Int = 0,
    buttons: Int = 0,
    ctrlKey: Boolean = false,
    shiftKey: Boolean = false,
    altKey: Boolean = false,
    metaKey: Boolean = false,
): KQuery<E> = dispatchPointer(
    "pointerup", true, true, x, y, pointerType, pointerId, isPrimary, button, buttons, ctrlKey, shiftKey, altKey, metaKey,
)

/** Dispatches a `pointermove` event on all matched elements. */
fun <E : Element> KQuery<E>.pointerMove(
    x: Number? = null,
    y: Number? = null,
    pointerType: String = "mouse",
    pointerId: Int = 1,
    isPrimary: Boolean = true,
    button: Int = -1,
    buttons: Int = 0,
    ctrlKey: Boolean = false,
    shiftKey: Boolean = false,
    altKey: Boolean = false,
    metaKey: Boolean = false,
): KQuery<E> = dispatchPointer(
    "pointermove", true, true, x, y, pointerType, pointerId, isPrimary, button, buttons, ctrlKey, shiftKey, altKey, metaKey,
)

/** Dispatches a `pointerenter` event on all matched elements. Does not bubble. */
fun <E : Element> KQuery<E>.pointerEnter(
    x: Number? = null,
    y: Number? = null,
    pointerType: String = "mouse",
    pointerId: Int = 1,
    isPrimary: Boolean = true,
    button: Int = -1,
    buttons: Int = 0,
    ctrlKey: Boolean = false,
    shiftKey: Boolean = false,
    altKey: Boolean = false,
    metaKey: Boolean = false,
): KQuery<E> = dispatchPointer(
    "pointerenter", false, false, x, y, pointerType, pointerId, isPrimary, button, buttons, ctrlKey, shiftKey, altKey, metaKey,
)

/** Dispatches a `pointerleave` event on all matched elements. Does not bubble. */
fun <E : Element> KQuery<E>.pointerLeave(
    x: Number? = null,
    y: Number? = null,
    pointerType: String = "mouse",
    pointerId: Int = 1,
    isPrimary: Boolean = true,
    button: Int = -1,
    buttons: Int = 0,
    ctrlKey: Boolean = false,
    shiftKey: Boolean = false,
    altKey: Boolean = false,
    metaKey: Boolean = false,
): KQuery<E> = dispatchPointer(
    "pointerleave", false, false, x, y, pointerType, pointerId, isPrimary, button, buttons, ctrlKey, shiftKey, altKey, metaKey,
)

/** Dispatches a `pointerover` event on all matched elements. Bubbles. */
fun <E : Element> KQuery<E>.pointerOver(
    x: Number? = null,
    y: Number? = null,
    pointerType: String = "mouse",
    pointerId: Int = 1,
    isPrimary: Boolean = true,
    button: Int = -1,
    buttons: Int = 0,
    ctrlKey: Boolean = false,
    shiftKey: Boolean = false,
    altKey: Boolean = false,
    metaKey: Boolean = false,
): KQuery<E> = dispatchPointer(
    "pointerover", true, true, x, y, pointerType, pointerId, isPrimary, button, buttons, ctrlKey, shiftKey, altKey, metaKey,
)

/** Dispatches a `pointerout` event on all matched elements. Bubbles. */
fun <E : Element> KQuery<E>.pointerOut(
    x: Number? = null,
    y: Number? = null,
    pointerType: String = "mouse",
    pointerId: Int = 1,
    isPrimary: Boolean = true,
    button: Int = -1,
    buttons: Int = 0,
    ctrlKey: Boolean = false,
    shiftKey: Boolean = false,
    altKey: Boolean = false,
    metaKey: Boolean = false,
): KQuery<E> = dispatchPointer(
    "pointerout", true, true, x, y, pointerType, pointerId, isPrimary, button, buttons, ctrlKey, shiftKey, altKey, metaKey,
)

/** Dispatches a `pointercancel` event on all matched elements. */
fun <E : Element> KQuery<E>.pointerCancel(
    x: Number? = null,
    y: Number? = null,
    pointerType: String = "mouse",
    pointerId: Int = 1,
    isPrimary: Boolean = true,
    button: Int = 0,
    buttons: Int = 0,
    ctrlKey: Boolean = false,
    shiftKey: Boolean = false,
    altKey: Boolean = false,
    metaKey: Boolean = false,
): KQuery<E> = dispatchPointer(
    "pointercancel", true, false, x, y, pointerType, pointerId, isPrimary, button, buttons, ctrlKey, shiftKey, altKey, metaKey,
)

// =====================================================================================================================
// Pointer drag
// =====================================================================================================================

/** How far the first move of a [dragTo] goes: past the 4 px a `DndManager` drag needs before it starts. */
private const val DRAG_START_DISTANCE = 5.0

/**
 * Drags the first matched element onto the centre of [target]'s first element, measured again once the drag started
 * (the page may have moved it). See the other [dragTo] for the events.
 */
suspend fun <E : Element> KQuery<E>.dragTo(
    target: KQuery<Element>,
    steps: Int = 5,
    pointerType: String = "mouse",
    pointerId: Int = 1,
    button: Int = 0,
    ctrlKey: Boolean = false,
    shiftKey: Boolean = false,
    altKey: Boolean = false,
    metaKey: Boolean = false,
): KQuery<E> {
    val element = target.firstOrNull() ?: error("dragTo: the target matches no element")

    return pointerDrag({ element.centre("the target") }, steps, pointerType, pointerId, button, ctrlKey, shiftKey, altKey, metaKey)
}

/**
 * Drags the first matched element to [x] / [y] in client coordinates, as a browser reports it: a `pointerdown` at the
 * element's centre, on the element under the pointer there when it lies inside the source (a text field), else on the
 * source; a first move past the 4 px threshold of `DndManager`, then [steps] moves on to [x] / [y]; a `pointerup`
 * there. Each event waits for a re-render.
 *
 * Pointer capture is modelled: moves and the release go to the element that captured the pointer (`setPointerCapture`,
 * and for a touch the pressed element, as a browser does), else to the element under the pointer. Not modelled:
 * `gotpointercapture` / `lostpointercapture`, mouse compatibility events and the click after the release. A capturing
 * element taken out of the document (also moved within it) loses the capture, as in a browser.
 *
 * Fails before any event if the source or the end lies outside the viewport (scroll first), or if the source or the
 * target is no longer in the document or not rendered; if the end leaves the viewport once the drag has started, the
 * drag is cancelled with a `pointercancel` and fails.
 */
suspend fun <E : Element> KQuery<E>.dragTo(
    x: Number,
    y: Number,
    steps: Int = 5,
    pointerType: String = "mouse",
    pointerId: Int = 1,
    button: Int = 0,
    ctrlKey: Boolean = false,
    shiftKey: Boolean = false,
    altKey: Boolean = false,
    metaKey: Boolean = false,
): KQuery<E> = pointerDrag({ x.toDouble() to y.toDouble() }, steps, pointerType, pointerId, button, ctrlKey, shiftKey, altKey, metaKey)

/** The drag of both [dragTo]s; [end] is measured before the press and again after the first move. */
private suspend fun <E : Element> KQuery<E>.pointerDrag(
    end: () -> Pair<Double, Double>,
    steps: Int,
    pointerType: String,
    pointerId: Int,
    button: Int,
    ctrlKey: Boolean,
    shiftKey: Boolean,
    altKey: Boolean,
    metaKey: Boolean,
): KQuery<E> = apply {
    val source = firstOrNull() ?: error("dragTo: no element to drag")
    val (fromX, fromY) = source.centre("the source").also { requireInViewport(it, "the source's centre") }
    val (aimX, aimY) = end().also { requireInViewport(it, "the end") }

    val capture = PointerCapture.open(pointerId)

    suspend fun send(type: String, on: Element, at: Pair<Double, Double>, button: Int, buttons: Int, cancelable: Boolean = true) {
        KQuery(listOf(on)).dispatchPointer(
            type = type,
            bubbles = true,
            cancelable = cancelable,
            x = at.first,
            y = at.second,
            pointerType = pointerType,
            pointerId = pointerId,
            isPrimary = true,
            button = button,
            buttons = buttons,
            ctrlKey = ctrlKey,
            shiftKey = shiftKey,
            altKey = altKey,
            metaKey = metaKey,
        )

        // The app redraws (a highlighted zone, a moved row) before the next event looks for the element under the pointer
        awaitAnimationFrame()
    }

    var last = fromX to fromY

    suspend fun move(at: Pair<Double, Double>) {
        last = at
        send("pointermove", capture.target ?: underPointer(at), at, -1, held(button))
    }

    try {
        // As a browser does: the press goes to what is under the pointer; a touch is captured by it before its listeners
        val pressed = underPointer(fromX to fromY).takeIf { source.contains(it) } ?: source
        if (pointerType == "touch") capture.target = pressed
        send("pointerdown", pressed, fromX to fromY, button, held(button))

        // Past the threshold towards the end (to the right for a drag onto its own spot); the drag has started now
        val distance = hypot(aimX - fromX, aimY - fromY)
        val first = if (distance > 0.0) {
            (fromX + (aimX - fromX) / distance * DRAG_START_DISTANCE) to (fromY + (aimY - fromY) / distance * DRAG_START_DISTANCE)
        } else {
            (fromX + DRAG_START_DISTANCE) to fromY
        }
        move(first)

        // The start may have moved the end (a list that hides the dragged row)
        val (toX, toY) = end().also { requireInViewport(it, "the end") }
        val count = steps.coerceAtLeast(1)

        (1..count).forEach { i ->
            move(if (i == count) toX to toY else (first.first + (toX - first.first) * i / count) to (first.second + (toY - first.second) * i / count))
        }

        send("pointerup", capture.target ?: underPointer(toX to toY), toX to toY, button, 0)
    } catch (e: Throwable) {
        // A drag that fails midway is cancelled, as the browser does when it takes the pointer: no drag stays behind
        runCatching { send("pointercancel", capture.target ?: underPointer(last), last, 0, 0, cancelable = false) }
            .exceptionOrNull()?.let { e.addSuppressed(it) }
        throw e
    } finally {
        capture.close()
    }
}

/** The centre of the element's box in client coordinates; fails for an element gone from the page or not rendered. */
private fun Element.centre(what: String): Pair<Double, Double> {
    val box = getBoundingClientRect()

    // A detached or display: none element has an empty box at (0, 0): the drag would land top left
    if (!isConnected || (box.width == 0.0 && box.height == 0.0)) {
        error("dragTo: $what is no longer in the document or not rendered; query it again")
    }

    return (box.left + box.width / 2) to (box.top + box.height / 2)
}

/** The element a browser sends a pointer event at [at] to. */
private fun underPointer(at: Pair<Double, Double>): Element =
    document.elementFromPoint(at.first, at.second) ?: document.documentElement ?: error("dragTo: no document element")

/** Fails unless [at] lies inside the viewport, where `elementFromPoint` finds what is under the pointer. */
private fun requireInViewport(at: Pair<Double, Double>, what: String) {
    val (x, y) = at

    if (x < 0 || y < 0 || x >= window.innerWidth || y >= window.innerHeight) {
        error("dragTo: $what ($x, $y) lies outside the viewport (${window.innerWidth} x ${window.innerHeight}); scroll it into view first")
    }
}

/**
 * Pointer capture of one pointer while a [dragTo] runs. `setPointerCapture`, `releasePointerCapture` and
 * `hasPointerCapture` of the pointers of running drags are answered here (a synthetic pointer cannot be captured by
 * the browser), the others reach the browser. The wrappers are installed with the first running drag and the
 * browser's functions put back with the last, so overlapping drags end in any order.
 */
private class PointerCapture private constructor(private val pointerId: Int) {

    companion object {
        private val prototype: dynamic = js("Element.prototype")

        /** The running drags, by pointer id. */
        private val running = mutableMapOf<Int, PointerCapture>()

        private var originals: List<dynamic>? = null

        /** Starts modelling the capture of [pointerId]; [close] ends it. */
        fun open(pointerId: Int): PointerCapture {
            check(pointerId !in running) { "dragTo: pointer $pointerId is already dragging" }

            if (running.isEmpty()) install()

            return PointerCapture(pointerId).also { running[pointerId] = it }
        }

        private fun install() {
            val set = prototype.setPointerCapture
            val release = prototype.releasePointerCapture
            val has = prototype.hasPointerCapture
            originals = listOf(set, release, has)

            val wrap: dynamic = js(
                "(function (original, owns, own) { return function (pointerId) { " +
                    "return owns(pointerId) ? own(pointerId, this) : original.call(this, pointerId); }; })"
            )
            val owns: (Int) -> Boolean = { it in running }

            val capture: (Int, Element) -> Unit = { id, element -> running[id]?.capture(element) }
            val releaseIt: (Int, Element) -> Unit = { id, element -> running[id]?.release(element) }
            val hasIt: (Int, Element) -> Boolean = { id, element -> running[id]?.target === element }

            prototype.setPointerCapture = wrap(set, owns, capture)
            prototype.releasePointerCapture = wrap(release, owns, releaseIt)
            prototype.hasPointerCapture = wrap(has, owns, hasIt)
        }

        private fun uninstall() {
            val (set, release, has) = originals ?: return
            prototype.setPointerCapture = set
            prototype.releasePointerCapture = release
            prototype.hasPointerCapture = has
            originals = null
        }
    }

    private var captured: Element? = null

    /** Ends the capture when its element, or an ancestor, leaves the document (a move within it removes it first). */
    private val removals = MutationObserver { records, _ -> lost(records) }

    /** The element that holds the capture. */
    var target: Element?
        get() {
            lost(removals.takeRecords())
            return captured
        }
        set(value) = capture(value)

    private fun capture(element: Element?) {
        captured = element
        removals.disconnect()

        if (element != null) {
            removals.observe(document, MutationObserverInit(childList = true, subtree = true))
        }
    }

    private fun release(element: Element) {
        if (captured === element) capture(null)
    }

    private fun lost(records: Array<MutationRecord>) {
        val element = captured ?: return

        val removed = records.any { record ->
            record.removedNodes.asList().any { it === element || it.contains(element) }
        }

        if (removed) capture(null)
    }

    /** Ends the modelling of this pointer; the last running drag puts the browser's functions back. */
    fun close() {
        removals.disconnect()
        running.remove(pointerId)

        if (running.isEmpty()) uninstall()
    }
}

// =====================================================================================================================
// Touch events
// =====================================================================================================================

/** Dispatches a `touchstart` event on all matched elements. */
fun <E : Element> KQuery<E>.touchStart(): KQuery<E> = dispatch("touchstart", bubbles = true)

/** Dispatches a `touchmove` event on all matched elements. */
fun <E : Element> KQuery<E>.touchMove(): KQuery<E> = dispatch("touchmove", bubbles = true)

/** Dispatches a `touchend` event on all matched elements. */
fun <E : Element> KQuery<E>.touchEnd(): KQuery<E> = dispatch("touchend", bubbles = true)

/** Dispatches a `touchcancel` event on all matched elements. */
fun <E : Element> KQuery<E>.touchCancel(): KQuery<E> = dispatch("touchcancel", bubbles = true)

// =====================================================================================================================
// Animation & Transition events
// =====================================================================================================================

/** Dispatches an `animationstart` event on all matched elements. */
fun <E : Element> KQuery<E>.animationStart(): KQuery<E> = dispatch("animationstart")

/** Dispatches an `animationend` event on all matched elements. */
fun <E : Element> KQuery<E>.animationEnd(): KQuery<E> = dispatch("animationend")

/** Dispatches an `animationiteration` event on all matched elements. */
fun <E : Element> KQuery<E>.animationIteration(): KQuery<E> = dispatch("animationiteration")

/** Dispatches a `transitionend` event on all matched elements. */
fun <E : Element> KQuery<E>.transitionEnd(): KQuery<E> = dispatch("transitionend")

// =====================================================================================================================
// Clipboard events
// =====================================================================================================================

/** Dispatches a `copy` event on all matched elements. */
fun <E : Element> KQuery<E>.copy(): KQuery<E> = dispatch("copy", bubbles = true)

/** Dispatches a `cut` event on all matched elements. */
fun <E : Element> KQuery<E>.cut(): KQuery<E> = dispatch("cut", bubbles = true)

/** Dispatches a `paste` event on all matched elements. */
fun <E : Element> KQuery<E>.paste(): KQuery<E> = dispatch("paste", bubbles = true)

// =====================================================================================================================
// Scroll & Load events
// =====================================================================================================================

/** Dispatches a `scroll` event on all matched elements. */
fun <E : Element> KQuery<E>.scroll(): KQuery<E> = dispatch("scroll")

/** Dispatches a `load` event on all matched elements. */
fun <E : Element> KQuery<E>.load(): KQuery<E> = dispatch("load")

/** Dispatches an `error` event on all matched elements. */
fun <E : Element> KQuery<E>.error(): KQuery<E> = dispatch("error")
