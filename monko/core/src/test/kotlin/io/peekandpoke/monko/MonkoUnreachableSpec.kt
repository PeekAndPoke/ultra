package io.peekandpoke.monko

import com.mongodb.MongoTimeoutException
import com.mongodb.kotlin.client.coroutine.MongoClient
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FreeSpec
import io.peekandpoke.monko.lang.property
import io.peekandpoke.ultra.log.NullLog
import io.peekandpoke.ultra.reflection.kType
import io.peekandpoke.ultra.vault.Database
import io.peekandpoke.ultra.vault.NullEntityCache
import io.peekandpoke.ultra.vault.VaultHookScope

/**
 * ULTRA-00373: a database that cannot be reached fails the ensure of every repository, with or without indexes, so
 * an app start stops. A refusal by a reachable server stays a logged index result (ULTRA-00142, MonkoIndexShapeSpec).
 * Needs nothing listening on port 1.
 */
class MonkoUnreachableSpec : FreeSpec() {

    data class Thing(val name: String)

    class PlainRepo(driver: MonkoDriver) :
        MonkoRepository<Thing>(name = "monko_unreachable_plain", storedType = kType(), driver = driver)

    class IndexedRepo(driver: MonkoDriver) :
        MonkoRepository<Thing>(name = "monko_unreachable_indexed", storedType = kType(), driver = driver) {
        override fun MonkoIndexBuilder<Thing>.buildIndexes() {
            uniqueIndex { field { it.property<String>("name") } }
        }
    }

    private val client: MongoClient by lazy {
        MongoClient.create("mongodb://127.0.0.1:1/?serverSelectionTimeoutMS=300&connectTimeoutMS=300")
    }

    private val driver: MonkoDriver by lazy {
        MonkoDriver(
            lazyCodec = lazy {
                MonkoCodec(
                    config = getMonkoDefaultSlumberConfig(),
                    database = Database.withNoRepos,
                    entityCache = NullEntityCache,
                )
            },
            lazyClient = lazy { client },
            lazyDatabase = lazy { client.getDatabase("unreachable") },
            log = NullLog,
            hookScope = VaultHookScope.Inline(),
        )
    }

    init {
        "ensureRepository of a repository without indexes fails" {
            shouldThrow<MongoTimeoutException> { PlainRepo(driver).ensureRepository() }
        }

        "ensureIndexes fails instead of logging the timeout as an index result" {
            shouldThrow<MongoTimeoutException> { IndexedRepo(driver).ensureIndexes() }
        }

        "recreateIndexes fails" {
            shouldThrow<MongoTimeoutException> { IndexedRepo(driver).recreateIndexes() }
        }
    }
}
