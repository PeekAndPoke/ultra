package io.peekandpoke.monko

import io.peekandpoke.ultra.vault.Cursor
import io.peekandpoke.ultra.vault.EntityCache
import io.peekandpoke.ultra.vault.TypedQuery
import io.peekandpoke.ultra.vault.profiling.QueryProfiler
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow

class MonkoCursor<T> internal constructor(
    val entries: List<T>,
    override val query: TypedQuery<T>,
    override val entityCache: EntityCache,
    override val writeMark: Long,
    private val _fullCount: Long?,
    private val _timeMs: Double,
    private val profiler: QueryProfiler.Entry?,
) : Cursor<T> {

    constructor(
        entries: List<T>,
        query: TypedQuery<T>,
        entityCache: EntityCache,
        writeMark: Long,
        _fullCount: Long? = null,
        _timeMs: Double = 0.0,
    ) : this(
        entries = entries,
        query = query,
        entityCache = entityCache,
        writeMark = writeMark,
        _fullCount = _fullCount,
        _timeMs = _timeMs,
        profiler = null,
    )

    override fun asFlow(): Flow<T> = entries.asFlow()

    override val count: Long
        get() = entries.size.toLong()

    override val fullCount: Long?
        get() = _fullCount

    /** The [profiler] entry's total when there is one, read when asked: as Karango's, without the explain. */
    override val timeMs: Double
        get() = profiler?.let { it.totalNs / 1_000_000.0 } ?: _timeMs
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
