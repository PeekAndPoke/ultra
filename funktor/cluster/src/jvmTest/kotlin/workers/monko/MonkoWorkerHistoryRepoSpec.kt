package io.peekandpoke.funktor.cluster.workers.monko

import com.mongodb.ConnectionString
import com.mongodb.MongoClientSettings
import com.mongodb.event.CommandListener
import com.mongodb.event.CommandStartedEvent
import com.mongodb.kotlin.client.coroutine.MongoClient
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.peekandpoke.funktor.cluster.workers.domain.WorkerRun
import io.peekandpoke.funktor.cluster.workers.vault.VaultWorkerRun
import io.peekandpoke.funktor.inspect.cluster.workers.api.WorkerModel
import io.peekandpoke.monko.MongoDbConfig
import io.peekandpoke.monko.MonkoCodec
import io.peekandpoke.monko.MonkoDriver
import io.peekandpoke.monko.getMonkoDefaultSlumberConfig
import io.peekandpoke.ultra.log.NullLog
import io.peekandpoke.ultra.vault.Database
import io.peekandpoke.ultra.vault.NullEntityCache
import io.peekandpoke.ultra.vault.VaultHookScope
import io.peekandpoke.ultra.vault.value
import org.bson.Document
import java.util.Collections

/** [MonkoWorkerHistoryRepo.batchInsert] keeps the "single round trip" promise of `BatchInsertRepository`. */
class MonkoWorkerHistoryRepoSpec : StringSpec({

    val config = MongoDbConfig.forUnitTests
    val inserts: MutableList<String> = Collections.synchronizedList(mutableListOf())

    val client = MongoClient.create(
        MongoClientSettings.builder()
            .applyConnectionString(ConnectionString(config.connectionString.value))
            .addCommandListener(object : CommandListener {
                override fun commandStarted(event: CommandStartedEvent) {
                    if (event.commandName == "insert") inserts.add(event.command.getString("insert").value)
                }
            })
            .build()
    )

    val driver = MonkoDriver(
        lazyCodec = lazy {
            MonkoCodec(
                config = getMonkoDefaultSlumberConfig(),
                database = Database.withNoRepos,
                entityCache = NullEntityCache,
            )
        },
        lazyClient = lazy { client },
        lazyDatabase = lazy { client.getDatabase(config.database) },
        log = NullLog,
        hookScope = VaultHookScope.Inline(),
    )

    fun run(workerId: String, endTs: Long) = VaultWorkerRun(
        run = WorkerRun(
            workerId = workerId,
            serverId = "server",
            beginTs = endTs - 10,
            endTs = endTs,
            result = WorkerModel.Run.Result.Success,
        ),
    )

    "batchInsert writes every run with one round trip and returns them in order" {
        val repo = MonkoWorkerHistoryRepo(driver = driver, repoName = "monko_worker_history_spec")
        driver.database.getCollection<Document>(repo.name).drop()
        val runs = (1..5).map { run(workerId = "w$it", endTs = 1_000L + it) }
        inserts.clear()

        val result = repo.batchInsertValues(runs)

        inserts.filter { it == repo.name } shouldBe listOf(repo.name)
        result.map { it.value } shouldContainExactly runs
        repo.findAll().toList().map { it.value }.sortedBy { it.run.endTs } shouldContainExactly runs

        driver.database.getCollection<Document>(repo.name).drop()
    }
})
