package io.peekandpoke.ultra.cache

import io.kotest.assertions.nondeterministic.eventually
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.peekandpoke.ultra.common.RunSync
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

/**
 * A background refresh is no access (ULTRA-00321): it renews neither `expireAfterAccess` nor the LRU
 * position of `maxEntries` / `maxMemoryUsage`. It is a write: it renews `expireAfterWrite` and the
 * refresh's own hard TTL, is sized anew, and counts as a put in the statistics.
 *
 * The caches run on a [TestTimeSource]: TTLs pass only when a test moves the time on, and each test waits
 * for a refresh to land and for the loop to see it before it moves the time again. A refresh is read-triggered
 * (ULTRA-00365), so each starts with a read; where the read and the refresh's write must fall at different times,
 * the loader is held by a gate until the test has moved the time on.
 */
class FastCacheRefreshIsNoAccessSpec : StringSpec() {

    /** Loads "<key>-r<n>", n counting that key's loads; a key in [gated] waits for [open] (never opened: hangs). */
    private class Loader(gated: Set<String> = emptySet()) {
        private val lock = Any()
        private val counts = mutableMapOf<String, Int>()
        private val gates = gated.associateWith { CompletableDeferred<Unit>() }

        /** Lets the held load of [key] return. */
        fun open(key: String) {
            gates.getValue(key).complete(Unit)
        }

        suspend fun load(key: String): String {
            gates[key]?.await()

            val n = RunSync(lock) { ((counts[key] ?: 0) + 1).also { counts[key] = it } }

            return "$key-r$n"
        }
    }

    /** Each cache in a scope of its own, cancelled at the end, so a hanging loader does not outlive its test. */
    private val scopes = mutableListOf<CoroutineScope>()

    private fun newScope(dispatcher: CoroutineDispatcher = Dispatchers.Default) =
        CoroutineScope(dispatcher + SupervisorJob()).also { scopes.add(it) }

    /** Waits until [key] holds [value] in [cache], then lets the loop (20 ms) see that write in a few passes. */
    private suspend fun landed(cache: FastCache<String, String>, key: String, value: String) {
        // entries records no action: looking does not access the key
        eventually(3.seconds) { cache.entries[key] shouldBe value }
        delay(100.milliseconds)
    }

    /** A cache on [time] with a 20 ms loop: [configure] adds the behaviours. */
    private fun rig(
        time: TestTimeSource,
        configure: FastCache.Builder<String, String>.() -> Unit,
    ) = fastCache(scope = newScope(), loopDelay = 20.milliseconds) {
        timeSource(time)
        configure()
    }

    private val step: Duration = 150.milliseconds

    /** A draining cache on [time] in [scope], the refresh to drive by hand, and the [ActionTap] showing drains. */
    private class SpareRig(time: TestTimeSource, scope: CoroutineScope) {
        val tap = ActionTap<String, String>()
        val cache = fastCache<String, String>(
            scope = scope,
            loopDelay = 300.milliseconds,
        ) {
            timeSource(time)
            addBehaviour(tap)
        }
        val refresh = FastCache.RefreshAfterWriteBehaviour<String, String>(100.milliseconds) { "loaded" }

        /** Puts "a", waits for the loop to drain it, and lets [refresh] and [behaviour] see that put. */
        suspend fun putAndSee(behaviour: FastCache.Behaviour<String, String>) {
            cache.put("a", "old")
            eventually(3.seconds) { tap.actions.size shouldBe 1 }

            val batch = FastCache.ActionUpdates(tap.takeNew())
            refresh.process(cache, batch)
            behaviour.process(cache, batch)
        }

        /** Lets [refresh] see a read of the stale "a" and write "loaded" to it: pending, the loop has not drained it. */
        fun refreshLandsPending() {
            refresh.process(cache, FastCache.ActionUpdates(listOf(FastCache.ReadAction("a", "old"))))
            cache.entries shouldBe mapOf("a" to "loaded")
        }
    }

    init {
        timeout = TEST_TIMEOUT_MS

        afterTest {
            scopes.forEach { it.cancel() }
            scopes.clear()
        }

        "expireAfterAccess: a key not read again after its refresh expires, a read one stays" {
            val time = TestTimeSource()
            val loader = Loader(gated = setOf("a", "b"))
            val cache = rig(time) {
                expireAfterAccess(500.milliseconds)
                refreshAfterWrite(100.milliseconds) { loader.load(it) }
            }

            cache.put("a", "a0")
            cache.put("b", "b0")
            delay(100.milliseconds)

            // 150 ms: both read stale, both refreshes start and are held
            time += step
            cache.get("a")
            cache.get("b")
            delay(100.milliseconds)

            // 450 ms: the refresh of "a" lands; "a" is not read again, "b" is
            time += 300.milliseconds
            loader.open("a")
            landed(cache, "a", "a-r1")
            cache.get("b")
            delay(100.milliseconds)

            // 700 ms: past the access TTL of "a" (read at 150 ms), not of "b" (read at 450 ms)
            time += 250.milliseconds
            eventually(3.seconds) { cache.keys shouldBe setOf("b") }
        }

        "maxEntries: a refreshed key is evicted before one read after it" {
            val time = TestTimeSource()
            val loader = Loader(gated = setOf("a", "b"))
            val cache = rig(time) {
                maxEntries(2)
                refreshAfterWrite(100.milliseconds) { loader.load(it) }
            }

            cache.put("a", "a0")
            cache.put("b", "b0")
            delay(100.milliseconds)

            // 150 ms: "a" read stale, its refresh starts and is held
            time += step
            cache.get("a")
            delay(100.milliseconds)

            // 200 ms: "b" read, now the most recently accessed (its refresh is never let return)
            time += 50.milliseconds
            cache.get("b")
            delay(100.milliseconds)

            // 250 ms: the refresh of "a" lands; "a" (read at 150 ms) stays the least recently accessed
            time += 50.milliseconds
            loader.open("a")
            landed(cache, "a", "a-r1")

            cache.put("c", "c0")
            eventually(3.seconds) { cache.keys shouldBe setOf("b", "c") }
        }

        "maxMemoryUsage: a refreshed key is evicted before one read after it" {
            val time = TestTimeSource()
            val loader = Loader(gated = setOf("a", "b"))
            val cache = rig(time) {
                // 10 per key and per value: an entry is 20, two fit into 50, three do not
                maxMemoryUsage(50L, ObjectSizeEstimator { 10L })
                refreshAfterWrite(100.milliseconds) { loader.load(it) }
            }

            cache.put("a", "a0")
            cache.put("b", "b0")
            delay(100.milliseconds)

            // 150 ms: "a" read stale, its refresh starts and is held
            time += step
            cache.get("a")
            delay(100.milliseconds)

            // 200 ms: "b" read, now the most recently accessed (its refresh is never let return)
            time += 50.milliseconds
            cache.get("b")
            delay(100.milliseconds)

            // 250 ms: the refresh of "a" lands; "a" (read at 150 ms) stays the least recently accessed
            time += 50.milliseconds
            loader.open("a")
            landed(cache, "a", "a-r1")

            cache.put("c", "c0")
            eventually(3.seconds) { cache.keys shouldBe setOf("b", "c") }
        }

        "maxMemoryUsage: a refreshed key keeps its place among keys accessed in the same pass" {
            val time = TestTimeSource()
            val loader = Loader(gated = setOf("a", "b"))
            val cache = rig(time) {
                maxMemoryUsage(50L, ObjectSizeEstimator { 10L })
                refreshAfterWrite(100.milliseconds) { loader.load(it) }
            }

            cache.put("a", "a0")
            cache.put("b", "b0")
            delay(100.milliseconds)

            // both read at 150 ms: the same stamp, "a" older by arrival
            time += step
            cache.get("a")
            cache.get("b")
            delay(100.milliseconds)

            // re-tracked with its new size at the same time, "a" must not move behind "b"
            loader.open("a")
            landed(cache, "a", "a-r1")

            cache.put("c", "c0")
            eventually(3.seconds) { cache.keys shouldBe setOf("b", "c") }
        }

        "maxMemoryUsage: a refreshed value is sized anew" {
            val time = TestTimeSource()
            val loader = Loader()
            val memory = FastCache.MaxMemoryUsageBehaviour<String, String>(
                maxMemorySize = 1_000L,
                estimator = ObjectSizeEstimator { (it as String).length.toLong() },
            )
            val cache = rig(time) {
                addBehaviour(memory)
                refreshAfterWrite(100.milliseconds) { loader.load(it) }
            }

            // "a" + "x": 2
            cache.put("a", "x")
            eventually(3.seconds) { memory.totalSize shouldBe 2L }

            // "a" + "a-r1": 5
            time += step
            cache.get("a")
            landed(cache, "a", "a-r1")
            eventually(3.seconds) { memory.totalSize shouldBe 5L }

            keepReachable(cache)
        }

        "expireAfterWrite: a key that keeps refreshing does not expire by its write time" {
            val time = TestTimeSource()
            val loader = Loader()
            val cache = rig(time) {
                expireAfterWrite(250.milliseconds)
                refreshAfterWrite(100.milliseconds) { loader.load(it) }
            }

            cache.put("a", "a0")
            delay(100.milliseconds)

            // Each refresh (a read does not renew a write TTL) lands 150 ms after the last write: without its
            // renewal, gone at 300 ms
            for (n in 1..4) {
                time += step
                cache.get("a")
                landed(cache, "a", "a-r$n")
            }

            cache.keys shouldBe setOf("a")
        }

        "refreshAfterWrite: a key that keeps refreshing does not reach its hard TTL" {
            val time = TestTimeSource()
            val loader = Loader()
            val cache = rig(time) {
                refreshAfterWrite(100.milliseconds, hardTtl = 250.milliseconds) { loader.load(it) }
            }

            cache.put("a", "a0")
            delay(100.milliseconds)

            for (n in 1..4) {
                time += step
                cache.get("a")
                landed(cache, "a", "a-r$n")
            }

            cache.keys shouldBe setOf("a")
        }

        "statistics: a refresh counts as a put, not as a hit" {
            val time = TestTimeSource()
            val loader = Loader()
            lateinit var stats: FastCache.StatisticsBehaviour<String, String>
            val cache = rig(time) {
                stats = statistics()
                refreshAfterWrite(100.milliseconds) { loader.load(it) }
            }

            cache.put("a", "a0")
            delay(100.milliseconds)

            time += step
            cache.get("a")
            landed(cache, "a", "a-r1")

            // the put and the refresh; the one hit is the read
            stats.snapshot().let {
                it.putCount shouldBe 2L
                it.hitCount shouldBe 1L
                it.missCount shouldBe 0L
            }

            keepReachable(cache)
        }

        // Sparing: removeSilently spares a key touched after the batch its caller decided on. A refresh
        // write pending then is no access, so it does not spare an expiry by access; it is a write, so
        // it spares an expiry by write as a pending put does. The behaviours are driven by hand against a
        // cache whose loop only drains, every 300 ms, on Dispatchers.Unconfined: a refresh launched by
        // hand runs inline and its write lands before the next line.

        "expireAfterAccess: a pending refresh write does not spare an expired entry" {
            val time = TestTimeSource()
            val rig = SpareRig(time, newScope(Dispatchers.Unconfined))
            val access = FastCache.ExpireAfterAccessBehaviour<String, String>(100.milliseconds)

            rig.putAndSee(access)
            time += step
            rig.refreshLandsPending()

            access.process(rig.cache, FastCache.ActionUpdates(emptyList()))

            rig.cache.keys shouldBe emptySet()
        }

        "expireAfterWrite: a pending refresh write spares the entry, as a pending put does" {
            val time = TestTimeSource()
            val rig = SpareRig(time, newScope(Dispatchers.Unconfined))
            val write = FastCache.ExpireAfterWriteBehaviour<String, String>(100.milliseconds)

            rig.putAndSee(write)
            time += step
            rig.refreshLandsPending()

            write.process(rig.cache, FastCache.ActionUpdates(emptyList()))

            rig.cache.entries shouldBe mapOf("a" to "loaded")
        }
    }
}
