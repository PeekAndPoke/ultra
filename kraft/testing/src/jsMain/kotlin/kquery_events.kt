package io.peekandpoke.kraft.testing

import kotlinx.browser.document
import kotlinx.browser.window
import org.w3c.dom.Element
import org.w3c.dom.HTMLElement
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

/** The init of a mouse or pointer event on [element]: at [x] / [y] in client coordinates, by default its centre. */
private fun mouseInit(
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

    init.composed = true
    init.view = window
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
        val init = mouseInit(it, bubbles, cancelable, x, y, button, buttons, ctrlKey, shiftKey, altKey, metaKey)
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
        val init = mouseInit(it, bubbles, cancelable, x, y, button, buttons, ctrlKey, shiftKey, altKey, metaKey)
        init.pointerType = pointerType
        init.pointerId = pointerId
        init.isPrimary = isPrimary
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
    init.composed = true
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
// At [x] / [y] in client coordinates (default: each element's centre); [buttons] holds [button] on mousedown and
// mousemove, and is 0 otherwise.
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
    buttons: Int = held(button),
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
// id 1 by default; [buttons] holds [button] on pointerdown and pointermove, and is 0 otherwise.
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
    button: Int = 0,
    buttons: Int = held(button),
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
    button: Int = 0,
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
    button: Int = 0,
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
    button: Int = 0,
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
    button: Int = 0,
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
 * Drags the first matched element onto the centre of [target]'s first element. See the other [dragTo] for the events.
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
    val box = (target.firstOrNull() ?: error("dragTo: the target matches no element")).getBoundingClientRect()

    return dragTo(
        x = box.left + box.width / 2,
        y = box.top + box.height / 2,
        steps = steps,
        pointerType = pointerType,
        pointerId = pointerId,
        button = button,
        ctrlKey = ctrlKey,
        shiftKey = shiftKey,
        altKey = altKey,
        metaKey = metaKey,
    )
}

/**
 * Drags the first matched element to [x] / [y] in client coordinates, as a browser reports it: a `pointerdown` at the
 * element's centre, [steps] `pointermove`s on to [x] / [y] (the first one past the 4 px threshold of `DndManager`), and a
 * `pointerup` there. Each move and the release go to the element under the pointer (`document.elementFromPoint`), and
 * each event waits for a re-render. Pointer events only: no mouse events and no click follow.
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
): KQuery<E> = apply {
    val source = firstOrNull() ?: error("dragTo: no element to drag")
    val box = source.getBoundingClientRect()
    val fromX = box.left + box.width / 2
    val fromY = box.top + box.height / 2
    val toX = x.toDouble()
    val toY = y.toDouble()

    suspend fun send(type: String, on: Element, atX: Double, atY: Double, buttons: Int) {
        KQuery(listOf(on)).dispatchPointer(
            type = type,
            bubbles = true,
            cancelable = true,
            x = atX,
            y = atY,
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

    send("pointerdown", source, fromX, fromY, held(button))

    dragPath(fromX, fromY, toX, toY, steps.coerceAtLeast(1)).forEach { (atX, atY) ->
        send("pointermove", underPointer(atX, atY), atX, atY, held(button))
    }

    send("pointerup", underPointer(toX, toY), toX, toY, 0)
}

/** The element a browser sends a pointer event at [x] / [y] to. */
private fun underPointer(x: Double, y: Double): Element =
    document.elementFromPoint(x, y) ?: document.documentElement ?: error("dragTo: no document element")

/**
 * The points of a drag's moves: first [DRAG_START_DISTANCE] towards the end (to the right for a drag onto its own
 * spot), then [steps] even steps on to the end, leaving out those still within the first.
 */
private fun dragPath(fromX: Double, fromY: Double, toX: Double, toY: Double, steps: Int): List<Pair<Double, Double>> {
    val dx = toX - fromX
    val dy = toY - fromY
    val distance = hypot(dx, dy)

    val unitX = if (distance > 0.0) dx / distance else 1.0
    val unitY = if (distance > 0.0) dy / distance else 0.0
    val first = (fromX + unitX * DRAG_START_DISTANCE) to (fromY + unitY * DRAG_START_DISTANCE)

    val rest = (1..steps)
        .map { if (it == steps) toX to toY else (fromX + dx * it / steps) to (fromY + dy * it / steps) }
        .filter { (atX, atY) -> hypot(atX - fromX, atY - fromY) > DRAG_START_DISTANCE }

    return listOf(first) + rest.ifEmpty { listOf(toX to toY) }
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
