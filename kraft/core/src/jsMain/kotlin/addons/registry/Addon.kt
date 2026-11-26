package io.peekandpoke.kraft.addons.registry

import io.peekandpoke.kraft.utils.launch
import io.peekandpoke.ultra.streams.Stream
import io.peekandpoke.ultra.streams.StreamSource

/**
 * A lazily-loadable addon that implements [Stream]<T?>.
 *
 * Emits `null` while the addon is loading, and the loaded value once available. A failed load is logged to the
 * console and not retried: the addon stays `null`.
 * Components access the addon via `subscribingTo(addons.myAddon)`.
 *
 * @param T the type of the loaded addon facade
 */
class Addon<T> internal constructor(
    /** Human-readable name for error messages. */
    val name: String,
    /** Whether to defer loading until the first read or subscription. */
    private val lazy: Boolean,
    /** Suspend function that performs the dynamic import and returns the addon facade. */
    private val loader: suspend () -> T,
) : Stream<T?> {

    private val source = StreamSource<T?>(null)
    private var loadStarted = false

    /** Current value, or null if not yet loaded. */
    override fun invoke(): T? {
        if (lazy) ensureLoading()
        return source()
    }

    /** Subscribe to value changes. For lazy addons, this triggers the load. */
    override fun subscribeToStream(sub: (T?) -> Unit): () -> Unit {
        if (lazy) ensureLoading()
        return source.subscribeToStream(sub)
    }

    /** Starts the load of a non-lazy addon; a lazy one waits for its first read or subscriber. */
    internal fun loadIfEager() {
        if (!lazy) ensureLoading()
    }

    private fun ensureLoading() {
        if (loadStarted) return
        loadStarted = true

        launch {
            try {
                val value = loader()
                source(value)
            } catch (e: Throwable) {
                console.error("Failed to load addon '$name': ${e.message}")
            }
        }
    }
}
