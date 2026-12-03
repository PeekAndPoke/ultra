package io.peekandpoke.funktor

import com.mongodb.kotlin.client.coroutine.MongoClient
import io.kotest.assertions.throwables.shouldThrowAny
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.string.shouldContain
import io.ktor.http.HttpMethod
import io.peekandpoke.funktor.core.AppKontainers
import io.peekandpoke.funktor.core.funktorApp
import io.peekandpoke.funktor.core.lifecycle.AppStartException
import io.peekandpoke.funktor.testing.AppSpec
import io.peekandpoke.monko.MongoDbConfig
import io.peekandpoke.monko.MonkoDriver
import io.peekandpoke.monko.MonkoIndexBuilder
import io.peekandpoke.monko.MonkoRepository
import io.peekandpoke.monko.lang.property
import io.peekandpoke.monko.monko
import io.peekandpoke.ultra.reflection.kType
import org.bson.Document

//  ULTRA-00373: an app whose repositories cannot be ensured does not start; a refused index does not stop it  ///////

data class Er0Thing(val name: String)

/**
 * A Monko repository without indexes. Built on a driver for a server that does not exist (nothing listens on port 1)
 * while [unreachable] is set, so its ensure meets a real server-selection timeout.
 */
class Er0RemoteRepo(driver: MonkoDriver) : MonkoRepository<Er0Thing>(
    name = "ensure_start_e2e_remote",
    storedType = kType(),
    driver = driver,
) {
    companion object {
        @Volatile
        var unreachable = false

        private val nowhere: MongoClient by lazy {
            MongoClient.create("mongodb://127.0.0.1:1/?serverSelectionTimeoutMS=300&connectTimeoutMS=300")
        }

        /** [real] while reachable; else the same codec and scope on a client for a server that is not there. */
        fun driverFor(real: MonkoDriver): MonkoDriver = when (unreachable) {
            false -> real
            true -> MonkoDriver(
                lazyCodec = lazy { real.codec },
                lazyClient = lazy { nowhere },
                lazyDatabase = lazy { nowhere.getDatabase(real.database.name) },
                log = real.log,
                hookScope = real.hookScope,
            )
        }
    }
}

/** A unique index the data can break: its refusal is logged inside the repository, never thrown (ULTRA-00142). */
class Er0UniqueRepo(driver: MonkoDriver) : MonkoRepository<Er0Thing>(
    name = "ensure_start_e2e_unique",
    storedType = kType(),
    driver = driver,
) {
    override fun MonkoIndexBuilder<Er0Thing>.buildIndexes() {
        uniqueIndex { field { it.property<String>("name") } }
    }
}

private val er0App = funktorApp<FunktorAllTestConfig>(
    kontainers = { config ->
        AppKontainers(
            createBlueprint(config).extend {
                monko(config = MongoDbConfig.forUnitTests)
                dynamic(Er0RemoteRepo::class) { driver: MonkoDriver -> Er0RemoteRepo(Er0RemoteRepo.driverFor(driver)) }
                dynamic(Er0UniqueRepo::class)
            }
        )
    },
)

/** Starts the app with a first request. */
private suspend fun AppSpec<FunktorAllTestConfig>.start() {
    testApp(host = "api.funktor.local").anonymous {
        request(HttpMethod.Get, "/") {}
    }
}

/** A start that failed leaves its test application unusable, so each start gets a spec of its own. */
class EnsureRepositoriesOnAppStartE2eSpec : AppSpec<FunktorAllTestConfig>(er0App) {
    init {
        "an app whose Monko database cannot be reached does not start, and names the repository" {
            Er0RemoteRepo.unreachable = true

            val thrown = try {
                shouldThrowAny { start() }
            } finally {
                Er0RemoteRepo.unreachable = false
            }

            val startError = generateSequence(thrown) { it.cause }.filterIsInstance<AppStartException>().firstOrNull()

            withClue("the start failed with an AppStartException, not with something else: $thrown") {
                startError.shouldNotBeNull()
            }

            startError!!.message.shouldNotBeNull() shouldContain "'ensure_start_e2e_remote'"
        }
    }
}

class EnsureRepositoriesRefusedIndexOnAppStartE2eSpec : AppSpec<FunktorAllTestConfig>(er0App) {
    init {
        "an app whose unique index is refused by its data still starts" {
            val repo = kontainer.get(Er0UniqueRepo::class)
            val driver = kontainer.get(MonkoDriver::class)
            val collection = driver.database.getCollection<Document>(repo.name)

            // Duplicates, and no index yet: the start has to create it, and the server refuses
            collection.drop()
            collection.insertMany(listOf(Document("name", "twin"), Document("name", "twin")))

            start()

            withClue("the index was really refused, so the start did meet a refusal") {
                repo.validateIndexes().missingIndexes shouldHaveSize 1
                repo.validateIndexes().healthyIndexes.shouldBeEmpty()
            }

            collection.drop()
        }
    }
}
