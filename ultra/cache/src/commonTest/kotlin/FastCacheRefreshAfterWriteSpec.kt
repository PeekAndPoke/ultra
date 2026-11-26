package io.peekandpoke.ultra.cache

import io.kotest.assertions.nondeterministic.eventually
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class FastCacheRefreshAfterWriteSpec : StringSpec() {

    init {
        timeout = TEST_TIMEOUT_MS

        "stale entry is refreshed after ttl" {
            var loadCount = 0

            val cache = fastCache<String, String> {
                refreshAfterWrite(ttl = 300.milliseconds) { key ->
                    loadCount++
                    "$key-refreshed-$loadCount"
                }
            }

            cache.put("a", "initial")

            // Past the refresh TTL: the read returns the stale value and triggers the reload
            delay(400.milliseconds)
            cache.get("a") shouldBe "initial"

            eventually(3.seconds) { cache.get("a") shouldBe "a-refreshed-1" }
            loadCount shouldBe 1
        }

        "stale value is served during refresh" {
            val cache = fastCache<String, String> {
                refreshAfterWrite(ttl = 200.milliseconds) { key ->
                    // Simulate slow loader
                    delay(500.milliseconds)
                    "$key-new"
                }
            }

            cache.put("a", "old")

            // Past the refresh TTL: this read triggers the slow reload
            delay(300.milliseconds)
            cache.get("a") shouldBe "old"

            // the loader still runs: the stale value is served
            delay(200.milliseconds)
            cache.get("a") shouldBe "old"

            eventually(3.seconds) { cache.get("a") shouldBe "a-new" }
        }

        "only one refresh per key at a time" {
            var loadCount = 0

            val cache = fastCache<String, String>(loopDelay = 50.milliseconds) {
                refreshAfterWrite(ttl = 200.milliseconds) { key ->
                    loadCount++
                    delay(300.milliseconds)
                    "$key-v$loadCount"
                }
            }

            cache.put("a", "initial")
            delay(250.milliseconds)

            // read in every pass from here: each read of the stale key would trigger a load
            val reads = cache.scope.launch {
                while (true) {
                    cache.get("a")
                    delay(20.milliseconds)
                }
            }

            eventually(3.seconds) {
                (loadCount >= 1) shouldBe true
            }

            // A second load cannot rightly start before the first has put its value (300 ms of
            // loading) and that value has gone stale (200 ms). Without the deduplication it starts on
            // the next loop pass, 50 ms later. This window covers several passes and neither of those.
            delay(250.milliseconds)
            reads.cancel()

            loadCount shouldBe 1

            keepReachable(cache)
        }

        "hard ttl evicts even during refresh" {
            val cache = fastCache<String, String> {
                refreshAfterWrite(
                    ttl = 200.milliseconds,
                    hardTtl = 400.milliseconds,
                ) { key ->
                    // Very slow loader — won't complete before hard TTL
                    delay(2_000.milliseconds)
                    "$key-new"
                }
            }

            cache.put("a", "old")

            // stale, not hard-expired yet: this read starts the slow refresh
            delay(250.milliseconds)
            cache.get("a") shouldBe "old"

            // Wait past hard TTL
            delay(450.milliseconds)

            // Entry should be evicted
            cache.get("a") shouldBe null
            cache.keys.shouldBeEmpty()
        }

        "a failed refresh is retried on the next read" {
            var attempt = 0

            val cache = fastCache<String, String>(loopDelay = 50.milliseconds) {
                refreshAfterWrite(ttl = 200.milliseconds) { key ->
                    attempt++
                    if (attempt == 1) {
                        error("first attempt fails")
                    }
                    "$key-refreshed"
                }
            }

            cache.put("a", "initial")
            delay(300.milliseconds)

            // the first read triggers the failing attempt, a read after it the next one
            cache.get("a") shouldBe "initial"
            eventually(3.seconds) { attempt shouldBe 1 }
            delay(100.milliseconds)
            cache.get("a") shouldBe "initial"

            eventually(3.seconds) { cache.get("a") shouldBe "a-refreshed" }
            attempt shouldBe 2
        }
    }
}
