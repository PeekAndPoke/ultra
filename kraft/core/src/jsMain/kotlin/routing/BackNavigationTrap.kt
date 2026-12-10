package io.peekandpoke.kraft.routing

import io.peekandpoke.kraft.components.Component
import io.peekandpoke.kraft.components.getAttributeRecursiveOrNull
import io.peekandpoke.kraft.utils.SimpleAsyncQueue
import io.peekandpoke.ultra.streams.Unsubscribe
import kotlinx.browser.window
import org.w3c.dom.PopStateEvent
import org.w3c.dom.events.Event
import kotlin.js.Date
import kotlin.random.Random

/**
 * Intercepts browser back navigation to give the component a chance to cancel or handle it.
 *
 * Pushes a dummy history state and listens for popstate events. The [block] callback
 * decides whether to [TrapResult.Stop] the navigation or [TrapResult.Continue].
 *
 * A popstate that lands on the trap's own entry, or on the entry of a later trap of the same page load and bundle that
 * is still active, is ignored: it comes from a trap, route or anchor stacked above going back. So is an in-page
 * fragment navigation (an `href="#section"` link): the route stays, nothing navigates away.
 */
class BackNavigationTrap(
    private val component: Component<*>,
    private val block: () -> TrapResult,
) {
    companion object {
        /**
         * Once per page load (and per bundle): markers left in the history by an earlier load, or written by another
         * bundle, do not carry it and so are no trap of this load.
         */
        private val loadId = Date.now().toLong().toString(36) + Random.nextInt(0, Int.MAX_VALUE).toString(36)

        private val MARKER_PREFIX = "--navigation-trap-$loadId-"
        private const val MARKER_SUFFIX = "--"

        /** Activations so far: a trap's marker carries its activation's number, so later ones are recognisable. */
        private var counter = 0

        /** The activations of the traps active now: the marker of a closed trap is no trap stacked above. */
        private val activeActivations = mutableSetOf<Int>()

        /** The activation number in a trap's history marker of this page load, or null for any other state. */
        private fun activationOf(state: Any?): Int? = (state as? String)
            ?.takeIf { it.startsWith(MARKER_PREFIX) && it.endsWith(MARKER_SUFFIX) }
            ?.removePrefix(MARKER_PREFIX)
            ?.removeSuffix(MARKER_SUFFIX)
            ?.toIntOrNull()

        /** Extension to set up a back-navigation trap on a component. */
        fun Component<*>.trapBackNavigation(block: () -> TrapResult) = BackNavigationTrap(
            component = this,
            block = block,
        )
    }

    /** Result returned by the trap callback to control navigation behavior. */
    enum class TrapResult {
        /** Prevents the back navigation. */
        Stop,

        /** Allows the back navigation to proceed. */
        Continue,
    }

    private val queue = SimpleAsyncQueue()

    private var isActive: Boolean = false

    /** The number of the current activation; see [counter]. */
    private var activation = -1

    /** The history marker of the trap's entry, set on each activation. */
    private var data = ""

    /** The address of the entry the trap pushed. */
    private var pushedHref: String? = null

    /** The address the trap's entry has now: a replaceUri while the trap is up moves it off [pushedHref]. */
    private var entryHref: String? = null

    private var unsubscribeRouter: Unsubscribe? = null

    init {
        component.lifecycle {
            onMount {
                activate()
            }

            onUnmount {
                deactivate()
            }
        }
    }

    private val onPopState: (PopStateEvent) -> Unit = handler@{ event: PopStateEvent ->

        // Landed on our own entry: a trap stacked above us went back (e.g. a modal on top closed). Not a back past us.
        if (event.state == data) return@handler

        // Landed on the entry of a trap activated after us in this page load and still active (stacked above, e.g. Back
        // from an anchor in its modal)
        val landedOn = activationOf(event.state)
        if (landedOn != null && landedOn > activation && landedOn in activeActivations) return@handler

        // An in-page anchor: the browser pushed a fragment-only entry, the page stays
        if (isFragmentNavigation()) return@handler

        when (block()) {
            // The user navigated away: deactivate immediately without going back
            TrapResult.Continue -> deactivateInternal { }
            // If not we have to push the state again
            TrapResult.Stop -> pushState()
        }
    }

    /**
     * True when the location moved off the address of the trap's entry by its fragment only, and the router keeps its
     * route.
     *
     * Back out of the trap lands on the entry before it, whose address is the one the trap pushed, so the two cannot
     * be confused. Under hash routing the fragment is the route, and the router has not followed it yet at popstate.
     */
    private fun isFragmentNavigation(): Boolean {
        val pushed = pushedHref ?: return false
        val entry = entryHref ?: return false
        val href = window.location.href

        if (href == pushed || href.substringBefore('#') != entry.substringBefore('#')) return false

        val router = component.getAttributeRecursiveOrNull(Router.key) ?: return true

        return router.strategy.getUriFromWindowLocation().substringBefore('#') ==
            router.current().uri.substringBefore('#')
    }

    /** Activates the trap by pushing a history state and listening for popstate events. */
    fun activate() {
        if (!isActive) {
            isActive = true
            activation = counter++
            activeActivations.add(activation)
            data = "$MARKER_PREFIX$activation$MARKER_SUFFIX"

            pushState()

            // Both strategies' replaceUri keep the entry's state and then emit: follow the entry's address
            unsubscribeRouter = component.getAttributeRecursiveOrNull(Router.key)?.current?.subscribeToStream {
                if (window.history.state == data) entryHref = window.location.href
            }

            @Suppress("UNCHECKED_CAST")
            window.addEventListener("popstate", onPopState as (Event) -> Unit)
        }
    }

    /**
     * Deactivates the trap and goes back over its entry, while that entry still has the address the trap pushed; after
     * a change of address (a replaceUri while the trap was up) it stays and only takes its marker off the entry.
     */
    fun deactivate() {
        deactivateInternal {
            goBack()
        }
    }

    private fun deactivateInternal(block: () -> Unit) {
        if (isActive) {
            isActive = false
            activeActivations.remove(activation)

            unsubscribeRouter?.invoke()
            unsubscribeRouter = null

            @Suppress("UNCHECKED_CAST")
            window.removeEventListener("popstate", onPopState as (Event) -> Unit)

            block()
        }
    }

    private fun pushState() {
        if (window.history.state != data) {
            pushedHref = window.location.href
            entryHref = pushedHref

            @Suppress("UnsafeCastFromDynamic")
            window.history.pushState(
                data = data,
                title = undefined.asDynamic(),
                url = window.location.href,
            )
        }
    }

    private fun goBack() {
        // As at deactivation: an activation before the queue runs must not change what this goes back over
        val marker = data
        val pushed = pushedHref

        queue.add { doGoBack(marker, pushed) }
    }

    private fun doGoBack(marker: String, pushed: String?) {
        // Still on the trap's own entry?
        if (window.history.state != marker) return

        if (window.location.href == pushed) {
            window.history.back()
        } else {
            // The address changed while the trap was up (a replaceUri, e.g. a urlParam inside a modal): going back
            // would land on the entry before that change and undo it. Stay, and only take the trap's marker off.
            window.history.replaceState(null, "", window.location.href)
        }
    }
}
