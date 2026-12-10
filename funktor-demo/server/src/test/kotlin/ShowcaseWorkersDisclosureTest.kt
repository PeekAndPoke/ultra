package io.peekandpoke.funktor.demo.server

import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.peekandpoke.funktor.cluster.workers.domain.WorkerRun
import io.peekandpoke.funktor.cluster.workers.services.WorkerHistory
import io.peekandpoke.funktor.cluster.workers.services.WorkerRegistry
import io.peekandpoke.funktor.cluster.workers.vault.VaultWorkerRun
import io.peekandpoke.funktor.demo.common.showcase.WorkerInfo
import io.peekandpoke.funktor.demo.server.api.showcase.ShowcaseApiFeature
import io.peekandpoke.funktor.inspect.cluster.workers.api.WorkerModel
import io.peekandpoke.funktor.testing.AppSpec
import java.util.UUID

/** The public workers showcase names a failed run, never its text: worker failures carry internals (ULTRA-00055). */
class ShowcaseWorkersDisclosureTest : AppSpec<FunktorDemoConfig>(testApp) {

    private val api by service(ShowcaseApiFeature::class)
    private val registry by service(WorkerRegistry::class)
    private val runs by service(WorkerHistory.Adapter.Vault.Repo::class)

    init {
        api.cluster.getWorkers { route ->
            "an anonymous caller learns that a run failed, not what it said" {
                val secret = "worker-secret-${UUID.randomUUID()}"
                val workerId = registry.workerIds.shouldNotBeEmpty().first()

                // The only run of the worker, so it is the one the route reports
                runs.removeAll()
                runs.batchInsertValues(
                    listOf(
                        VaultWorkerRun(
                            run = WorkerRun(
                                workerId = workerId,
                                serverId = "ed0-server",
                                beginTs = 1_700_000_000_000,
                                endTs = 1_700_000_001_000,
                                result = WorkerModel.Run.Result.Failure(
                                    message = "connect to db.internal:5432 failed: $secret",
                                    stack = "java.net.ConnectException: $secret",
                                ),
                            )
                        )
                    )
                )

                apiApp {
                    anonymous {
                        request(route) {
                            status shouldBe HttpStatusCode.OK
                            bodyAsText() shouldNotContain secret

                            val worker = apiResponseData<List<WorkerInfo>>().shouldNotBeNull()
                                .single { it.id == workerId }

                            worker.lastRunResult shouldBe "failure"
                        }
                    }
                }
            }
        }
    }
}
