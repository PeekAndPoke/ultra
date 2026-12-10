package io.peekandpoke.funktor

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.peekandpoke.funktor.cluster.FunktorClusterBuilder
import io.peekandpoke.funktor.cluster.locks.GlobalLocksProvider
import io.peekandpoke.funktor.cluster.locks.VaultGlobalLocksProvider
import io.peekandpoke.funktor.cluster.locks.karango.KarangoGlobalLocksRepo
import io.peekandpoke.funktor.cluster.locks.monko.MonkoGlobalLocksRepo
import io.peekandpoke.funktor.core.App
import io.peekandpoke.funktor.core.AppKontainers
import io.peekandpoke.funktor.core.config.ktor.KtorConfig
import io.peekandpoke.funktor.core.funktorApp
import io.peekandpoke.funktor.insights.InsightsFileRepository
import io.peekandpoke.funktor.insights.InsightsRepository
import io.peekandpoke.funktor.testing.AppSpec
import io.peekandpoke.karango.config.ArangoDbConfig
import io.peekandpoke.karango.karango
import io.peekandpoke.monko.MongoDbConfig
import io.peekandpoke.monko.monko
import io.peekandpoke.ultra.kontainer.kontainer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlin.reflect.KClass
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

private val e2eTtl = 1.seconds
private val e2eHeartbeat = 200.milliseconds
private val e2eMaxHold = 2.seconds

/** The default test setup, with the global locks configured through [cluster]. */
private fun createLocksBlueprint(config: FunktorAllTestConfig, cluster: FunktorClusterBuilder.() -> Unit) = kontainer {
    funktor(
        config = config,
        rest = { jwt() },
        logging = { useKarango() },
        cluster = cluster,
        messaging = { useKarango() },
        saas = { useKarango() },
        auth = { useKarango() },
    )

    karango(config = ArangoDbConfig.forUnitTests)
    monko(config = MongoDbConfig.forUnitTests)

    dynamic(InsightsRepository::class) { InsightsFileRepository(insightsDepotDir) }

    module(TestUserModule)
}

/** Only the cluster module, for checks made while the blueprint is built. */
private fun createClusterOnlyBlueprint(config: FunktorAllTestConfig, cluster: FunktorClusterBuilder.() -> Unit) =
    kontainer { funktor(config = config, cluster = cluster) }

private val karangoMaxHoldApp = funktorApp<FunktorAllTestConfig>(
    kontainers = { config ->
        AppKontainers(
            createLocksBlueprint(config) {
                useKarango(ttl = e2eTtl, heartbeatInterval = e2eHeartbeat, maxHold = e2eMaxHold)
            }
        )
    },
)

private val monkoMaxHoldApp = funktorApp<FunktorAllTestConfig>(
    kontainers = { config ->
        AppKontainers(
            createLocksBlueprint(config) {
                useMonko(ttl = e2eTtl, heartbeatInterval = e2eHeartbeat, maxHold = e2eMaxHold)
            }
        )
    },
)

/** maxHold, ttl and heartbeatInterval through `useKarango` (ULTRA-00224). */
class KarangoGlobalLocksMaxHoldE2eSpec : GlobalLocksMaxHoldE2eSpec(karangoMaxHoldApp, KarangoGlobalLocksRepo::class)

/** maxHold, ttl and heartbeatInterval through `useMonko` (ULTRA-00224). */
class MonkoGlobalLocksMaxHoldE2eSpec : GlobalLocksMaxHoldE2eSpec(monkoMaxHoldApp, MonkoGlobalLocksRepo::class)

/** End-to-end: the lock settings of the cluster builder reach the app's [GlobalLocksProvider] and take effect. */
abstract class GlobalLocksMaxHoldE2eSpec(
    app: App.Definition<FunktorAllTestConfig>,
    private val backend: KClass<out VaultGlobalLocksProvider.Repo>,
) : AppSpec<FunktorAllTestConfig>(app) {

    private val locks by service(GlobalLocksProvider::class)

    init {
        "The builder's ttl, heartbeatInterval and maxHold reach the provider" {
            apiApp {
                val provider = locks.shouldBeInstanceOf<VaultGlobalLocksProvider>()

                provider.repository::class shouldBe backend
                provider.ttl shouldBe e2eTtl
                provider.heartbeatInterval shouldBe e2eHeartbeat
                provider.maxHold shouldBe e2eMaxHold
            }
        }

        "A lock held beyond maxHold dies after the ttl and a contender acquires it while the holder still runs" {
            val key = "e2e-max-hold-lock"

            // The first request starts the app, whose start releases every lock this server holds: take it after.
            apiApp { }

            val holding = CompletableDeferred<Unit>()
            val done = CompletableDeferred<Unit>()

            coroutineScope {
                val holder = async {
                    locks.lock(key, timeout = 5.seconds) { holding.complete(Unit); done.await() }
                }

                holding.await()
                val start = TimeSource.Monotonic.markNow()

                // Without maxHold the beating holder would keep the lock for good and this would time out
                locks.lock(key, timeout = 10.seconds) { "acquired" } shouldBe "acquired"

                // A slow last beat moves the death earlier, so the lower bound is maxHold itself (the beat-by-beat
                // window is pinned in the provider specs); the upper bound fails a late cap
                val waited = start.elapsedNow()
                waited shouldBeGreaterThan e2eMaxHold
                waited shouldBeLessThan e2eMaxHold + e2eTtl + 1500.milliseconds
                holder.isActive shouldBe true

                done.complete(Unit)
                holder.await()
            }
        }
    }
}

/** The builders refuse invalid lock settings while the blueprint is built; no app, no database. */
class GlobalLocksBuilderValidationSpec : StringSpec({

    // Only the cluster: refused before any other module is reached
    val config = FunktorAllTestConfig(ktor = KtorConfig())

    "useKarango and useMonko refuse a maxHold that is not longer than the ttl" {
        shouldThrow<IllegalArgumentException> {
            createClusterOnlyBlueprint(config) { useKarango(ttl = 60.seconds, maxHold = 60.seconds) }
        }.message shouldBe "maxHold (1m) must be longer than ttl (1m)"

        shouldThrow<IllegalArgumentException> {
            createClusterOnlyBlueprint(config) { useMonko(ttl = 60.seconds, maxHold = 30.seconds) }
        }.message shouldBe "maxHold (30s) must be longer than ttl (1m)"
    }

    "useKarango and useMonko refuse a heartbeatInterval that is not positive and shorter than the ttl" {
        shouldThrow<IllegalArgumentException> {
            createClusterOnlyBlueprint(config) { useKarango(ttl = 60.seconds, heartbeatInterval = 60.seconds) }
        }.message shouldBe "heartbeatInterval (1m) must be positive and shorter than ttl (1m)"

        shouldThrow<IllegalArgumentException> {
            createClusterOnlyBlueprint(config) { useMonko(ttl = 60.seconds, heartbeatInterval = Duration.ZERO) }
        }.message shouldBe "heartbeatInterval (0s) must be positive and shorter than ttl (1m)"
    }
})
