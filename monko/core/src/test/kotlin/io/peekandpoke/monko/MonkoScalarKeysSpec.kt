package io.peekandpoke.monko

import com.mongodb.kotlin.client.coroutine.MongoClient
import com.mongodb.kotlin.client.coroutine.MongoCollection
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.peekandpoke.ultra.reflection.kType
import io.peekandpoke.ultra.vault.Database
import io.peekandpoke.ultra.vault.DefaultEntityCache
import io.peekandpoke.ultra.vault.Repository
import io.peekandpoke.ultra.vault.VaultHookScope
import io.peekandpoke.ultra.vault.value
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.bson.Document
import org.bson.codecs.configuration.CodecConfigurationException
import java.math.BigInteger

/** ULTRA-00340 strict gate round 1: scalar map keys (MAJOR C) and big integers (m7) through MongoDB. */
class MonkoScalarKeysSpec : StringSpec() {

    enum class Color { Red, Green }

    /** Maps whose keys are written as text (ULTRA-00340 F5). */
    data class KeysDoc(
        val ints: Map<Int, String>,
        val longs: Map<Long, String>,
        val doubles: Map<Double, String>,
        val bools: Map<Boolean, String>,
        val enums: Map<Color, String>,
    )

    /** An integer beyond Long in a JsonObject field and in an Any field (m7). */
    data class BigDoc(val json: JsonObject, val any: Any?)

    class KeysRepo(driver: MonkoDriver) :
        MonkoRepository<KeysDoc>(name = "monko_scalar_keys_spec", storedType = kType(), driver = driver) {
        val raw: MongoCollection<Document> get() = driver.database.getCollection<Document>(name)
    }

    class BigRepo(driver: MonkoDriver) :
        MonkoRepository<BigDoc>(name = "monko_big_integer_spec", storedType = kType(), driver = driver)

    private val config = MongoDbConfig.forUnitTests

    private val client: MongoClient by lazy { config.toMongoClient() }

    private val repos: Pair<KeysRepo, BigRepo> by lazy {
        lateinit var all: List<Repository<*>>

        val driver = MonkoDriver(
            lazyCodec = lazy {
                MonkoCodec(
                    config = getMonkoDefaultSlumberConfig(),
                    database = Database.of { all },
                    entityCache = DefaultEntityCache(),
                )
            },
            lazyClient = lazy { client },
            lazyDatabase = lazy { client.getDatabase(config.database) },
            hookScope = VaultHookScope.Inline(),
        )

        val keys = KeysRepo(driver)
        val bigs = BigRepo(driver)
        all = listOf(keys, bigs)

        keys to bigs
    }

    private val doc = KeysDoc(
        ints = mapOf(1 to "one", -2 to "minus two"),
        longs = mapOf(Long.MAX_VALUE to "max"),
        doubles = mapOf(1.5 to "one and a half", -0.25 to "minus a quarter", 3.0 to "three"),
        bools = mapOf(true to "yes", false to "no"),
        enums = mapOf(Color.Red to "r", Color.Green to "g"),
    )

    init {
        "scalar map keys are stored as text and read back equal; a fractional key is a dotted field name" {
            val (keys, _) = repos
            keys.removeAll()

            val stored = keys.insert(doc)

            keys.findById(stored._id).shouldNotBeNull().value shouldBe doc

            // The only document: MongoDB accepted the dotted field names "1.5" and "-0.25".
            val rawDoc = keys.raw.find().firstOrNull().shouldNotBeNull()
            (rawDoc["ints"] as Document).keys shouldBe setOf("1", "-2")
            (rawDoc["longs"] as Document).keys shouldBe setOf("9223372036854775807")
            (rawDoc["doubles"] as Document).keys shouldBe setOf("1.5", "-0.25", "3.0")
            (rawDoc["bools"] as Document).keys shouldBe setOf("true", "false")
            (rawDoc["enums"] as Document).keys shouldBe setOf("Red", "Green")
        }

        "an integer beyond Long is not stored: the driver refuses it in a JsonObject, Slumber in an Any (m7)" {
            val (_, bigs) = repos
            val big = BigInteger("123456789012345678901234567890")
            bigs.removeAll()

            // Recorded, no semantics changed: decision 54 refuses it on read; the write side is a QUESTION.
            shouldThrow<CodecConfigurationException> {
                bigs.insert(BigDoc(JsonObject(mapOf("n" to JsonPrimitive(big))), null))
            }
            shouldThrow<IllegalStateException> { bigs.insert(BigDoc(JsonObject(emptyMap()), big)) }
        }
    }
}
