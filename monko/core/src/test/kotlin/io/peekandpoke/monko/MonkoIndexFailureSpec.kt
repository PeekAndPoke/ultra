package io.peekandpoke.monko

import com.mongodb.MongoCommandException
import com.mongodb.MongoException
import com.mongodb.MongoNodeIsRecoveringException
import com.mongodb.MongoNotPrimaryException
import com.mongodb.MongoSocketException
import com.mongodb.ServerAddress
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.matchers.types.shouldBeSameInstanceAs
import io.peekandpoke.monko.lang.property
import io.peekandpoke.ultra.log.NullLog
import io.peekandpoke.ultra.reflection.kType
import io.peekandpoke.ultra.vault.Database
import io.peekandpoke.ultra.vault.NullEntityCache
import io.peekandpoke.ultra.vault.VaultHookScope
import org.bson.BsonDocument
import org.bson.BsonInt32
import org.bson.BsonString
import org.bson.Document
import org.bson.codecs.configuration.CodecConfigurationException

/**
 * ULTRA-00373: which index failures are a logged refusal and which stop the ensure, and what a failed re-create does
 * with the index it dropped. Exceptions on cue, no database.
 */
class MonkoIndexFailureSpec : FreeSpec() {

    data class Thing(val name: String)

    /** Never talks to a server: only the decisions are tested here. */
    private val driver = MonkoDriver(
        lazyCodec = lazy {
            MonkoCodec(config = getMonkoDefaultSlumberConfig(), database = Database.withNoRepos, entityCache = NullEntityCache)
        },
        lazyClient = lazy { error("no client") },
        lazyDatabase = lazy { error("no database") },
        log = NullLog,
        hookScope = VaultHookScope.Inline(),
    )

    class ThingsRepo(driver: MonkoDriver) :
        MonkoRepository<Thing>(name = "monko_index_failure", storedType = kType(), driver = driver)

    private val address = ServerAddress()

    private fun commandError(code: Int) = MongoCommandException(
        BsonDocument("ok", BsonInt32(0)).append("code", BsonInt32(code)).append("errmsg", BsonString("refused")),
        address,
    )

    private val socketError get() = MongoSocketException("connection lost", address)

    private val existing = Document("v", 2).append("key", Document("name", 1)).append("name", "unique-name")

    private fun definition() = MonkoIndexBuilder(ThingsRepo(driver)).apply {
        uniqueIndex { field { it.property<String>("name") } }
    }.getIndexDefinitions().single()

    init {
        "refusalOrThrow" - {
            "keeps a refusal of the server, also Unauthorized (13): a least-privilege app starts" {
                val duplicate = commandError(11000)
                MonkoIndexBuilder.refusalOrThrow(duplicate) shouldBeSameInstanceAs duplicate

                val unauthorized = commandError(13)
                MonkoIndexBuilder.refusalOrThrow(unauthorized) shouldBeSameInstanceAs unauthorized
            }

            "throws a failure that is not about the index" {
                shouldThrow<MongoSocketException> { MonkoIndexBuilder.refusalOrThrow(socketError) }

                shouldThrow<MongoNotPrimaryException> {
                    MonkoIndexBuilder.refusalOrThrow(MongoNotPrimaryException(commandError(10107).response, address))
                }

                // 91 ShutdownInProgress: the driver reports it as a recovering node
                shouldThrow<MongoNodeIsRecoveringException> {
                    MonkoIndexBuilder.refusalOrThrow(MongoNodeIsRecoveringException(commandError(91).response, address))
                }

                shouldThrow<MongoCommandException> {
                    MonkoIndexBuilder.refusalOrThrow(commandError(11602).apply { addLabel("RetryableWriteError") })
                }

                // A definition the client cannot encode stops the start too
                shouldThrow<CodecConfigurationException> {
                    MonkoIndexBuilder.refusalOrThrow(CodecConfigurationException("no codec"))
                }
            }
        }

        "a create the server answered with a command error" - {

            "not about the index (not primary, recovering, retryable): thrown before any already-exists logic" {
                val failures = listOf(
                    MongoNotPrimaryException(commandError(10107).response, address),
                    MongoNodeIsRecoveringException(commandError(91).response, address),
                    commandError(11602).apply { addLabel("RetryableWriteError") },
                )

                failures.forEach { failure ->
                    var listed = false

                    shouldThrow<MongoCommandException> {
                        definition().createWith(
                            createIndex = { throw failure },
                            listIndexes = { listed = true; emptyList() },
                            reCreate = { error("no re-create") },
                        )
                    } shouldBeSameInstanceAs failure

                    listed shouldBe false
                }
            }

            "a refusal of a new index: a logged result" {
                val refusal = commandError(11000)

                definition().createWith(
                    createIndex = { throw refusal },
                    listIndexes = { emptyList() },
                    reCreate = { error("no re-create") },
                ).shouldBeInstanceOf<MonkoIndexBuilder.EnsureResult.Error>().error shouldBeSameInstanceAs refusal
            }
        }

        "a drop of the stale index the server answered with a command error" - {

            "already gone (27): fine" {
                definition().afterFailedDrop(commandError(27)).shouldBeNull()
            }

            "refused: a logged result" {
                definition().afterFailedDrop(commandError(13))
                    .shouldBeInstanceOf<MonkoIndexBuilder.EnsureResult.Error>()
            }

            "not about the index: thrown" {
                shouldThrow<MongoNotPrimaryException> {
                    definition().afterFailedDrop(MongoNotPrimaryException(commandError(10107).response, address))
                }
            }
        }

        "what a failed re-create throws quotes no driver text (ULTRA-00300)" - {
            val secret = "monko-secret-value"
            val duplicate = MongoCommandException(
                BsonDocument("ok", BsonInt32(0)).append("code", BsonInt32(11000))
                    .append("errmsg", BsonString("E11000 duplicate key error dup key: { name: \"$secret\" }")),
                address,
            )

            "refused, the restore lost: the suppressed refusal is a stand-in with its code" {
                val error = shouldThrow<MonkoException> {
                    definition().afterFailedReCreate(existing, duplicate) { throw socketError }
                }

                error.stackTraceToString() shouldNotContain secret
                error.suppressed.single().shouldBeInstanceOf<MonkoQueryException>().code shouldBe 11000
            }

            "lost, the restore refused: the suppressed restore error is a stand-in with its code" {
                val error = shouldThrow<MongoSocketException> {
                    definition().afterFailedReCreate(existing, socketError) { throw duplicate }
                }

                error.stackTraceToString() shouldNotContain secret
                error.suppressed.single().shouldBeInstanceOf<MonkoQueryException>().code shouldBe 11000
            }
        }

        "a re-create whose new index failed" - {

            "refused, the old index put back: a logged result" {
                val result = definition().afterFailedReCreate(existing, commandError(11000)) { existing }

                result.shouldBeInstanceOf<MonkoIndexBuilder.EnsureResult.Error>().restoredIndex shouldBe existing
            }

            "refused, and the server refused the old one too: a logged result naming the restore error" {
                val result = definition().afterFailedReCreate(existing, commandError(11000)) { throw commandError(85) }

                result.shouldBeInstanceOf<MonkoIndexBuilder.EnsureResult.Error>().restoreError
                    .shouldBeInstanceOf<MongoCommandException>().code shouldBe 85
            }

            "refused, and putting the old one back failed otherwise: thrown, naming the dropped index" {
                val refusal = commandError(11000)

                val error = shouldThrow<MonkoException> {
                    definition().afterFailedReCreate(existing, refusal) { throw socketError }
                }

                error.message.shouldNotBeNull() shouldContain "index unique-name on monko_index_failure was dropped"
                error.cause.shouldBeInstanceOf<MongoSocketException>()
                error.suppressed.single().shouldBeInstanceOf<MonkoQueryException>().code shouldBe 11000
            }

            "not a refusal, the old index put back: thrown" {
                val lost = socketError
                var restored = false

                val error = shouldThrow<MongoSocketException> {
                    definition().afterFailedReCreate(existing, lost) { restored = true; existing }
                }

                error shouldBeSameInstanceAs lost
                restored shouldBe true
                error.suppressed.size shouldBe 0
            }

            "not a refusal, and putting the old one back failed too: thrown, the restore error suppressed" {
                val lost = socketError
                val restoreError = MongoException("still gone")

                val error = shouldThrow<MongoSocketException> {
                    definition().afterFailedReCreate(existing, lost) { throw restoreError }
                }

                // A stand-in with the code only (ULTRA-00300)
                error.suppressed.single().shouldBeInstanceOf<MonkoQueryException>().code shouldBe restoreError.code
            }
        }
    }
}
