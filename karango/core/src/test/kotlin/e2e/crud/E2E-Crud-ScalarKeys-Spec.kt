package io.peekandpoke.karango.e2e.crud

import com.arangodb.util.RawJson
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.peekandpoke.karango.doublesBeyondLong
import io.peekandpoke.karango.e2e.createDatabase
import io.peekandpoke.karango.vault.EntityRepository
import io.peekandpoke.karango.vault.KarangoDriver
import io.peekandpoke.ultra.datetime.MpLocalTime
import io.peekandpoke.ultra.reflection.kType
import io.peekandpoke.ultra.slumber.AwakerException
import io.peekandpoke.ultra.slumber.SlumberConfig
import io.peekandpoke.ultra.vault.value
import kotlinx.coroutines.future.await
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.math.BigInteger
import java.time.LocalTime
import kotlin.reflect.typeOf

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

/** A Double that ArangoDB may print as an integer beyond Long (decision 55), in every kind of field. */
data class BigDoubleDoc(
    val d: Double,
    val any: Any?,
    val json: JsonObject,
    val f: Float,
    val n: Number,
    val list: List<Double>,
) {
    companion object {
        fun of(d: Double) =
            BigDoubleDoc(d, d, JsonObject(mapOf("n" to JsonPrimitive(d))), d.toFloat(), d, listOf(1.0, d))
    }
}

/** Time keys, written as their number's text (decision 58). */
data class TimeKeysDoc(val mp: Map<MpLocalTime, String>, val jt: Map<LocalTime, String>)

/** The same document with its keys as stored. */
data class TimeKeysRaw(val mp: Map<String, String>, val jt: Map<String, String>)

/** Non-finite numbers (decision 59). */
data class NonFiniteDoc(val d: Double, val f: Float, val any: Any?, val n: Number)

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

class TimeKeysRepo(driver: KarangoDriver) :
    EntityRepository<TimeKeysDoc>(name = "e2e-time-keys", storedType = kType(), driver = driver)

class TimeKeysRawRepo(driver: KarangoDriver) :
    EntityRepository<TimeKeysRaw>(name = "e2e-time-keys", storedType = kType(), driver = driver)

class NonFiniteRepo(driver: KarangoDriver) :
    EntityRepository<NonFiniteDoc>(name = "e2e-non-finite", storedType = kType(), driver = driver)

class BigIntegerRepo(driver: KarangoDriver) :
    EntityRepository<BigIntegerDoc>(name = "e2e-big-integer", storedType = kType(), driver = driver)

/** ULTRA-00340 strict gate round 1: scalar map keys (MAJOR C) and big integers (m7) through ArangoDB. */
@Suppress("ClassName")
class `E2E-Crud-ScalarKeys-Spec` : StringSpec({

    val (db, driver) = createDatabase { driver ->
        listOf(
            ScalarKeysRepo(driver),
            ScalarKeysRawRepo(driver),
            ScalarKeysMoreRepo(driver),
            BigDoubleRepo(driver),
            TimeKeysRepo(driver),
            TimeKeysRawRepo(driver),
            NonFiniteRepo(driver),
            BigIntegerRepo(driver),
        )
    }

    val keys = db.getRepository<ScalarKeysRepo>()
    val raw = db.getRepository<ScalarKeysRawRepo>()
    val more = db.getRepository<ScalarKeysMoreRepo>()
    val doubles = db.getRepository<BigDoubleRepo>()
    val bigs = db.getRepository<BigIntegerRepo>()
    val times = db.getRepository<TimeKeysRepo>()
    val timesRaw = db.getRepository<TimeKeysRawRepo>()
    val nonFinite = db.getRepository<NonFiniteRepo>()

    /** The stored document as ArangoDB returns it, as JSON text. */
    suspend fun rawText(id: String): String = driver.arangoDb
        .query("RETURN DOCUMENT(@id)", RawJson::class.java, mapOf("id" to id)).await().result.single().get()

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

        listOf(
            1.8446744073709552E19, 1.0E19, 9.223372036854775807E18, 1e20,
            -1.8446744073709552E19, Double.MAX_VALUE, 1e21,
        ).forEach { d ->
            withClue("$d") {
                val expected = BigDoubleDoc.of(d)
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
        doublesBeyondLong(BigInteger.TWO.pow(63), 256) shouldBe 9.223372036854775807E18
        doublesBeyondLong(BigInteger.TWO.pow(63).negate(), 256) shouldBe BigInteger.TWO.pow(63).negate()
        doublesBeyondLong(mapOf("a" to listOf(1L, BigInteger.TWO.pow(64))), 256) shouldBe
                mapOf("a" to listOf(1L, 1.8446744073709552E19))

        val untouched = mapOf("a" to listOf(1L, "x"), "b" to mapOf("c" to 2.5))
        (doublesBeyondLong(untouched, 256) === untouched) shouldBe true
    }

    "the untyped walk reaches every container the codec reads, and no deeper" {
        // The innermost list is enclosed by `enclosing` lists.
        fun nest(enclosing: Int): Any {
            var cur: Any = listOf(BigInteger.TWO.pow(64))
            repeat(enclosing) { cur = listOf(cur) }
            return cur
        }
        fun innermost(data: Any?): Any? = if (data is List<*>) innermost(data.single()) else data

        innermost(doublesBeyondLong(nest(3), 3)) shouldBe 1.8446744073709552E19
        innermost(doublesBeyondLong(nest(4), 3)) shouldBe BigInteger.TWO.pow(64)

        // What the walk leaves is what a codec at the same maxDepth reads, or refuses for its depth.
        val shallow = SlumberConfig.default.copy(maxDepth = 3).codec()
        innermost(shallow.awake(typeOf<Any>(), doublesBeyondLong(nest(3), 3))) shouldBe 1.8446744073709552E19
        val tooDeep = doublesBeyondLong(nest(4), 3)
        shouldThrow<AwakerException> { shallow.awake(typeOf<Any>(), tooDeep) }.reason shouldBe
                "nested deeper than 3 levels (SlumberConfig.maxDepth)"
    }

    "MpLocalTime and LocalTime keys round-trip, and a document written before reads (decision 58)" {
        times.removeAll()
        val first = TimeKeysDoc(
            mp = mapOf(MpLocalTime.of(10, 20, 30, 123) to "a", MpLocalTime.of(0, 0, 0, 0) to "b"),
            jt = mapOf(LocalTime.of(10, 20, 30) to "a"),
        )
        val stored = times.insert(first)
        stored.value shouldBe first
        times.findById(stored._id).shouldNotBeNull().value shouldBe first
        timesRaw.findById(stored._id).shouldNotBeNull().value shouldBe
                TimeKeysRaw(mp = mapOf("37230123" to "a", "0" to "b"), jt = mapOf("37230" to "a"))

        val second = TimeKeysDoc(
            mp = mapOf(MpLocalTime.of(23, 59, 59, 999) to "z"),
            jt = mapOf(LocalTime.NOON to "n"),
        )
        times.save(stored.modify { second }).value shouldBe second
        times.findById(stored._id).shouldNotBeNull().value shouldBe second

        // Master wrote the key as a number, which the driver's JSON prints as the same object key.
        val old = timesRaw.insert(TimeKeysRaw(mp = mapOf("37230123" to "old"), jt = mapOf("43200" to "old")))
        times.findById(old._id).shouldNotBeNull().value shouldBe TimeKeysDoc(
            mp = mapOf(MpLocalTime.of(10, 20, 30, 123) to "old"),
            jt = mapOf(LocalTime.NOON to "old"),
        )
    }

    "a non-finite Double or Float is stored as text by the driver and reads back; Any keeps the text (decision 59)" {
        nonFinite.removeAll()

        listOf(
            Triple(Double.NaN, Float.NaN, "NaN"),
            Triple(Double.POSITIVE_INFINITY, Float.POSITIVE_INFINITY, "Infinity"),
            Triple(Double.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY, "-Infinity"),
        ).forEach { (d, f, text) ->
            withClue(text) {
                // Any reads back the String the driver stored, not the Double (recorded, decision 59).
                val expected = NonFiniteDoc(d, f, text, d)

                val stored = nonFinite.insert(NonFiniteDoc(d, f, d, d))
                stored.value shouldBe expected
                val raw = rawText(stored._id)
                listOf("d", "f", "any", "n").forEach { field -> raw shouldContain """"$field":"$text"""" }

                val found = nonFinite.findById(stored._id).shouldNotBeNull()
                found.value shouldBe expected

                nonFinite.save(found).value shouldBe expected
                nonFinite.findById(stored._id).shouldNotBeNull().value shouldBe expected
                rawText(stored._id) shouldContain """"any":"$text""""
            }
        }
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
