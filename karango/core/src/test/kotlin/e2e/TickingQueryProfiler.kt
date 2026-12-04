package io.peekandpoke.karango.e2e

import io.peekandpoke.ultra.vault.profiling.QueryProfiler
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

/**
 * Records like `DefaultQueryProfiler`, but its stop watches read a clock that moves [stepNs] on every read: a block
 * with nothing measured inside it takes exactly one step. The total is the [QueryProfiler.Entry] interface's own.
 */
class TickingQueryProfiler(override val explainQueries: Boolean, private val stepNs: Long) : QueryProfiler {

    private val now = AtomicLong(0)

    private val clock: () -> Long = { now.getAndAdd(stepNs) }

    private val recorded = CopyOnWriteArrayList<QueryProfiler.Entry>()

    override val entries: List<QueryProfiler.Entry> get() = recorded.toList()

    override suspend fun <R> profile(
        connection: String,
        queryLanguage: String,
        query: String,
        block: suspend (QueryProfiler.Entry) -> R,
    ): R {
        val entry = Entry(clock).also { it.query = query }
        recorded.add(entry)

        return block(entry)
    }

    class StopWatch(private val clock: () -> Long) : QueryProfiler.StopWatch {
        private val recorded = CopyOnWriteArrayList<Long>()

        override val entriesNs: List<Long> get() = recorded.toList()

        override fun <T> invoke(block: () -> T): T {
            val start = clock()

            try {
                return block()
            } finally {
                recorded.add(clock() - start)
            }
        }

        override suspend fun <T> async(block: suspend () -> T): T {
            val start = clock()

            try {
                return block()
            } finally {
                recorded.add(clock() - start)
            }
        }
    }

    class Entry(clock: () -> Long) : QueryProfiler.Entry {
        override var query: String? = null
        override var vars: Map<String, Any?>? = null
        override var count: Long? = null
        override var totalCount: Long? = null
        override var queryExplained: String? = null

        override val measureQuery = StopWatch(clock)
        override val measureIterator = StopWatch(clock)
        override val measureSerializer = StopWatch(clock)
        override val measureDeserializer = StopWatch(clock)
        override val measureExplain = StopWatch(clock)
    }
}
