package io.peekandpoke.monko

import io.peekandpoke.ultra.vault.profiling.QueryProfiler
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ChannelResult
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.produceIn

/**
 * Reads [documents] as they arrive and turns each into its result with [awake], so the raw documents are never all
 * held at once.
 *
 * The wait for the first document is timed as the query, a wait for a later one as the iterator. A document already
 * buffered is taken without a timing: the iterator records only the waits that block, at most one per document; how
 * many depends on scheduling and the read-ahead, not on the database's batches. The reading stops on an error and
 * on cancellation.
 */
internal suspend fun <D : Any, R> QueryProfiler.Entry.readDocuments(
    documents: Flow<D>,
    awake: suspend (D) -> R,
): List<R> = coroutineScope {
    val channel = documents.buffer(Channel.BUFFERED).produceIn(this)

    try {
        val results = mutableListOf<R>()
        var next: ChannelResult<D> = measureQuery.async { channel.receiveCatching() }

        while (true) {
            next.exceptionOrNull()?.let { throw it }
            val document = next.getOrNull() ?: break

            results.add(awake(document))
            currentCoroutineContext().ensureActive()

            val ready = channel.tryReceive()
            // Empty, not closed: the next document has not arrived yet
            next = if (ready.isFailure && !ready.isClosed) measureIterator.async { channel.receiveCatching() } else ready
        }

        results
    } finally {
        channel.cancel()
    }
}
