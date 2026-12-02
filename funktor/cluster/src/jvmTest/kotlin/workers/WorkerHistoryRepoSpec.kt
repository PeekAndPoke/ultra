package io.peekandpoke.funktor.cluster.workers

import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.shouldBe
import io.peekandpoke.funktor.cluster.funktorCluster
import io.peekandpoke.funktor.cluster.workers.domain.WorkerRun
import io.peekandpoke.funktor.cluster.workers.services.WorkerHistory
import io.peekandpoke.funktor.cluster.workers.vault.VaultWorkerRun
import io.peekandpoke.funktor.core.broker.funktorBroker
import io.peekandpoke.funktor.core.config.AppConfig
import io.peekandpoke.funktor.core.funktorCore
import io.peekandpoke.funktor.core.model.AppInfo
import io.peekandpoke.funktor.core.model.default
import io.peekandpoke.funktor.inspect.cluster.workers.api.WorkerModel
import io.peekandpoke.funktor.rest.funktorRest
import io.peekandpoke.karango.config.ArangoDbConfig
import io.peekandpoke.karango.karango
import io.peekandpoke.monko.MongoDbConfig
import io.peekandpoke.monko.monko
import io.peekandpoke.ultra.kontainer.Kontainer
import io.peekandpoke.ultra.kontainer.kontainer
import io.peekandpoke.ultra.security.user.UserProvider
import io.peekandpoke.ultra.vault.Database
import kotlinx.coroutines.runBlocking

/**
 * The worker history repositories on both backends. On Monko a run's key is the hex of a generated ObjectId, so the
 * runs to keep are matched in every `_id` form (ULTRA-00376).
 */
class WorkerHistoryRepoSpec : FreeSpec() {

    private fun createKontainer(monko: Boolean): Kontainer = runBlocking {
        val config = AppConfig.empty

        kontainer {
            funktorCore(config, AppInfo.default())
            funktorBroker()
            funktorRest(config)

            if (monko) {
                funktorCluster { useMonko() }
                monko(config = MongoDbConfig.forUnitTests)
            } else {
                funktorCluster { useKarango() }
                karango(config = ArangoDbConfig.forUnitTests)
            }
        }.create {
            with { UserProvider.anonymous }
        }.also {
            it.use(Database::class) { ensureRepositories() }
        }
    }

    private fun run(workerId: String, endTs: Long, success: Boolean) = VaultWorkerRun(
        run = WorkerRun(
            workerId = workerId,
            serverId = "server",
            beginTs = endTs - 10,
            endTs = endTs,
            result = if (success) WorkerModel.Run.Result.Success else WorkerModel.Run.Result.Failure("failed", ""),
        )
    )

    init {
        for (backend in listOf("Monko", "Karango")) {
            "$backend: removeAllButLastSuccessful keeps the newest successful runs and every failed one" {
                val repo = createKontainer(monko = backend == "Monko").get(WorkerHistory.Adapter.Vault.Repo::class)
                repo.removeAll()

                listOf(100L, 200L, 300L, 400L).forEach { repo.insert(run("worker", endTs = it, success = true)) }
                repo.insert(run("worker", endTs = 50, success = false))
                repo.insert(run("other", endTs = 10, success = true))

                repo.removeAllButLastSuccessful(workerId = "worker", limit = 2) shouldBe 2

                repo.getHistoryByWorker(workerId = "worker", limit = 10).toList()
                    .map { it.resolve().run.endTs to it.resolve().status } shouldBe listOf(
                    400L to VaultWorkerRun.Status.Success,
                    300L to VaultWorkerRun.Status.Success,
                    50L to VaultWorkerRun.Status.Failure,
                )
                repo.getHistoryByWorker(workerId = "other", limit = 10).toList().size shouldBe 1
            }
        }
    }
}
