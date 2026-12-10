package io.peekandpoke.karango.e2e.crud

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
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

/** An integer beyond Long in a JsonObject field and in an Any field (strict gate round 1, m7). */
data class BigIntegerDoc(val json: JsonObject, val any: Any?)

class ScalarKeysRepo(driver: KarangoDriver) :
    EntityRepository<ScalarKeysDoc>(name = SCALAR_KEYS_COLLECTION, storedType = kType(), driver = driver)

class ScalarKeysRawRepo(driver: KarangoDriver) :
    EntityRepository<ScalarKeysRaw>(name = SCALAR_KEYS_COLLECTION, storedType = kType(), driver = driver)

class BigIntegerRepo(driver: KarangoDriver) :
    EntityRepository<BigIntegerDoc>(name = "e2e-big-integer", storedType = kType(), driver = driver)

/** ULTRA-00340 strict gate round 1: scalar map keys (MAJOR C) and big integers (m7) through ArangoDB. */
@Suppress("ClassName")
class `E2E-Crud-ScalarKeys-Spec` : StringSpec({

    val (db, _) = createDatabase { driver ->
        listOf(ScalarKeysRepo(driver), ScalarKeysRawRepo(driver), BigIntegerRepo(driver))
    }

    val keys = db.getRepository<ScalarKeysRepo>()
    val raw = db.getRepository<ScalarKeysRawRepo>()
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
    }

    "an integer beyond Long in a JsonObject is stored ROUNDED by ArangoDB; Slumber refuses it in an Any (m7)" {
        val big = BigInteger("123456789012345678901234567890")
        bigs.removeAll()

        // Recorded, no semantics changed: decision 54 refuses it on read; the silent rounding on write is a QUESTION.
        val stored = bigs.insert(BigIntegerDoc(JsonObject(mapOf("n" to JsonPrimitive(big))), null))
        bigs.findById(stored._id).shouldNotBeNull().value.json shouldBe
                JsonObject(mapOf("n" to JsonPrimitive(1.2345678901234566E29)))

        shouldThrow<IllegalStateException> { bigs.insert(BigIntegerDoc(JsonObject(emptyMap()), big)) }
    }
})
