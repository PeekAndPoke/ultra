package io.peekandpoke.monko

import com.mongodb.ConnectionString
import com.mongodb.MongoClientSettings
import com.mongodb.MongoCommandException
import com.mongodb.MongoCredential
import com.mongodb.client.model.CreateCollectionOptions
import com.mongodb.event.CommandListener
import com.mongodb.event.CommandStartedEvent
import com.mongodb.kotlin.client.coroutine.MongoClient
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.shouldBe
import io.peekandpoke.monko.lang.property
import io.peekandpoke.ultra.log.NullLog
import io.peekandpoke.ultra.reflection.kType
import io.peekandpoke.ultra.vault.Database
import io.peekandpoke.ultra.vault.NullEntityCache
import io.peekandpoke.ultra.vault.VaultHookScope
import kotlinx.coroutines.flow.toList
import org.bson.Document
import java.util.Collections
import java.util.UUID

/**
 * ULTRA-00373, maintainer decision "Create only if missing (Recommended)": ensureRepository creates a collection only
 * when it is missing, so a least-privilege user with existing collections starts. Needs MongoDB with auth (root).
 */
class MonkoEnsureRepositorySpec : FreeSpec() {

    data class Thing(val name: String)

    open class ThingsRepo(driver: MonkoDriver, name: String) :
        MonkoRepository<Thing>(name = name, storedType = kType(), driver = driver) {
        override fun MonkoIndexBuilder<Thing>.buildIndexes() {
            uniqueIndex { field { it.property<String>("name") } }
        }
    }

    class CappedRepo(driver: MonkoDriver, name: String) : ThingsRepo(driver, name) {
        override fun modifyCollectionCreationOptions(options: CreateCollectionOptions): CreateCollectionOptions =
            options.capped(true).sizeInBytes(1_000_000)
    }

    private val config = MongoDbConfig.forUnitTests

    /** Every command the client sends, by name and target. */
    private val commands: MutableList<String> = Collections.synchronizedList(mutableListOf())

    private fun client(credential: MongoCredential? = null): MongoClient = MongoClient.create(
        MongoClientSettings.builder()
            .applyConnectionString(ConnectionString(config.connectionString.value))
            .apply { if (credential != null) credential(credential) }
            .addCommandListener(object : CommandListener {
                override fun commandStarted(event: CommandStartedEvent) {
                    val target = event.command[event.commandName]
                    commands.add("${event.commandName}:${target?.takeIf { it.isString }?.asString()?.value}")
                }
            })
            .build()
    )

    private val rootClient by lazy { client() }

    private fun driver(client: MongoClient) = MonkoDriver(
        lazyCodec = lazy {
            MonkoCodec(config = getMonkoDefaultSlumberConfig(), database = Database.withNoRepos, entityCache = NullEntityCache)
        },
        lazyClient = lazy { client },
        lazyDatabase = lazy { client.getDatabase(config.database) },
        log = NullLog,
        hookScope = VaultHookScope.Inline(),
    )

    private val root by lazy { driver(rootClient) }

    private suspend fun drop(name: String) = root.database.getCollection<Document>(name).drop()

    private suspend fun options(name: String): Document? =
        root.database.listCollections().toList().firstOrNull { it["name"] == name }?.get("options") as? Document

    init {
        "an existing collection is not created again" {
            val name = "monko_ensure_existing"
            drop(name)
            root.database.createCollection(name)
            commands.clear()

            ThingsRepo(root, name).ensureRepository()

            commands.filter { it.startsWith("create:") } shouldBe emptyList()
            commands.filter { it.startsWith("listCollections") }.size shouldBe 1
            drop(name)
        }

        "a missing collection is created, with the options of modifyCollectionCreationOptions" {
            val name = "monko_ensure_missing"
            drop(name)
            commands.clear()

            CappedRepo(root, name).ensureRepository()

            commands.filter { it.startsWith("create:") } shouldBe listOf("create:$name")
            options(name)?.get("capped") shouldBe true
            drop(name)
        }

        "a missing collection that cannot be created fails the ensure" {
            shouldThrow<MongoCommandException> { ThingsRepo(root, "monko_ensure\$bad").ensureRepository() }
        }

        "a user who may only find in the collection, not list collections, finds it and does not create it" {
            val name = "monko_ensure_find_only"
            val role = "monko-ensure-find-only-${UUID.randomUUID()}"
            val user = "monko-ensure-finder-${UUID.randomUUID()}"
            val password = UUID.randomUUID().toString()

            drop(name)
            root.database.createCollection(name)

            root.database.runCommand(
                Document("createRole", role)
                    .append(
                        "privileges",
                        listOf(
                            Document("resource", Document("db", config.database).append("collection", name))
                                .append("actions", listOf("find"))
                        ),
                    )
                    .append("roles", emptyList<Document>())
            )
            root.database.runCommand(
                Document("createUser", user)
                    .append("pwd", password)
                    .append("roles", listOf(Document("role", role).append("db", config.database)))
            )

            val finderClient = client(MongoCredential.createCredential(user, config.database, password.toCharArray()))

            try {
                commands.clear()

                ThingsRepo(driver(finderClient), name).ensureRepository()

                commands.filter { it.startsWith("create:") } shouldBe emptyList()
            } finally {
                finderClient.close()
                root.database.runCommand(Document("dropUser", user))
                root.database.runCommand(Document("dropRole", role))
                drop(name)
            }
        }

        "a read-only user starts on existing collections and indexes" {
            val name = "monko_ensure_read_only"
            val user = "monko-ensure-reader-${UUID.randomUUID()}"
            val password = UUID.randomUUID().toString()

            drop(name)
            ThingsRepo(root, name).ensure()

            root.database.runCommand(
                Document("createUser", user)
                    .append("pwd", password)
                    .append("roles", listOf(Document("role", "read").append("db", config.database)))
            )

            val readerClient = client(MongoCredential.createCredential(user, config.database, password.toCharArray()))

            try {
                // Index creation is refused (13 Unauthorized) and logged; nothing is thrown
                ThingsRepo(driver(readerClient), name).ensure()
            } finally {
                readerClient.close()
                root.database.runCommand(Document("dropUser", user))
                drop(name)
            }
        }
    }
}
