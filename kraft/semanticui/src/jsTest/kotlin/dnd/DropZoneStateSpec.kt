package io.peekandpoke.kraft.semanticui.dnd

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.peekandpoke.kraft.components.NoProps
import io.peekandpoke.kraft.components.PureComponent
import io.peekandpoke.kraft.components.comp
import io.peekandpoke.kraft.dnd.DndManager.Companion.dnd
import io.peekandpoke.kraft.dnd.dnd
import io.peekandpoke.kraft.dnd.dropZone
import io.peekandpoke.kraft.testing.KQuery
import io.peekandpoke.kraft.testing.TestBed
import io.peekandpoke.kraft.testing.eventually
import io.peekandpoke.kraft.testing.pointerDown
import io.peekandpoke.kraft.testing.pointerMove
import io.peekandpoke.kraft.testing.pointerUp
import io.peekandpoke.kraft.testing.selectCss
import io.peekandpoke.kraft.vdom.VDom
import io.peekandpoke.ultra.html.onPointerDown
import kotlinx.browser.document
import kotlinx.html.Tag
import kotlinx.html.div
import kotlinx.html.style
import org.w3c.dom.Element

private fun box(left: Int, top: Int): String =
    "position: fixed; left: ${left}px; top: ${top}px; width: 100px; height: 100px; touch-action: none;"

/** The element under the pointer at [x] / [y], which a browser sends the pointer's events to. */
private fun at(x: Int, y: Int): KQuery<Element> =
    KQuery(listOf(document.elementFromPoint(x.toDouble(), y.toDouble()) ?: document.body!!))

@Suppress("TestFunctionName")
private fun Tag.Number() = comp { Number(it) }

private class Number(ctx: NoProps) : PureComponent(ctx) {
    override fun VDom.render() {
        div(classes = "number") {
            style = box(0, 0)
            onPointerDown { event -> dnd.startDrag(event = event, payload = 7) }
        }
    }
}

@Suppress("TestFunctionName")
private fun Tag.Counter() = comp { Counter(it) }

private class Counter(ctx: NoProps) : PureComponent(ctx) {
    private val zone = DropZoneState()

    init {
        dropZone<Int> { track(zone) { triggerRedraw() } }
    }

    override fun VDom.render() {
        div(classes = "counter ${zone.semanticClasses.joinToString(" ")}") { style = box(200, 0) }
    }
}

/** `DropZoneState` and `track` (ULTRA-00265): the zone's Fomantic classes follow the drag. */
class DropZoneStateSpec : StringSpec({

    "secondary while the zone can take the drag, green while it is over it, none after" {
        TestBed.preact(appSetup = { dnd() }, view = { Number(); Counter() }) { root ->
            fun classes() = document.querySelector(".counter")!!.className.split(" ").filter { it.isNotBlank() }.toSet()

            classes() shouldBe setOf("counter")

            root.selectCss(".number").pointerDown(x = 10, y = 10)
            at(50, 50).pointerMove(x = 50, y = 50, buttons = 1)
            eventually { classes() shouldBe setOf("counter", "secondary") }

            at(250, 50).pointerMove(x = 250, y = 50, buttons = 1)
            eventually { classes() shouldBe setOf("counter", "green") }

            at(250, 50).pointerUp(x = 250, y = 50)
            eventually { classes() shouldBe setOf("counter") }
        }
    }
})
