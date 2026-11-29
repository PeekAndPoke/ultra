package io.peekandpoke.monko

import com.mongodb.ErrorCategory
import com.mongodb.client.model.Filters
import com.mongodb.client.model.IndexOptions
import com.mongodb.kotlin.client.coroutine.MongoClient
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.peekandpoke.monko.lang.property
import io.peekandpoke.ultra.log.Log
import io.peekandpoke.ultra.log.LogLevel
import io.peekandpoke.ultra.reflection.kType
import io.peekandpoke.ultra.vault.Database
import io.peekandpoke.ultra.vault.New
import io.peekandpoke.ultra.vault.NullEntityCache
import io.peekandpoke.ultra.vault.Stored
import io.peekandpoke.ultra.vault.VaultHookScope
import org.bson.Document
import java.util.UUID

/**
 * A driver error leaves no trace of the stored or queried value in its message or stack trace (ULTRA-00300). Mongo's
 * own texts quote it: E11000 the duplicate key, `unknown operator` the operator. Needs MongoDB.
 */
class MonkoDriverErrorMessagesSpec : FreeSpec() {

    data class Account(val email: String)

    class AccountsRepo(val monko: MonkoDriver, private val uniqueEmail: Boolean = false) : MonkoRepository<Account>(
        name = "monko_driver_error_messages_spec",
        storedType = kType(),
        driver = monko,
    ) {
        override fun MonkoIndexBuilder<Account>.buildIndexes() {
            if (uniqueEmail) uniqueIndex { field { it.property<String>("email") } }
        }
    }

    /** Every line the driver logs, as text. */
    class CapturingLog : Log {
        val lines = mutableListOf<String>()

        override fun log(level: LogLevel, message: String, error: Throwable?) {
            lines.add(listOfNotNull(message, error?.stackTraceToString()).joinToString("\n"))
        }
    }

    private val config = MongoDbConfig.forUnitTests

    private val client: MongoClient by lazy { config.toMongoClient() }

    private fun driver(log: Log = CapturingLog()) = MonkoDriver(
        lazyCodec = lazy {
            MonkoCodec(
                config = getMonkoDefaultSlumberConfig(),
                database = Database.withNoRepos,
                entityCache = NullEntityCache,
            )
        },
        lazyClient = lazy { client },
        lazyDatabase = lazy { client.getDatabase(config.database) },
        log = log,
        hookScope = VaultHookScope.Inline(),
    )

    private val repo: AccountsRepo by lazy { AccountsRepo(driver()) }

    /** Seeded per JVM, so a value from an earlier run can never make a check pass by accident. */
    private val secret = "monko-secret-${UUID.randomUUID()}@example.com"
    private val hashSecret = UUID.randomUUID().toString().replace("-", "")
    private val hash = "\$2b\$10\$$hashSecret"

    private suspend fun uniqueEmailRepo(): AccountsRepo = repo.apply {
        removeAll()
        monko.createIndex(name, Document("email", 1), IndexOptions().unique(true).name("unique-email"))
    }

    private fun MonkoQueryException.shouldNotQuote(value: String, experiment: String) {
        val trace = stackTraceToString()
        println("ULTRA-00300 experiment $experiment:\n$trace")

        withClue("the message and the stack trace must not quote the value") {
            trace shouldNotContain value
        }
        withClue("the driver error is not chained: its text is what quotes the value") {
            cause.shouldBeNull()
        }
    }

    init {
        "a duplicate key on insert (E11000) does not quote the key value, and keeps its code" {
            val accounts = uniqueEmailRepo()
            accounts.insert(Account(email = secret))

            val error = shouldThrow<MonkoQueryException> { accounts.insert(Account(email = secret)) }

            error.shouldNotQuote(secret, "A1 insert E11000")
            error.code shouldBe 11000
            error.category shouldBe ErrorCategory.DUPLICATE_KEY
            error.collection shouldBe accounts.name
            error.operation shouldBe "insertOne"
            error.message shouldBe "MongoDB failed insertOne on '${accounts.name}' " +
                    "(MongoWriteException, code 11000, DUPLICATE_KEY)"
        }

        "a duplicate key on save (E11000 through replaceOne) does not quote the key value" {
            val accounts = uniqueEmailRepo()
            accounts.insert(Account(email = secret))
            val other = accounts.insert(New(_key = "other", value = Account(email = "other@example.com")))

            val error = shouldThrow<MonkoQueryException> { accounts.save(other.modify { it.copy(email = secret) }) }

            error.shouldNotQuote(secret, "A2 save E11000")
            error.category shouldBe ErrorCategory.DUPLICATE_KEY
            error.operation shouldBe "replaceOne"
        }

        "a find with a hash where an operator belongs (unknown operator) does not quote the hash" {
            val error = shouldThrow<MonkoQueryException> {
                repo.find { filter(Document("email", Document(hash, 1))) }.count
            }

            error.shouldNotQuote(hashSecret, "A3 find unknown operator")
            error.code shouldBe 2
            error.operation shouldBe "find"
        }

        "a delete with a hash where an operator belongs does not quote the hash" {
            val error = shouldThrow<MonkoQueryException> {
                repo.monko.deleteMany(repo.name, Document("email", Document(hash, 1)))
            }

            error.shouldNotQuote(hashSecret, "A4 deleteMany unknown operator")
            error.code shouldBe 2
            error.operation shouldBe "deleteMany"
        }

        "an update with a hash where an operator belongs does not quote the hash" {
            val error = shouldThrow<MonkoQueryException> {
                repo.monko.updateMany(repo.name, Document("email", Document(hash, 1)), Document("\$set", Document("x", 1)))
            }

            error.shouldNotQuote(hashSecret, "A5 updateMany unknown operator")
            error.code shouldBe 2
            error.operation shouldBe "updateMany"
        }

        // Client-side: the BSON encoder and the driver's field-name validator fail before the server sees anything.

        "a find whose regex holds a NUL (BSON cstring) does not quote the regex" {
            val error = shouldThrow<MonkoQueryException> {
                repo.find { filter(Filters.regex("email", secret + Char(0))) }.count
            }

            error.shouldNotQuote(secret, "A7 find regex with NUL")
            error.operation shouldBe "find"
            error.code shouldBe MonkoQueryException.NO_CODE
        }

        "an insert whose field name holds a NUL (BSON cstring) does not quote the field name" {
            val error = shouldThrow<MonkoQueryException> {
                repo.monko.insertOne(repo.name, Document(secret + Char(0), 1))
            }

            error.shouldNotQuote(secret, "A8 insert field name with NUL")
            error.operation shouldBe "insertOne"
            error.code shouldBe MonkoQueryException.NO_CODE
        }

        "a replace whose value is keyed by a hash at the top level does not quote the hash" {
            val error = shouldThrow<MonkoQueryException> {
                repo.monko.replaceOne(repo.name, Stored(_id = "${repo.name}/k", _key = "k", _rev = "", value = mapOf(hash to 1)))
            }

            error.shouldNotQuote(hashSecret, "A11 replace top-level dollar key")
            error.operation shouldBe "replaceOne"
            error.message shouldContain "IllegalArgumentException"
        }

        "an update document keyed by a hash, no operator, does not quote the hash" {
            val error = shouldThrow<MonkoQueryException> {
                repo.monko.updateMany(repo.name, Document("email", "x"), Document(hash, 1))
            }

            error.shouldNotQuote(hashSecret, "A10 update top-level dollar key")
            error.code shouldBe 9
        }

        "an argument check of our own inside a wrapped block is not swallowed" {
            shouldThrow<IllegalArgumentException> {
                repo.monko.sanitisingErrors(repo.name, "find") { require(false) { "our own check" } }
            }
        }

        "a unique index that cannot be built over stored duplicates logs the code, not the value" {
            repo.removeAll()
            repo.monko.listIndexes(repo.name)
                .mapNotNull { it.getString("name") }
                .filter { it != "_id_" }
                .forEach { repo.monko.dropIndex(repo.name, it) }
            repo.insert(Account(email = secret))
            repo.insert(Account(email = secret))

            val log = CapturingLog()
            AccountsRepo(driver(log), uniqueEmail = true).ensureIndexes()

            println("ULTRA-00300 experiment A6 index build E11000:\n${log.lines}")

            log.lines shouldHaveSize 1
            log.lines.single() shouldNotContain secret
            log.lines.single() shouldContain "code 11000"
        }
    }
}
