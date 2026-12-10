package io.peekandpoke.karango.e2e.crud

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.peekandpoke.karango.doublesBeyondLong
import io.peekandpoke.karango.e2e.createDatabase
import io.peekandpoke.karango.vault.EntityRepository
import io.peekandpoke.karango.vault.KarangoDriver
import io.peekandpoke.ultra.reflection.kType
import io.peekandpoke.ultra.vault.value
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.math.BigInteger

private const val SCALAR_KEYS_COLLECTION = "e2e-scalar-keys"

enum class ScalarKeyColor { Red, Green }

/** Maps whose keys are written as text (ULTRA-00340 F5). */
data class ScalarKeysDoc(
    val ints: Map<Int, String>,
    val longs: Map<Long, String>,
    val doubles: Map<Double, String>,
    val bools: Map<Boolean, String>,
    val enums: Map<ScalarKeyColor, String>,
)

/** The same document with its keys as stored. */
data class ScalarKeysRaw(
    val ints: Map<String, String>,
    val longs: Map<String, String>,
    val doubles: Map<String, String>,
    val bools: Map<String, String>,
    val enums: Map<String, String>,
)

/** Float, Char and the special Double keys (strict gate round 2, m-4). */
data class ScalarKeysMoreDoc(
    val floats: Map<Float, String>,
    val chars: Map<Char, String>,
    val specials: Map<Double, String>,
)

/** A Double that ArangoDB may print as an integer beyond Long (strict gate round 2, decision 55). */
data class BigDoubleDoc(val d: Double, val any: Any?, val json: JsonObject)

/** An integer beyond Long in a JsonObject field and in an Any field (strict gate round 1, m7). */
data class BigIntegerDoc(val json: JsonObject, val any: Any?)

class ScalarKeysRepo(driver: KarangoDriver) :
    EntityRepository<ScalarKeysDoc>(name = SCALAR_KEYS_COLLECTION, storedType = kType(), driver = driver)

class ScalarKeysRawRepo(driver: KarangoDriver) :
    EntityRepository<ScalarKeysRaw>(name = SCALAR_KEYS_COLLECTION, storedType = kType(), driver = driver)

class ScalarKeysMoreRepo(driver: KarangoDriver) :
    EntityRepository<ScalarKeysMoreDoc>(name = "e2e-scalar-keys-more", storedType = kType(), driver = driver)

class BigDoubleRepo(driver: KarangoDriver) :
    EntityRepository<BigDoubleDoc>(name = "e2e-big-doubles", storedType = kType(), driver = driver)

class BigIntegerRepo(driver: KarangoDriver) :
    EntityRepository<BigIntegerDoc>(name = "e2e-big-integer", storedType = kType(), driver = driver)

/** ULTRA-00340 strict gate round 1: scalar map keys (MAJOR C) and big integers (m7) through ArangoDB. */
@Suppress("ClassName")
class `E2E-Crud-ScalarKeys-Spec` : StringSpec({

    val (db, _) = createDatabase { driver ->
        listOf(
            ScalarKeysRepo(driver),
            ScalarKeysRawRepo(driver),
            ScalarKeysMoreRepo(driver),
            BigDoubleRepo(driver),
            BigIntegerRepo(driver),
        )
    }

    val keys = db.getRepository<ScalarKeysRepo>()
    val raw = db.getRepository<ScalarKeysRawRepo>()
    val more = db.getRepository<ScalarKeysMoreRepo>()
    val doubles = db.getRepository<BigDoubleRepo>()
    val bigs = db.getRepository<BigIntegerRepo>()

    val doc = ScalarKeysDoc(
        ints = mapOf(1 to "one", -2 to "minus two"),
        longs = mapOf(Long.MAX_VALUE to "max"),
        doubles = mapOf(1.5 to "one and a half", -0.25 to "minus a quarter", 3.0 to "three"),
        bools = mapOf(true to "yes", false to "no"),
        enums = mapOf(ScalarKeyColor.Red to "r", ScalarKeyColor.Green to "g"),
    )

    "scalar map keys are stored as text and read back equal" {
        keys.removeAll()
        val stored = keys.insert(doc)

        keys.findById(stored._id).shouldNotBeNull().value shouldBe doc

        raw.findById(stored._id).shouldNotBeNull().value shouldBe ScalarKeysRaw(
            ints = mapOf("1" to "one", "-2" to "minus two"),
            longs = mapOf("9223372036854775807" to "max"),
            doubles = mapOf("1.5" to "one and a half", "-0.25" to "minus a quarter", "3.0" to "three"),
            bools = mapOf("true" to "yes", "false" to "no"),
            enums = mapOf("Red" to "r", "Green" to "g"),
        )

        // Saved over the existing document (m-4).
        val changed = doc.copy(ints = mapOf(3 to "three"), doubles = mapOf(-1.5 to "minus one and a half"))
        keys.save(stored.modify { changed })

        keys.findById(stored._id).shouldNotBeNull().value shouldBe changed
        raw.findById(stored._id).shouldNotBeNull().value.doubles shouldBe mapOf("-1.5" to "minus one and a half")
    }

    "Float, Char, NaN and Infinity keys round-trip, inserted and saved over (m-4)" {
        more.removeAll()
        val first = ScalarKeysMoreDoc(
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

    "a Double ArangoDB prints as an integer beyond Long reads back as itself, in Any and JsonObject too" {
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

    "an integer beyond Long from the driver's untyped read is the nearest Double, everything else as it was" {
        doublesBeyondLong(BigInteger.TWO.pow(63)) shouldBe 9.223372036854775807E18
        doublesBeyondLong(BigInteger.TWO.pow(63).negate()) shouldBe BigInteger.TWO.pow(63).negate()
        doublesBeyondLong(mapOf("a" to listOf(1L, BigInteger.TWO.pow(64)))) shouldBe
                mapOf("a" to listOf(1L, 1.8446744073709552E19))

        val untouched = mapOf("a" to listOf(1L, "x"), "b" to mapOf("c" to 2.5))
        (doublesBeyondLong(untouched) === untouched) shouldBe true
    }

    "an integer beyond Long in a JsonObject is stored as a double by ArangoDB, read and saved as one" {
        bigs.removeAll()
        val near = JsonObject(mapOf("n" to JsonPrimitive(1.2345678901234567E19)))

        val big = JsonObject(mapOf("n" to JsonPrimitive(BigInteger("12345678901234567890"))))
        val stored = bigs.insert(BigIntegerDoc(big, null))
        stored.value.json shouldBe near

        val found = bigs.findById(stored._id).shouldNotBeNull()
        found.value.json shouldBe near

        bigs.save(found.modify { it }).value.json shouldBe near
        bigs.findById(stored._id).shouldNotBeNull().value.json shouldBe near
    }

    "an integer beyond Long in a JsonObject is stored ROUNDED by ArangoDB; Slumber refuses it in an Any (m7)" {
        val big = BigInteger("123456789012345678901234567890")
        bigs.removeAll()

        // The silent rounding on write is QUESTION 5, still open after decision 55.
        val stored = bigs.insert(BigIntegerDoc(JsonObject(mapOf("n" to JsonPrimitive(big))), null))
        bigs.findById(stored._id).shouldNotBeNull().value.json shouldBe
                JsonObject(mapOf("n" to JsonPrimitive(1.2345678901234566E29)))

        shouldThrow<IllegalStateException> { bigs.insert(BigIntegerDoc(JsonObject(emptyMap()), big)) }
    }
})
