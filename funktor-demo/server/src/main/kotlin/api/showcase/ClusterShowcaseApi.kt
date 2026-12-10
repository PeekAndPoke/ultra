package io.peekandpoke.funktor.demo.server.api.showcase

import io.peekandpoke.funktor.cluster.cluster
import io.peekandpoke.funktor.cluster.storage.RandomDataStorage
import io.peekandpoke.funktor.core.kontainer
import io.peekandpoke.funktor.demo.common.showcase.DepotFileInfo
import io.peekandpoke.funktor.demo.common.showcase.DepotRepoInfo
import io.peekandpoke.funktor.demo.common.showcase.DepotUploadResponse
import io.peekandpoke.funktor.demo.common.showcase.JobInfo
import io.peekandpoke.funktor.demo.common.showcase.LockAcquireResponse
import io.peekandpoke.funktor.demo.common.showcase.LockInfo
import io.peekandpoke.funktor.demo.common.showcase.QueueJobResponse
import io.peekandpoke.funktor.demo.common.showcase.ShowcaseApiClient
import io.peekandpoke.funktor.demo.common.showcase.StorageEntry
import io.peekandpoke.funktor.demo.common.showcase.WorkerInfo
import io.peekandpoke.funktor.demo.server.showcase.DemoBackgroundJobHandler
import io.peekandpoke.funktor.inspect.cluster.workers.api.WorkerModel
import io.peekandpoke.funktor.rest.ApiRoutes
import io.peekandpoke.funktor.rest.docs.codeGen
import io.peekandpoke.funktor.rest.docs.docs
import io.peekandpoke.ultra.depot.domain.DepotItem
import io.peekandpoke.ultra.depot.domain.DepotSubjectId
import io.peekandpoke.ultra.depot.repos.DepotInvalidPathException
import io.peekandpoke.ultra.remote.ApiResponse
import io.peekandpoke.ultra.vault.map
import java.util.Base64
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay

data class ClusterShowcaseRepoParams(val repo: String)

/**
 * Public cluster showcase reads (list jobs / storage / locks / workers).
 * Floor: `public()`. The super-user actions and the depot listings live in the separate [ClusterAdminShowcaseApi] group.
 */
class ClusterShowcaseApi : ApiRoutes("showcase-cluster", authFloor = { public() }) {

    val getQueuedJobs = ShowcaseApiClient.GetQueuedJobs.mount {
        docs {
            name = "List queued jobs"
        }.codeGen {
            funcName = "getQueuedJobs"
        }.handle {
            val jobs = cluster.backgroundJobs.listQueuedJobs(page = 1, epp = 20)

            val result = jobs.map {
                val v = it.resolve()
                JobInfo(
                    id = it._key,
                    jobType = v.type,
                    status = "queued",
                    createdAt = v.createdAt?.toIsoString() ?: "?",
                )
            }

            ApiResponse.ok(result)
        }
    }

    val getArchivedJobs = ShowcaseApiClient.GetArchivedJobs.mount {
        docs {
            name = "List archived jobs"
        }.codeGen {
            funcName = "getArchivedJobs"
        }.handle {
            val jobs = cluster.backgroundJobs.listArchivedJobs(page = 1, epp = 20)

            val result = jobs.map {
                val v = it.resolve()
                JobInfo(
                    id = it._key,
                    jobType = v.type,
                    status = if (v.didFinallySucceed()) "succeeded" else "failed",
                    createdAt = v.createdAt?.toIsoString() ?: "?",
                )
            }

            ApiResponse.ok(result)
        }
    }

    val getStorageEntries = ShowcaseApiClient.GetStorageEntries.mount {
        docs {
            name = "List random data storage entries"
        }.codeGen {
            funcName = "getStorageEntries"
        }.handle {
            val entries = cluster.storage.randomData.list(search = "", page = 1, epp = 20)

            val result = entries.map {
                val v = it.resolve()
                StorageEntry(
                    id = it._key,
                    category = v.category,
                    dataId = v.dataId,
                    createdAt = v.createdAt.toIsoString(),
                    updatedAt = v.updatedAt.toIsoString(),
                )
            }

            ApiResponse.ok(result)
        }
    }

    val getActiveLocks = ShowcaseApiClient.GetActiveLocks.mount {
        docs {
            name = "List active global locks"
        }.codeGen {
            funcName = "getActiveLocks"
        }.handle {
            val locks = cluster.locks.global.list()

            val result = locks.map {
                LockInfo(
                    key = it.key,
                    serverId = it.serverId,
                    createdAt = it.created.toIsoString(),
                )
            }

            ApiResponse.ok(result)
        }
    }

    val getWorkers = ShowcaseApiClient.GetWorkers.mount {
        docs {
            name = "List workers with stats"
        }.codeGen {
            funcName = "getWorkers"
        }.handle {
            val stats = cluster.workers.stats()

            val result = stats.map { worker ->
                val lastRun = worker.runs.lastOrNull()

                WorkerInfo(
                    id = worker.id,
                    lastRunAt = lastRun?.begin?.toIsoString(),
                    lastRunResult = lastRun?.result?.let { r ->
                        when (r) {
                            is WorkerModel.Run.Result.Success -> "success"
                            // A public route: the failure's text stays with the superuser-only workers API (ULTRA-00055)
                            is WorkerModel.Run.Result.Failure -> "failure"
                        }
                    },
                    totalRuns = worker.runs.size,
                )
            }

            ApiResponse.ok(result)
        }
    }
}

/**
 * Super-user cluster showcase actions (queue job, upload, save storage, acquire lock) and the depot listings: the
 * depot's repositories, their locations and files are not public, insights records included (ULTRA-00304).
 * Floor: `isSuperUser()`.
 */
class ClusterAdminShowcaseApi : ApiRoutes("showcase-cluster-admin", authFloor = { isSuperUser() }) {

    val getDepotRepos = ShowcaseApiClient.GetDepotRepos.mount {
        docs {
            name = "List depot repositories"
        }.codeGen {
            funcName = "getDepotRepos"
        }.handle {
            val repos = cluster.depot.getRepos()

            val result = repos.map {
                DepotRepoInfo(
                    name = it.name,
                    type = it.type,
                    location = it.location,
                )
            }

            ApiResponse.ok(result)
        }
    }

    val getDepotFiles = ShowcaseApiClient.GetDepotFiles.mount(ClusterShowcaseRepoParams::class) {
        docs {
            name = "List files in depot repository"
        }.codeGen {
            funcName = "getDepotFiles"
        }.handle { params ->
            val repo = cluster.depot.getRepo(params.repo)
            val items = repo?.listItems() ?: emptyList()

            val result = items.map { item ->
                DepotFileInfo(
                    name = item.name,
                    path = item.path,
                    isFolder = item is DepotItem.Folder,
                    sizeBytes = (item as? DepotItem.File)?.size,
                )
            }

            ApiResponse.ok(result)
        }
    }

    val queueJob = ShowcaseApiClient.PostQueueJob.mount {
        docs {
            name = "Queue a demo background job"
        }.codeGen {
            funcName = "queueJob"
        }.handle { body ->
            val handler = call.kontainer.get(DemoBackgroundJobHandler::class)

            handler.queue(
                data = DemoBackgroundJobHandler.Input(
                    text = body.text,
                    execDelayMs = body.delayMs,
                    shouldFail = body.shouldFail,
                )
            )

            ApiResponse.ok(QueueJobResponse(queued = true, message = "Job queued successfully"))
        }
    }

    val uploadToDepot = ShowcaseApiClient.PostDepotUpload.mount {
        docs {
            name = "Upload file to depot"
        }.codeGen {
            funcName = "uploadToDepot"
        }.handle { body ->
            val repo = cluster.depot.getRepo(body.repo)

            if (repo == null) {
                ApiResponse.ok(DepotUploadResponse(success = false, path = body.path))
            } else {
                val content = Base64.getDecoder().decode(body.contentBase64)

                try {
                    // By name the repository is a DepotRepository<*>: it takes system files only
                    repo.putFile(DepotSubjectId.system, body.path, content)
                    ApiResponse.ok(DepotUploadResponse(success = true, path = body.path))
                } catch (_: DepotInvalidPathException) {
                    // A path that could leave the repository is a bad request, as in DepotApi
                    ApiResponse.badRequest<DepotUploadResponse>().withError("Invalid path")
                }
            }
        }
    }

    val saveStorageEntry = ShowcaseApiClient.PostStorageSave.mount {
        docs {
            name = "Save data to random data storage"
        }.codeGen {
            funcName = "saveStorageEntry"
        }.handle { body ->
            val category = RandomDataStorage.category<String>(body.category)
            val saved = cluster.storage.randomData.save(category, body.dataId, body.jsonValue)

            ApiResponse.ok(
                StorageEntry(
                    id = "${body.category}/${body.dataId}",
                    category = body.category,
                    dataId = body.dataId,
                    createdAt = saved.createdAt.toIsoString(),
                    updatedAt = saved.updatedAt.toIsoString(),
                )
            )
        }
    }

    val acquireLock = ShowcaseApiClient.PostAcquireLock.mount {
        docs {
            name = "Acquire a demo lock"
        }.codeGen {
            funcName = "acquireLock"
        }.handle { body ->
            try {
                cluster.locks.global.lock(body.key, timeout = 5.seconds) {
                    delay(body.holdForMs)
                }
                ApiResponse.ok(
                    LockAcquireResponse(
                        acquired = true,
                        message = "Lock acquired and released after ${body.holdForMs}ms"
                    )
                )
            } catch (e: Exception) {
                ApiResponse.ok(LockAcquireResponse(acquired = false, message = "Failed: ${e.message}"))
            }
        }
    }
}
