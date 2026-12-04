package io.peekandpoke.ultra.vault

import io.peekandpoke.ultra.cache.NullableCache
import java.util.concurrent.ConcurrentHashMap
import kotlin.reflect.KClass

/**
 * Entity cache for deduplicating entity lookups during deserialization.
 */
interface EntityCache {
    /** Clear all entries from the cache. */
    fun clear()

    /** Puts the [value] with the given [id] into the cache: what a write stored, or null after a remove. */
    fun <T> put(id: String, value: T): T

    /** A mark of this moment, newer on every call; take it before a read whose results go to [putIfUnwritten]. */
    fun writeMark(): Long

    /**
     * Puts the [value], read after [mark] was taken, unless [id] was put, the cache cleared, or a read with a newer mark
     * put since then: a remove, save or newer read wins over the older read (ULTRA-00372). True when it put [value].
     */
    fun <T> putIfUnwritten(id: String, mark: Long, value: T): Boolean

    /** Gets or puts the entry for the given [id] using the sync [provider]. */
    fun <T> getOrPut(id: String, provider: () -> T?): T?

    /** Suspend variant of [getOrPut] for async resolution paths (e.g. RefCodec). */
    suspend fun <T> getOrPutAsync(id: String, provider: suspend () -> T?): T?
}

/**
 * Entity Cache that does not do any caching.
 */
object NullEntityCache : EntityCache {

    override fun clear() {
        // noop
    }

    override fun <T> put(id: String, value: T): T = value

    /** Always 0: nothing is cached. */
    override fun writeMark(): Long = 0L

    override fun <T> putIfUnwritten(id: String, mark: Long, value: T): Boolean = false

    override fun <T> getOrPut(id: String, provider: () -> T?): T? = provider()

    override suspend fun <T> getOrPutAsync(id: String, provider: suspend () -> T?): T? = provider()
}

/**
 * A default implementation for [EntityCache], backed by a [NullableCache].
 *
 * Ids that resolve to nothing are remembered too, so a reference to a missing document costs one
 * lookup per cache rather than one per resolution.
 *
 * Nothing is ever evicted — the cache is registered per request (see [Ultra_Vault]) and dropped with
 * it, so it is only bounded by how much one request reads.
 */
class DefaultEntityCache : EntityCache {

    private val entries = NullableCache<String, Any>()

    override fun clear() {
        entries.clear()
    }

    override fun <T> put(id: String, value: T): T {
        entries.put(id, value)

        return value
    }

    override fun writeMark(): Long = entries.writeMark()

    override fun <T> putIfUnwritten(id: String, mark: Long, value: T): Boolean = entries.putIfUnwritten(id, mark, value)

    @Suppress("UNCHECKED_CAST")
    override fun <T> getOrPut(id: String, provider: () -> T?): T? {
        return entries.getOrPut(id) { provider() } as T?
    }

    @Suppress("UNCHECKED_CAST")
    override suspend fun <T> getOrPutAsync(id: String, provider: suspend () -> T?): T? {
        return entries.getOrPutAsync(id) { provider() } as T?
    }
}

/**
 * Caches which [Repository] class stores a given entity type, or answers to a given repository name.
 *
 * Registered as a kontainer singleton while [Database] is dynamic (see [Ultra_Vault]), so a
 * resolution outlives the per-request [Database] that triggered it. Only [KClass] values are cached,
 * never repository instances — that is what makes sharing across requests safe; each caller turns
 * the class back into an instance through its own [Database].
 *
 * The two overloads of [getOrPut] use independent maps. A type that resolved to nothing is cached
 * as such ([NullableCache] tells "cached as null" apart from "not cached"); types come from code.
 * A name is cached only when it resolved: names come from ref ids, i.e. from stored or client-sent
 * data, and caching every unknown one would grow this process-wide map without bound (ULTRA-00377).
 * The registered names are fixed at start, so the map holds at most one entry per repository.
 */
class SharedRepoClassLookup {

    private val typeLookup = NullableCache<KClass<*>, KClass<out Repository<*>>>()

    // Shared by all request threads (a singleton): it must stay a ConcurrentHashMap, a plain map brings back
    // ULTRA-00012 H2.
    private val nameLookup = ConcurrentHashMap<String, KClass<out Repository<*>>>()

    /** Gets or computes the class of the repository storing the entity [type]. */
    fun getOrPut(type: KClass<*>, defaultValue: () -> KClass<out Repository<*>>?): KClass<out Repository<*>>? =
        typeLookup.getOrPut(type, defaultValue)

    /** Gets or computes the class of the repository with the given [Repository.name]; a null result is not cached. */
    fun getOrPut(name: String, defaultValue: () -> KClass<out Repository<*>>?): KClass<out Repository<*>>? =
        nameLookup[name] ?: defaultValue()?.let { nameLookup.putIfAbsent(name, it) ?: it }

    /** How many repository names are cached. */
    internal val cachedNameCount: Int get() = nameLookup.size

    /** True when [name] is cached. */
    internal fun isNameCached(name: String): Boolean = nameLookup.containsKey(name)
}
