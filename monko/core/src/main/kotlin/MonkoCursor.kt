package io.peekandpoke.monko

import io.peekandpoke.ultra.vault.Cursor
import io.peekandpoke.ultra.vault.EntityCache
import io.peekandpoke.ultra.vault.TypedQuery
import io.peekandpoke.ultra.vault.profiling.QueryProfiler
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow

class MonkoCursor<T>(
    val entries: List<T>,
    override val query: TypedQuery<T>,
    override val entityCache: EntityCache,
    override val writeMark: Long,
    private val _fullCount: Long? = null,
    private val profiler: QueryProfiler.Entry = QueryProfiler.Entry.Null,
) : Cursor<T> {

    override fun asFlow(): Flow<T> = entries.asFlow()

    override val count: Long
        get() = entries.size.toLong()

    override val fullCount: Long?
        get() = _fullCount

    /** The [profiler] entry's total, read when asked: as Karango's, without the explain. */
    override val timeMs: Double
        get() = profiler.totalNs / 1_000_000.0
}

/**
 * The request's entity cache as a Monko cursor hands it to `Cursor.cache()`: it does not put the [skipped] entries,
 * read with a legacy hex String `_id` (ULTRA-00376); by identity, as such an entry and its ObjectId copy share an id.
 */
internal class SkippingEntityCache(
    private val inner: EntityCache,
    private val skipped: Set<Any?>,
) : EntityCache by inner {
    override fun <T> putIfUnwritten(id: String, mark: Long, value: T): Boolean =
        if (value in skipped) false else inner.putIfUnwritten(id, mark, value)
}
