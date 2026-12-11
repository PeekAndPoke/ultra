package io.peekandpoke.karango

import com.arangodb.ArangoCursorAsync
import com.arangodb.ArangoDBException
import com.arangodb.entity.CursorStats
import io.peekandpoke.karango.slumber.KarangoCodec
import io.peekandpoke.karango.vault.AqlTypedQuery
import io.peekandpoke.ultra.vault.Cursor
import io.peekandpoke.ultra.vault.EntityCache
import io.peekandpoke.ultra.vault.Stored
import io.peekandpoke.ultra.vault.profiling.QueryProfiler
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.future.await
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.Closeable
import java.math.BigInteger

/**
 * Streams query results from ArangoDB via [Flow] with non-blocking batch pagination.
 *
 * Results are deserialized via [KarangoCodec] as they are emitted. [Stored] entities are
 * automatically added to the [EntityCache] on deserialization, unless their id was written, or the cache cleared,
 * after the query was sent (see [EntityCache.putIfUnwritten]).
 *
 * Chunk fetching is fully suspend-based — no runBlocking.
 *
 * The cursor supports re-iteration: the first [asFlow] collection drains the server-side
 * ArangoDB cursor and buffers deserialized items; subsequent collections replay from the
 * buffer. A server-side ArangoDB cursor can only be consumed once, so without this buffering,
 * re-iteration would fail with an ArangoDBException ("cursor not found").
 */
class KarangoCursor<T>(
    private val streamSource: Flow<T>,
    override val query: AqlTypedQuery<T>,
    override val entityCache: EntityCache,
    override val writeMark: Long,
    override val count: Long,
    override val fullCount: Long?,
    val stats: CursorStats?,
    private val profiler: QueryProfiler.Entry,
) : Cursor<T>, Closeable {

    companion object {
        /** [writeMark]: the entity cache's [EntityCache.writeMark] taken before the query was sent. */
        fun <T> create(
            arangoCursor: ArangoCursorAsync<*>,
            query: AqlTypedQuery<T>,
            codec: KarangoCodec,
            profiler: QueryProfiler.Entry,
            writeMark: Long,
        ): KarangoCursor<T> {
            val type = query.root.innerType().type
            val count = arangoCursor.count?.toLong() ?: 0L
            val fullCount = arangoCursor.extra?.stats?.fullCount
            val stats = arangoCursor.extra?.stats

            val itemFlow = flow {
                var cursor = arangoCursor
                while (true) {
                    for (raw in cursor.result) {
                        val deserialized = profiler.measureDeserializer {
                            @Suppress("UNCHECKED_CAST")
                            codec.awake(type, doublesBeyondLong(raw, codec.config.maxDepth)) as T
                        }

                        if (deserialized is Stored<*>) {
                            codec.entityCache.putIfUnwritten(deserialized._id, writeMark, deserialized)
                        }

                        emit(deserialized)
                    }

                    if (!cursor.hasMore()) break
                    // A streaming query runs on as batches are fetched, so a later batch can fail too; the server's
                    // text quotes values (ULTRA-00300).
                    cursor = profiler.measureIterator.async {
                        try {
                            cursor.nextBatch().await()
                        } catch (e: ArangoDBException) {
                            throw KarangoQueryException.of(query = query, error = e)
                        }
                    }
                }
            }

            return KarangoCursor(
                streamSource = itemFlow,
                query = query,
                entityCache = codec.entityCache,
                writeMark = writeMark,
                count = count,
                fullCount = fullCount,
                stats = stats,
                profiler = profiler,
            )
        }
    }

    private val buffer = mutableListOf<T>()

    @Volatile
    private var loaded = false

    private val loadMutex = Mutex()

    override fun asFlow(): Flow<T> = flow {
        if (!loaded) {
            loadMutex.withLock {
                if (!loaded) {
                    streamSource.collect { buffer.add(it) }
                    loaded = true
                }
            }
        }
        buffer.asFlow().collect { emit(it) }
    }

    override val timeMs get() = profiler.totalNs / 1_000_000.0

    override fun close() {
        // No-op: the flow handles cursor lifecycle during collection
    }
}

/**
 * [raw], as the driver's untyped read gives it, with every integer beyond the Long range as the [Double] ArangoDB
 * stores: it prints a double of 2^64 and up in plain digits, which the read turns into a [BigInteger] (ULTRA-00340
 * decision 55). [raw] itself, not a copy, when it holds none. Walks the containers the codec reads, those enclosed by
 * at most [maxDepth] containers; a deeper one is left as it is, the codec refuses it.
 */
internal fun doublesBeyondLong(raw: Any?, maxDepth: Int, depth: Int = 0): Any? = when {
    raw is BigInteger -> if (raw.bitLength() > 63) raw.toDouble() else raw
    depth > maxDepth -> raw

    raw is Map<*, *> -> {
        var copy: LinkedHashMap<Any?, Any?>? = null
        raw.forEach { (key, value) ->
            val converted = doublesBeyondLong(value, maxDepth, depth + 1)
            if (converted !== value) (copy ?: LinkedHashMap<Any?, Any?>(raw).also { copy = it })[key] = converted
        }
        copy ?: raw
    }

    raw is List<*> -> {
        var copy: ArrayList<Any?>? = null
        raw.forEachIndexed { index, value ->
            val converted = doublesBeyondLong(value, maxDepth, depth + 1)
            if (converted !== value) (copy ?: ArrayList<Any?>(raw).also { copy = it })[index] = converted
        }
        copy ?: raw
    }

    else -> raw
}
