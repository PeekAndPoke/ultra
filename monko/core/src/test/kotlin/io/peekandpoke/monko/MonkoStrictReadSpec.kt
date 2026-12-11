package io.peekandpoke.monko

import com.mongodb.kotlin.client.coroutine.MongoClient
import com.mongodb.kotlin.client.coroutine.MongoCollection
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.peekandpoke.ultra.reflection.kType
import io.peekandpoke.ultra.slumber.AwakerException
import io.peekandpoke.ultra.vault.Database
import io.peekandpoke.ultra.vault.DefaultEntityCache
import io.peekandpoke.ultra.vault.VaultHookScope
import io.peekandpoke.ultra.vault.value
import org.bson.Document

/**
 * ULTRA-00340 batch F3, decisions 1 and 9: stored documents written before F3 read strictly. A present but unreadable
 * value under a nullable or defaulted field fails to load; an absent key takes the default; a stored null stays null.
 * Needs MongoDB.
 */
class MonkoStrictReadSpec : StringSpec() {

    data class Profile(val name: String, val age: Int? = 7, val tags: List<String> = emptyList())

    class ProfilesRepo(driver: MonkoDriver) :
        MonkoRepository<Profile>(name = "monko_strict_read_spec", storedType = kType(), driver = driver) {
        val raw: MongoCollection<Document> get() = driver.database.getCollection<Document>(name)
    }

    private val config = MongoDbConfig.forUnitTests

    private val client: MongoClient by lazy { config.toMongoClient() }

    private val repo: ProfilesRepo by lazy {
        lateinit var repo: ProfilesRepo

        val driver = MonkoDriver(
            lazyCodec = lazy {
                MonkoCodec(
                    config = getMonkoDefaultSlumberConfig(),
                    database = Database.of { listOf(repo) },
                    entityCache = DefaultEntityCache(),
                )
            },
            lazyClient = lazy { client },
            lazyDatabase = lazy { client.getDatabase(config.database) },
            hookScope = VaultHookScope.Inline(),
        )

        ProfilesRepo(driver).also { repo = it }
    }

    /** Writes [doc] raw under [key], as a document written by an earlier version would be. */
    private suspend fun seed(key: String, doc: Document) {
        repo.raw.deleteMany(Document("_id", key))
        repo.raw.insertOne(Document("_id", key).append("name", "n").also { it.putAll(doc) })
    }

    init {
        "an unreadable value under a nullable field with a default no longer loads (was null)" {
            seed("strict-age", Document("age", "x"))

            shouldThrow<AwakerException> { repo.findById("strict-age") }.path shouldBe "root.age"
        }

        "one unreadable element of a defaulted list no longer loads (was the empty default)" {
            seed("strict-tags", Document("tags", listOf("a", Document("x", 1))))

            shouldThrow<AwakerException> { repo.findById("strict-tags") }.path shouldBe "root.tags[1]"
        }

        "an absent key takes the default (was null for a nullable field), a stored null stays null" {
            seed("strict-absent", Document())
            seed("strict-null", Document("age", null))

            repo.findById("strict-absent").shouldNotBeNull().value shouldBe Profile("n", 7, emptyList())
            repo.findById("strict-null").shouldNotBeNull().value shouldBe Profile("n", null, emptyList())
        }
    }
}
