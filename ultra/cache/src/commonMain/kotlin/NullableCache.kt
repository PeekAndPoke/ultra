package io.peekandpoke.ultra.cache

import io.peekandpoke.ultra.common.RunSync
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Memoizes lookups that can legitimately resolve to nothing, so a miss is only paid for once.
 *
 * A key that resolved to null stays resolved to null — use [has] to tell "cached as null" from
 * "not cached". This is what separates it from [FastCache], along with the single-flight guarantee
 * below; [FastCache] may run its producer more than once under contention and offers eviction, which
 * this one deliberately does not. Nothing is ever evicted here, so use it where the key space is
 * bounded or the instance is short-lived.
 *
 * [getOrPutAsync] is single-flight **per key**: concurrent callers for one key share one provider
 * run, and callers for different keys never wait on each other. A provider may therefore resolve
 * other keys through the same cache — which is the normal shape for nested reference resolution.
 * A provider that reaches a key its own call chain is resolving (a cycle such as a -> b -> a) fails
 * that call with an [IllegalStateException] instead of waiting on itself. The chain travels in the
 * coroutine context, which limits the check: a cycle across two concurrent callers - one resolving a
 * then b, the other b then a - is not detected and deadlocks; so is a provider that reaches its key
 * through a coroutine not inheriting its context (`runBlocking`, another scope's `async`); and a
 * coroutine that inherits the context and outlives the provider can get a false
 * [IllegalStateException] for that key.
 *
 * [getOrPut] is single-flight per key among blocking callers. The two do not coordinate with each
 * other, so a blocking and a suspending caller racing for the same key can both run their provider.
 */
class NullableCache<K : Any, V : Any> {

    private val lock = Any()

    private val entries = mutableMapOf<K, Any>()

    /** Providers currently running, by key, so concurrent callers join instead of duplicating work. */
    private val inFlight = mutableMapOf<K, CompletableDeferred<Any>>()

    /**
     * A clock that ticks on every [put], [clear], [writeMark], provider claim of [getOrPutAsync] and miss of
     * [getOrPut]: it orders writes and the starts of reads.
     */
    private var clock = 0L

    /** The [clock] of the last [put] per key since the last [clear]. */
    private val writtenAt = mutableMapOf<K, Long>()

    /** The [clock] of the last [clear]. */
    private var clearedAt = 0L

    /** The newest mark per key a read was cached with ([putIfUnwritten], or a provider through [cacheRead]). */
    private val readAt = mutableMapOf<K, Long>()

    /** Outcome of trying to take responsibility for computing one key. */
    private sealed interface Claim {
        /** Already cached — nothing to compute. */
        class Cached(val encoded: Any) : Claim

        /** Someone else is computing it; wait for them rather than running the provider again. */
        class Join(val deferred: CompletableDeferred<Any>) : Claim

        /** Nobody is computing it; this caller must, and must complete [deferred] either way. */
        class Own(val deferred: CompletableDeferred<Any>, val mark: Long) : Claim
    }

    /** Number of cached keys, counting those cached as null. */
    val size: Int get() = RunSync(lock) { entries.size }

    /**
     * Drops every entry.
     *
     * A [getOrPutAsync] provider still running is not cached when it finishes: its result goes only
     * to the caller that ran it. Callers that were waiting for it, and callers arriving after the
     * clear, run their own provider.
     */
    fun clear() {
        RunSync(lock) {
            entries.clear()
            inFlight.clear()
            writtenAt.clear()
            readAt.clear()
            clearedAt = ++clock
        }
    }

    /** True when [key] has a cached result, including when that result is null. */
    fun has(key: K): Boolean = RunSync(lock) { entries.containsKey(key) }

    /** The value cached for [key], or null when it is absent OR cached as null — see [has]. */
    fun get(key: K): V? = read(key)?.decode()

    /** Caches [value] for [key], nulls included, and returns it. Wins over a [getOrPutAsync] still running for [key]. */
    fun put(key: K, value: V?): V? {
        RunSync(lock) {
            entries[key] = value.encode()
            writtenAt[key] = ++clock
        }

        return value
    }

    /**
     * A mark of this moment, taken before a read whose result goes to [putIfUnwritten]. Every call gives a newer mark,
     * so reads are ordered by when they started.
     */
    fun writeMark(): Long = RunSync(lock) { ++clock }

    /**
     * Caches [value], read after [mark] was taken, for [key] unless [key] was [put], the cache cleared, or a read with a
     * newer mark cached for [key] since: then the value may be older than what the cache holds. Counts as no write
     * itself. True when it cached [value].
     */
    fun putIfUnwritten(key: K, mark: Long, value: V?): Boolean = RunSync(lock) {
        if (clearedAt > mark || (writtenAt[key] ?: 0L) > mark || (readAt[key] ?: 0L) > mark) {
            return@RunSync false
        }

        entries[key] = value.encode()
        readAt[key] = mark

        true
    }

    /** Returns the cached result for [key], or computes it with [provider] and caches it. */
    fun getOrPut(key: K, provider: () -> V?): V? {
        read(key)?.let { return it.decode() }

        return RunSync(lock) {
            // Branch on PRESENCE, never on the decoded value: MISSING decodes to null, so an elvis
            // here would re-run the provider for every key already cached as a miss.
            entries[key]?.let { return@RunSync it.decode() }

            // TODO(scan): provider runs under the lock - on native that is the process-wide RunSync spin lock.
            val mark = ++clock

            provider().also { cacheRead(key, mark, it.encode()) }
        }
    }

    /**
     * Suspending [getOrPut], for providers that need to await, such as a database round trip.
     *
     * The provider runs while **no** lock is held, so it may resolve other keys through this same
     * cache. A single process-wide [kotlinx.coroutines.sync.Mutex] used to span the provider here;
     * being non-reentrant, any nested resolve deadlocked permanently, and unrelated keys serialised
     * behind each other's round trips.
     *
     * The provider runs in a child scope (`withContext`): coroutines it launches into its own context
     * are awaited before its value is cached; a caller already cancelled does not start it; and a
     * value computed while the caller was cancelled is discarded.
     */
    suspend fun getOrPutAsync(key: K, provider: suspend () -> V?): V? {
        val chain = currentCoroutineContext()[ResolvingChain]

        while (true) {
            when (val claim = claim(key)) {
                is Claim.Cached -> return claim.encoded.decode()

                is Claim.Join -> {
                    // Wait outside the lock, then re-claim: if the owner succeeded the value is
                    // cached, and if it failed this caller takes over rather than inheriting an
                    // exception raised on somebody else's call stack. join(), not await(): it does
                    // not rethrow the owner's failure, but it does throw when THIS caller is
                    // cancelled - catching that from await() made a cancelled caller spin here.
                    failOnCycle(chain, key)
                    claim.deferred.join()
                }

                is Claim.Own -> {
                    val encoded = try {
                        failOnCycle(chain, key)
                        withContext(ResolvingChain(this, key, chain)) { provider() }.encode()
                    } catch (e: Throwable) {
                        RunSync(lock) { releaseIfCurrent(key, claim) }
                        claim.deferred.completeExceptionally(e)
                        throw e
                    }

                    val result = RunSync(lock) {
                        // Cache only while the claim is current: clear() drops it, and with it the
                        // result computed before the clear. A put, or a read started after the claim, while
                        // the provider ran wins: the provider's result is older, and every caller gets the
                        // cached value. An older read that landed meanwhile loses to the provider's result.
                        if (releaseIfCurrent(key, claim)) {
                            val current = entries[key]
                            val newerLanded = (writtenAt[key] ?: 0L) > claim.mark || (readAt[key] ?: 0L) > claim.mark

                            if (current == null || !newerLanded) {
                                encoded.also { cacheRead(key, claim.mark, it) }
                            } else {
                                current
                            }
                        } else {
                            encoded
                        }
                    }

                    claim.deferred.complete(result)

                    return result.decode()
                }
            }
        }
    }

    /** Fails when [key] is being resolved further up the caller's own [chain]: waiting would never end. */
    private fun failOnCycle(chain: ResolvingChain?, key: K) {
        check(chain?.contains(this, key) != true) {
            "NullableCache: a provider reached a key its own call chain is resolving (a cycle)"
        }
    }

    /** Decides, under the lock, whether this caller reads, waits, or computes. */
    private fun claim(key: K): Claim = RunSync(lock) {
        entries[key]?.let { return@RunSync Claim.Cached(it) }

        inFlight[key]?.let { return@RunSync Claim.Join(it) }

        // A mark, as a read through putIfUnwritten takes one: the provider's result is a read started now
        Claim.Own(CompletableDeferred<Any>().also { inFlight[key] = it }, mark = ++clock)
    }

    /**
     * Drops [claim] from the running providers, unless clear() did already; then a newer claim may hold
     * the key, which must stay. Returns whether [claim] was current. Caller must hold the lock.
     */
    private fun releaseIfCurrent(key: K, claim: Claim.Own): Boolean {
        if (inFlight[key] !== claim.deferred) {
            return false
        }

        inFlight.remove(key)

        return true
    }

    private fun read(key: K): Any? = RunSync(lock) { entries[key] }

    /**
     * Caches a provider's [encoded] result, a read that started at [mark], nothing found included: it is a newer read
     * than any [putIfUnwritten] with an older mark. Caller must hold the lock.
     */
    private fun cacheRead(key: K, mark: Long, encoded: Any) {
        entries[key] = encoded
        readAt[key] = maxOf(readAt[key] ?: 0L, mark)
    }

    private fun V?.encode(): Any = this ?: MISSING

    @Suppress("UNCHECKED_CAST")
    private fun Any.decode(): V? = if (this === MISSING) null else this as V

    private companion object {
        /** Stands in for a cached null, so an absent key stays distinguishable from a null one. */
        private val MISSING = Any()
    }
}

/** The keys whose providers run further up a coroutine's call chain, each with its cache. */
private class ResolvingChain(
    private val cache: NullableCache<*, *>,
    private val resolving: Any,
    private val outer: ResolvingChain?,
) : AbstractCoroutineContextElement(ResolvingChain) {

    companion object Key : CoroutineContext.Key<ResolvingChain>

    /** Whether [key] of [cache] is being resolved in this chain. */
    fun contains(cache: NullableCache<*, *>, key: Any): Boolean =
        generateSequence(this) { it.outer }.any { it.cache === cache && it.resolving == key }
}
