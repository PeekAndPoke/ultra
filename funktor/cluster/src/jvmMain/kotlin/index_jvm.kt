package io.peekandpoke.funktor.cluster

import io.ktor.server.application.ApplicationCall
import io.ktor.server.routing.RoutingContext
import io.peekandpoke.funktor.cluster.backgroundjobs.BackgroundJobs
import io.peekandpoke.funktor.cluster.backgroundjobs.example.ExampleBackgroundJobHandler01
import io.peekandpoke.funktor.cluster.backgroundjobs.example.ExampleBackgroundJobHandler02
import io.peekandpoke.funktor.cluster.backgroundjobs.karango.KarangoBackgroundJobsArchiveRepo
import io.peekandpoke.funktor.cluster.backgroundjobs.karango.KarangoBackgroundJobsQueueRepo
import io.peekandpoke.funktor.cluster.backgroundjobs.monko.MonkoBackgroundJobsArchiveRepo
import io.peekandpoke.funktor.cluster.backgroundjobs.monko.MonkoBackgroundJobsQueueRepo
import io.peekandpoke.funktor.cluster.backgroundjobs.workers.BackgroundJobsWorker
import io.peekandpoke.funktor.cluster.depot.keys.KarangoDepotKeyRepo
import io.peekandpoke.funktor.cluster.depot.keys.MonkoDepotKeyRepo
import io.peekandpoke.funktor.cluster.depot.keys.NoDepotKeyStore
import io.peekandpoke.funktor.cluster.depot.keys.VaultDepotKeyStore
import io.peekandpoke.funktor.cluster.locks.GlobalLocksProvider
import io.peekandpoke.funktor.cluster.locks.GlobalServerId
import io.peekandpoke.funktor.cluster.locks.GlobalServerList
import io.peekandpoke.funktor.cluster.locks.LocksFacade
import io.peekandpoke.funktor.cluster.locks.PrimitiveGlobalLocksProvider
import io.peekandpoke.funktor.cluster.locks.ServerBeaconRepository
import io.peekandpoke.funktor.cluster.locks.VaultGlobalLocksProvider
import io.peekandpoke.funktor.cluster.locks.cli.ReleaseLocksCliCommand
import io.peekandpoke.funktor.cluster.locks.karango.KarangoGlobalLocksRepo
import io.peekandpoke.funktor.cluster.locks.karango.KarangoServerBeaconRepo
import io.peekandpoke.funktor.cluster.locks.lifecycle.GlobalLocksCleanupOnAppStarting
import io.peekandpoke.funktor.cluster.locks.lifecycle.GlobalLocksCleanupOnAppStopped
import io.peekandpoke.funktor.cluster.locks.monko.MonkoGlobalLocksRepo
import io.peekandpoke.funktor.cluster.locks.monko.MonkoServerBeaconRepo
import io.peekandpoke.funktor.cluster.locks.workers.GlobalLocksCleanupWorker
import io.peekandpoke.funktor.cluster.locks.workers.ServerBeaconCleanupWorker
import io.peekandpoke.funktor.cluster.locks.workers.ServerBeaconUpdateWorker
import io.peekandpoke.funktor.cluster.storage.RandomCacheStorage
import io.peekandpoke.funktor.cluster.storage.RandomDataStorage
import io.peekandpoke.funktor.cluster.storage.StorageFacade
import io.peekandpoke.funktor.cluster.storage.example.RandomDataStorage_Example01
import io.peekandpoke.funktor.cluster.storage.fixtures.RandomCacheStorageFixtures
import io.peekandpoke.funktor.cluster.storage.fixtures.RandomDataStorageFixtures
import io.peekandpoke.funktor.cluster.storage.karango.KarangoRandomCacheRepository
import io.peekandpoke.funktor.cluster.storage.karango.KarangoRandomDataRepository
import io.peekandpoke.funktor.cluster.storage.monko.MonkoRandomCacheRepository
import io.peekandpoke.funktor.cluster.storage.monko.MonkoRandomDataRepository
import io.peekandpoke.funktor.cluster.vault.EnsureRepositoriesOnAppStarting
import io.peekandpoke.funktor.cluster.vault.ValidateRepositoryHooksOnAppStarting
import io.peekandpoke.funktor.cluster.workers.WorkersFacade
import io.peekandpoke.funktor.cluster.workers.fixtures.WorkerFixtures
import io.peekandpoke.funktor.cluster.workers.monko.MonkoWorkerHistoryRepo
import io.peekandpoke.funktor.cluster.workers.services.WorkerHistory
import io.peekandpoke.funktor.cluster.workers.services.WorkerRegistry
import io.peekandpoke.funktor.cluster.workers.services.WorkerTracker
import io.peekandpoke.funktor.cluster.workers.vault.KarangoWorkerHistoryRepo
import io.peekandpoke.funktor.core.kontainer
import io.peekandpoke.karango.vault.KarangoDriver
import io.peekandpoke.monko.MonkoDriver
import io.peekandpoke.ultra.depot.DepotFacade
import io.peekandpoke.ultra.depot.crypto.DepotKeyStore
import io.peekandpoke.ultra.kontainer.KontainerAware
import io.peekandpoke.ultra.kontainer.KontainerBuilder
import io.peekandpoke.ultra.kontainer.module
import io.peekandpoke.ultra.log.Log
import io.peekandpoke.ultra.vault.Database
import io.peekandpoke.ultra.vault.hooks.TimestampedHook
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Registers the Funktor cluster module in the kontainer. */
fun KontainerBuilder.funktorCluster(
    builder: FunktorClusterBuilder.() -> Unit = {},
) = module(Funktor_Cluster, builder)

/** Gets the [FunktorClusterFacade] from the kontainer. */
inline val KontainerAware.cluster: FunktorClusterFacade get() = kontainer.get()

/** Gets the [FunktorClusterFacade] from the kontainer. */
inline val ApplicationCall.cluster: FunktorClusterFacade get() = kontainer.cluster

/** Gets the [FunktorClusterFacade] from the kontainer. */
inline val RoutingContext.cluster: FunktorClusterFacade get() = call.cluster

/** Gets the [Database] from the kontainer. */
inline val KontainerAware.database: Database get() = kontainer.get(Database::class)

/** Gets the [Database] from the kontainer. */
inline val ApplicationCall.database: Database get() = kontainer.database

/** Gets the [Database] from the kontainer. */
inline val RoutingContext.database: Database get() = call.database

/**
 * Background workers kontainer module
 */
val Funktor_Cluster = module { builder: FunktorClusterBuilder.() -> Unit ->

    // The Facade for all essential services ////////////////////////////////////////
    singleton(FunktorClusterFacade::class)
    // Api facade
    singleton(FunktorClusterApiFeature::class)

    // //////////////////////////////////////////////////////////////////////////////
    // BackgroundJobs
    // //
    singleton(BackgroundJobs::class)
    singleton(BackgroundJobs.DataCodec::class)
    singleton(BackgroundJobs.Queue::class) { BackgroundJobs.Queue.Null() }
    singleton(BackgroundJobs.Archive::class) { BackgroundJobs.Archive.Null() }
    dynamic(BackgroundJobsWorker::class)
    // Examples
    dynamic(ExampleBackgroundJobHandler01::class)
    dynamic(ExampleBackgroundJobHandler02::class)

    // //////////////////////////////////////////////////////////////////////////////
    // Depot
    // //
    singleton(DepotFacade::class)
    // The keys of encrypting repositories; a database backend replaces it
    singleton(DepotKeyStore::class) { NoDepotKeyStore }

    /////////////////////////////////////////////////////////////////////////////////
    // Locks
    // //
    singleton(LocksFacade::class)
    singleton(GlobalServerId::class)
    singleton(GlobalServerList::class)
    dynamic(GlobalLocksProvider::class) { PrimitiveGlobalLocksProvider() }
    dynamic(ServerBeaconRepository::class) { ServerBeaconRepository.Null }
    // Application lifecycle
    dynamic(GlobalLocksCleanupOnAppStarting::class)
    dynamic(GlobalLocksCleanupOnAppStopped::class)
    // workers
    dynamic(ServerBeaconUpdateWorker::class)
    dynamic(ServerBeaconCleanupWorker::class)
    dynamic(GlobalLocksCleanupWorker::class)
    // Cli
    dynamic(ReleaseLocksCliCommand::class)

    // //////////////////////////////////////////////////////////////////////////////
    // Storage
    // //
    singleton(StorageFacade::class)

    // Random data storage
    singleton(RandomDataStorage::class)
    singleton(RandomDataStorage.Adapter::class) { RandomDataStorage.Adapter.Null }
    // Fixtures
    singleton(RandomDataStorageFixtures::class)
    // Examples
    singleton(RandomDataStorage_Example01::class)

    // Random Cache
    singleton(RandomCacheStorage::class)
    singleton(RandomCacheStorage.Adapter::class) { RandomCacheStorage.Adapter.Null }
    // Fixtures
    singleton(RandomCacheStorageFixtures::class)

    // //////////////////////////////////////////////////////////////////////////////
    // Vault
    // //
    // Runs first: a marker without its hook stops the app before any repository is touched (ULTRA-00103)
    singleton(ValidateRepositoryHooksOnAppStarting::class)
    singleton(EnsureRepositoriesOnAppStarting::class)

    // //////////////////////////////////////////////////////////////////////////////
    // Workers
    // //
    dynamic(WorkersFacade::class)
    singleton(WorkerRegistry::class)
    instance(WorkerTracker)
    singleton(WorkerHistory::class)
    singleton(WorkerHistory.Adapter::class) { WorkerHistory.Adapter.InMemory }

    // //////////////////////////////////////////////////////////////////////////////
    // Apply external configuration
    // //
    FunktorClusterBuilder(this).apply(builder)
}

/** DSL builder for configuring the Funktor cluster module (database backend, repo names, etc.). */
class FunktorClusterBuilder internal constructor(private val kontainer: KontainerBuilder) {

    /**
     * Configures all cluster subsystems to use ArangoDB via Karango.
     *
     * [ttl], [heartbeatInterval] and [maxHold] configure the global locks, see [VaultGlobalLocksProvider]. Keep
     * [heartbeatInterval] at `ttl / 3` or below: one failed or hung beat leaves a lock silent for about two intervals,
     * so above `ttl / 2` it loses a live lock.
     */
    fun useKarango(
        globalLockRepoName: String = "system_global_locks",
        serverBeaconRepoName: String = "system_server_beacons",
        workerHistoryRepoName: String = "system_worker_history",
        backgroundJobsQueueRepoName: String = "system_background_jobs_queue",
        backgroundJobsArchiveRepoName: String = "system_background_jobs_archive",
        storageRandomDataRepoName: String = "system_random_data",
        storageRandomCacheRepoName: String = "system_random_cache",
        depotKeysRepoName: String = "system_depot_keys",
        ttl: Duration = 60.seconds,
        heartbeatInterval: Duration = ttl / 3,
        maxHold: Duration? = null,
    ) {
        // Refused here, at configuration, rather than at the first lock
        VaultGlobalLocksProvider.validate(ttl = ttl, heartbeatInterval = heartbeatInterval, maxHold = maxHold)

        with(kontainer) {

            // ////////////////////////////////////////////////////////////////////////////////////////////////
            // Background Jobs
            // //

            // Job Queue //////////////////////////////////////////////////////////////////////////////////////
            singleton(KarangoBackgroundJobsQueueRepo::class) { driver: KarangoDriver ->
                KarangoBackgroundJobsQueueRepo(
                    driver = driver,
                    repoName = backgroundJobsQueueRepoName,
                )
            }

            singleton(KarangoBackgroundJobsQueueRepo.Fixtures::class)

            singleton(BackgroundJobs.Queue::class, BackgroundJobs.Queue.Vault::class)

            // Job Archive ////////////////////////////////////////////////////////////////////////////////////
            singleton(KarangoBackgroundJobsArchiveRepo::class) { driver: KarangoDriver ->
                KarangoBackgroundJobsArchiveRepo(
                    driver = driver,
                    repoName = backgroundJobsArchiveRepoName,
                )
            }

            singleton(KarangoBackgroundJobsArchiveRepo.Fixtures::class)

            singleton(BackgroundJobs.Archive::class, BackgroundJobs.Archive.Vault::class)

            // ////////////////////////////////////////////////////////////////////////////////////////////////
            // Global Locks
            // //

            singleton(KarangoGlobalLocksRepo::class) { driver: KarangoDriver ->
                KarangoGlobalLocksRepo(
                    driver = driver,
                    repoName = globalLockRepoName,
                )
            }

            singleton(KarangoGlobalLocksRepo.Fixtures::class)

            singleton(GlobalLocksProvider::class) { repository: KarangoGlobalLocksRepo, serverId: GlobalServerId, log: Log ->
                VaultGlobalLocksProvider(
                    repository = repository,
                    serverId = serverId,
                    retryDelayMs = 100,
                    ttl = ttl,
                    heartbeatInterval = heartbeatInterval,
                    maxHold = maxHold,
                    log = log,
                )
            }

            singleton(KarangoServerBeaconRepo::class) { driver: KarangoDriver ->
                KarangoServerBeaconRepo(
                    driver = driver,
                    repoName = serverBeaconRepoName,
                )
            }

            singleton(KarangoServerBeaconRepo.Fixtures::class)

            singleton(ServerBeaconRepository::class, ServerBeaconRepository.Vault::class)

            // /////////////////////////////////////////////////////////////////////////////////////////////////
            // Storage
            // //

            // Random data /////////////////////////////////////////////////////////////////////////////////////
            singleton(RandomDataStorage.Adapter.Vault.Repo::class) { driver: KarangoDriver, timestamped: TimestampedHook ->
                KarangoRandomDataRepository(
                    driver = driver,
                    repoName = storageRandomDataRepoName,
                    timestamped = timestamped,
                )
            }

            singleton(RandomDataStorage.Adapter::class, RandomDataStorage.Adapter.Vault::class)

            // Random cache ////////////////////////////////////////////////////////////////////////////////////
            singleton(RandomCacheStorage.Adapter.Vault.Repo::class) { driver: KarangoDriver, timestamped: TimestampedHook ->
                KarangoRandomCacheRepository(
                    driver = driver,
                    repoName = storageRandomCacheRepoName,
                    timestamped = timestamped,
                )
            }

            singleton(RandomCacheStorage.Adapter::class, RandomCacheStorage.Adapter.Vault::class)

            // /////////////////////////////////////////////////////////////////////////////////////////////////
            // Depot keys
            // //

            singleton(VaultDepotKeyStore.Repo::class) { driver: KarangoDriver ->
                KarangoDepotKeyRepo(driver = driver, repoName = depotKeysRepoName)
            }

            singleton(DepotKeyStore::class, VaultDepotKeyStore::class)

            // /////////////////////////////////////////////////////////////////////////////////////////////////
            // Workers
            // //

            singleton(WorkerHistory.Adapter.Vault.Repo::class) { driver: KarangoDriver ->
                KarangoWorkerHistoryRepo(driver = driver, repoName = workerHistoryRepoName)
            }

            singleton(WorkerFixtures::class)

            singleton(WorkerHistory.Adapter::class, WorkerHistory.Adapter.Vault::class)
        }
    }

    /**
     * Configures all cluster subsystems to use MongoDB via Monko.
     *
     * [ttl], [heartbeatInterval] and [maxHold] configure the global locks, see [VaultGlobalLocksProvider]. Keep
     * [heartbeatInterval] at `ttl / 3` or below: one failed or hung beat leaves a lock silent for about two intervals,
     * so above `ttl / 2` it loses a live lock.
     */
    fun useMonko(
        globalLockRepoName: String = "system_global_locks",
        serverBeaconRepoName: String = "system_server_beacons",
        workerHistoryRepoName: String = "system_worker_history",
        backgroundJobsQueueRepoName: String = "system_background_jobs_queue",
        backgroundJobsArchiveRepoName: String = "system_background_jobs_archive",
        storageRandomDataRepoName: String = "system_random_data",
        storageRandomCacheRepoName: String = "system_random_cache",
        depotKeysRepoName: String = "system_depot_keys",
        ttl: Duration = 60.seconds,
        heartbeatInterval: Duration = ttl / 3,
        maxHold: Duration? = null,
    ) {
        // Refused here, at configuration, rather than at the first lock
        VaultGlobalLocksProvider.validate(ttl = ttl, heartbeatInterval = heartbeatInterval, maxHold = maxHold)

        with(kontainer) {

            // ////////////////////////////////////////////////////////////////////////////////////////////////
            // Background Jobs
            // //

            // Job Queue //////////////////////////////////////////////////////////////////////////////////////
            singleton(MonkoBackgroundJobsQueueRepo::class) { driver: MonkoDriver ->
                MonkoBackgroundJobsQueueRepo(
                    driver = driver,
                    repoName = backgroundJobsQueueRepoName,
                )
            }

            singleton(MonkoBackgroundJobsQueueRepo.Fixtures::class)

            singleton(BackgroundJobs.Queue::class, BackgroundJobs.Queue.Vault::class)

            // Job Archive ////////////////////////////////////////////////////////////////////////////////////
            singleton(MonkoBackgroundJobsArchiveRepo::class) { driver: MonkoDriver ->
                MonkoBackgroundJobsArchiveRepo(
                    driver = driver,
                    repoName = backgroundJobsArchiveRepoName,
                )
            }

            singleton(MonkoBackgroundJobsArchiveRepo.Fixtures::class)

            singleton(BackgroundJobs.Archive::class, BackgroundJobs.Archive.Vault::class)

            // ////////////////////////////////////////////////////////////////////////////////////////////////
            // Global Locks
            // //

            singleton(MonkoGlobalLocksRepo::class) { driver: MonkoDriver ->
                MonkoGlobalLocksRepo(
                    driver = driver,
                    repoName = globalLockRepoName,
                )
            }

            singleton(MonkoGlobalLocksRepo.Fixtures::class)

            singleton(GlobalLocksProvider::class) { repository: MonkoGlobalLocksRepo, serverId: GlobalServerId, log: Log ->
                VaultGlobalLocksProvider(
                    repository = repository,
                    serverId = serverId,
                    retryDelayMs = 100,
                    ttl = ttl,
                    heartbeatInterval = heartbeatInterval,
                    maxHold = maxHold,
                    log = log,
                )
            }

            singleton(MonkoServerBeaconRepo::class) { driver: MonkoDriver ->
                MonkoServerBeaconRepo(
                    driver = driver,
                    repoName = serverBeaconRepoName,
                )
            }

            singleton(MonkoServerBeaconRepo.Fixtures::class)

            singleton(ServerBeaconRepository::class, ServerBeaconRepository.Vault::class)

            // /////////////////////////////////////////////////////////////////////////////////////////////////
            // Storage
            // //

            // Random data /////////////////////////////////////////////////////////////////////////////////////
            singleton(RandomDataStorage.Adapter.Vault.Repo::class) { driver: MonkoDriver, timestamped: TimestampedHook ->
                MonkoRandomDataRepository(
                    driver = driver,
                    repoName = storageRandomDataRepoName,
                    timestamped = timestamped,
                )
            }

            singleton(RandomDataStorage.Adapter::class, RandomDataStorage.Adapter.Vault::class)

            // Random cache ////////////////////////////////////////////////////////////////////////////////////
            singleton(RandomCacheStorage.Adapter.Vault.Repo::class) { driver: MonkoDriver, timestamped: TimestampedHook ->
                MonkoRandomCacheRepository(
                    driver = driver,
                    repoName = storageRandomCacheRepoName,
                    timestamped = timestamped,
                )
            }

            singleton(RandomCacheStorage.Adapter::class, RandomCacheStorage.Adapter.Vault::class)

            // /////////////////////////////////////////////////////////////////////////////////////////////////
            // Depot keys
            // //

            singleton(VaultDepotKeyStore.Repo::class) { driver: MonkoDriver ->
                MonkoDepotKeyRepo(driver = driver, repoName = depotKeysRepoName)
            }

            singleton(DepotKeyStore::class, VaultDepotKeyStore::class)

            // /////////////////////////////////////////////////////////////////////////////////////////////////
            // Workers
            // //

            singleton(WorkerHistory.Adapter.Vault.Repo::class) { driver: MonkoDriver ->
                MonkoWorkerHistoryRepo(driver = driver, repoName = workerHistoryRepoName)
            }

            singleton(WorkerFixtures::class)

            singleton(WorkerHistory.Adapter::class, WorkerHistory.Adapter.Vault::class)
        }
    }
}
