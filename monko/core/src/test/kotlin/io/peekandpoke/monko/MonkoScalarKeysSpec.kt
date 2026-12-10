package io.peekandpoke.monko

import com.mongodb.kotlin.client.coroutine.MongoClient
import com.mongodb.kotlin.client.coroutine.MongoCollection
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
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

    /** Float, Char and the special Double keys (strict gate round 2, m-4). */
    data class MoreKeysDoc(
        val floats: Map<Float, String>,
        val chars: Map<Char, String>,
        val specials: Map<Double, String>,
    )

    /** A Double beyond the Long range (strict gate round 2, decision 55). */
    data class BigDoubleDoc(val d: Double, val any: Any?, val json: JsonObject)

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

    class MoreKeysRepo(driver: MonkoDriver) :
        MonkoRepository<MoreKeysDoc>(name = "monko_scalar_keys_more_spec", storedType = kType(), driver = driver)

    class BigDoubleRepo(driver: MonkoDriver) :
        MonkoRepository<BigDoubleDoc>(name = "monko_big_double_spec", storedType = kType(), driver = driver)

    private lateinit var more: MoreKeysRepo
    private lateinit var doubles: BigDoubleRepo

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
        more = MoreKeysRepo(driver)
        doubles = BigDoubleRepo(driver)
        all = listOf(keys, bigs, more, doubles)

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

            // Saved over the existing document (m-4).
            val changed = doc.copy(ints = mapOf(3 to "three"), doubles = mapOf(-1.5 to "minus one and a half"))
            keys.save(stored.modify { changed })

            keys.findById(stored._id).shouldNotBeNull().value shouldBe changed
            val rawChanged = keys.raw.find().firstOrNull().shouldNotBeNull()
            (rawChanged["doubles"] as Document).keys shouldBe setOf("-1.5")
        }

        "Float, Char, NaN and Infinity keys round-trip, inserted and saved over (m-4)" {
            check(repos.first.name.isNotEmpty())
            more.removeAll()
            val first = MoreKeysDoc(
                floats = mapOf(1.5f to "f", -0.25f to "g"),
                chars = mapOf('a' to "a", '.' to "dot", '$' to "dollar"),
                specials = mapOf(
                    Double.NaN to "nan",
                    Double.POSITIVE_INFINITY to "inf",
                    Double.NEGATIVE_INFINITY to "-inf",
                ),
            )
            val stored = more.insert(first)

            more.findById(stored._id).shouldNotBeNull().value shouldBe first

            val second = first.copy(floats = mapOf(3.0f to "three"), chars = mapOf('z' to "z"))
            more.save(stored.modify { second })

            more.findById(stored._id).shouldNotBeNull().value shouldBe second
        }

        "a Double beyond the Long range is stored and read back as itself (decision 55)" {
            check(repos.first.name.isNotEmpty())
            doubles.removeAll()

            listOf(1.8446744073709552E19, 1.0E19, 9.223372036854775807E18, 1e20).forEach { d ->
                withClue("$d") {
                    val expected = BigDoubleDoc(d, d, JsonObject(mapOf("n" to JsonPrimitive(d))))
                    val stored = doubles.insert(expected)
                    stored.value shouldBe expected

                    val found = doubles.findById(stored._id).shouldNotBeNull()
                    found.value shouldBe expected

                    doubles.save(found.modify { it.copy(d = d) }).value shouldBe expected
                    doubles.findById(stored._id).shouldNotBeNull().value shouldBe expected
                }
            }
        }

        "an integer beyond Long is not stored: the driver refuses it in a JsonObject, Slumber in an Any (m7)" {
            val (_, bigs) = repos
            val big = BigInteger("123456789012345678901234567890")
            bigs.removeAll()

            // The write side is QUESTION 5, still open after decision 55. Nothing is stored.
            shouldThrow<CodecConfigurationException> {
                bigs.insert(BigDoc(JsonObject(mapOf("n" to JsonPrimitive(big))), null))
            }
            shouldThrow<CodecConfigurationException> {
                bigs.insert(BigDoc(JsonObject(mapOf("n" to JsonPrimitive(BigInteger("12345678901234567890")))), null))
            }
            bigs.findAll().asFlow().firstOrNull() shouldBe null
            shouldThrow<IllegalStateException> { bigs.insert(BigDoc(JsonObject(emptyMap()), big)) }
        }
    }
}
