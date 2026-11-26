package io.peekandpoke.ultra.cache

import io.kotest.assertions.nondeterministic.eventually
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.peekandpoke.ultra.common.RunSync
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlin.concurrent.Volatile
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

/**
 * `refreshAfterWrite` is read-triggered, like Caffeine (ULTRA-00365): only a caller's `get` or `getOrPut` hit on a
 * stale entry starts a refresh, on the loop's next pass, while the read returns the stale value. `has()` triggers
 * nothing, a failed load is retried on the next read, and the hard TTL bounds keys nobody reads.
 *
 * The caches run on a [TestTimeSource] (refresh TTL 100 ms): an entry goes stale only when a test moves the time on.
 * A "quiet" wait lets real time pass over many loop passes (20 ms) without moving the cache's time.
 */
class FastCacheReadTriggeredRefreshSpec : StringSpec() {

    /** Loads "<key>-r<n>", n counting that key's loads; fails while [failing]. */
    private class Loader {
        private val lock = Any()
        private val counts = mutableMapOf<String, Int>()

        @Volatile
        var failing = false

        fun loads(key: String): Int = RunSync(lock) { counts[key] ?: 0 }

        fun load(key: String): String {
            val n = RunSync(lock) { ((counts[key] ?: 0) + 1).also { counts[key] = it } }

            if (failing) error("load failed")

            return "$key-r$n"
        }
    }

    private val scopes = mutableListOf<CoroutineScope>()

    /** A cache on [time] with a 20 ms loop and a refresh TTL of 100 ms, in a scope cancelled after the test. */
    private fun rig(time: TestTimeSource, loader: Loader, hardTtl: Duration? = null) =
        fastCache<String, String>(
            scope = CoroutineScope(Dispatchers.Default + SupervisorJob()).also { scopes.add(it) },
            loopDelay = 20.milliseconds,
        ) {
            timeSource(time)
            refreshAfterWrite(100.milliseconds, hardTtl = hardTtl) { loader.load(it) }
        }

    /** Many loop passes, the cache's time standing still. */
    private suspend fun quiet() = delay(200.milliseconds)

    init {
        timeout = TEST_TIMEOUT_MS

        afterTest {
            scopes.forEach { it.cancel() }
            scopes.clear()
        }

        "a stale key nobody reads is never reloaded" {
            val time = TestTimeSource()
            val loader = Loader()
            val cache = rig(time, loader)

            cache.put("a", "a0")
            quiet()

            time += 150.milliseconds
            quiet()

            loader.loads("a") shouldBe 0
            // no hardTtl: the stale value stays
            cache.entries shouldBe mapOf("a" to "a0")
        }

        "a get of a stale key returns the stale value, and the reload follows" {
            val time = TestTimeSource()
            val loader = Loader()
            val cache = rig(time, loader)

            cache.put("a", "a0")
            quiet()
            time += 150.milliseconds
            quiet()
            loader.loads("a") shouldBe 0

            cache.get("a") shouldBe "a0"

            eventually(3.seconds) { cache.entries["a"] shouldBe "a-r1" }
            loader.loads("a") shouldBe 1
        }

        "has() triggers no refresh" {
            val time = TestTimeSource()
            val loader = Loader()
            val cache = rig(time, loader)

            cache.put("a", "a0")
            quiet()
            time += 150.milliseconds

            repeat(10) {
                cache.has("a") shouldBe true
                delay(20.milliseconds)
            }
            quiet()

            loader.loads("a") shouldBe 0
            cache.entries shouldBe mapOf("a" to "a0")
        }

        "a getOrPut hit on a stale key triggers the refresh" {
            val time = TestTimeSource()
            val loader = Loader()
            val cache = rig(time, loader)

            cache.put("a", "a0")
            quiet()
            time += 150.milliseconds
            quiet()
            loader.loads("a") shouldBe 0

            cache.getOrPut("a") { "produced" } shouldBe "a0"

            eventually(3.seconds) { cache.entries["a"] shouldBe "a-r1" }
        }

        "a miss refreshes nothing, and a value getOrPut produced is not reloaded unread" {
            val time = TestTimeSource()
            val loader = Loader()
            val cache = rig(time, loader)

            cache.get("x") shouldBe null
            cache.getOrPut("y") { "produced" } shouldBe "produced"
            quiet()

            time += 150.milliseconds
            cache.get("x") shouldBe null
            quiet()

            loader.loads("x") shouldBe 0
            loader.loads("y") shouldBe 0
            cache.entries shouldBe mapOf("y" to "produced")
        }

        "reads while a refresh is in flight start no second load" {
            val time = TestTimeSource()
            val gate = CompletableDeferred<Unit>()
            val lock = Any()
            var loads = 0
            val cache = fastCache<String, String>(
                scope = CoroutineScope(Dispatchers.Default + SupervisorJob()).also { scopes.add(it) },
                loopDelay = 20.milliseconds,
            ) {
                timeSource(time)
                refreshAfterWrite(100.milliseconds) {
                    RunSync(lock) { loads++ }
                    gate.await()
                    "loaded"
                }
            }

            cache.put("a", "a0")
            quiet()
            time += 150.milliseconds

            cache.get("a")
            eventually(3.seconds) { RunSync(lock) { loads } shouldBe 1 }

            // the key is claimed: reads in many passes start nothing more
            repeat(10) {
                cache.get("a") shouldBe "a0"
                delay(20.milliseconds)
            }
            RunSync(lock) { loads } shouldBe 1

            gate.complete(Unit)
            eventually(3.seconds) { cache.entries["a"] shouldBe "loaded" }
        }

        "a failed load is retried on the next read, not on every pass" {
            val time = TestTimeSource()
            val loader = Loader().apply { failing = true }
            val cache = rig(time, loader)

            cache.put("a", "a0")
            quiet()
            time += 150.milliseconds

            cache.get("a") shouldBe "a0"
            eventually(3.seconds) { loader.loads("a") shouldBe 1 }
            quiet()

            // no read since the failure: no second attempt
            loader.loads("a") shouldBe 1
            cache.entries shouldBe mapOf("a" to "a0")

            loader.failing = false
            cache.get("a") shouldBe "a0"

            eventually(3.seconds) { cache.entries["a"] shouldBe "a-r2" }
        }

        "the hard TTL evicts a key nobody reads" {
            val time = TestTimeSource()
            val loader = Loader()
            val cache = rig(time, loader, hardTtl = 250.milliseconds)

            cache.put("a", "a0")
            quiet()

            // stale, then past the hard TTL of its only write
            time += 150.milliseconds
            quiet()
            time += 150.milliseconds

            eventually(3.seconds) { cache.keys shouldBe emptySet() }
            loader.loads("a") shouldBe 0
        }
    }
}
