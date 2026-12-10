package io.peekandpoke.karango.e2e.crud

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.peekandpoke.karango.e2e.createDatabase
import io.peekandpoke.karango.vault.EntityRepository
import io.peekandpoke.karango.vault.KarangoDriver
import io.peekandpoke.ultra.reflection.kType
import io.peekandpoke.ultra.slumber.AwakerException
import io.peekandpoke.ultra.vault.value

private const val STRICT_COLLECTION = "e2e-strict-read"

/** What an earlier version, or another writer, may have stored: any age, any tags. */
data class StrictWritten(val name: String, val age: Any?, val tags: List<Any?>)

/** A document without the fields with defaults. */
data class StrictWrittenBare(val name: String)

/** The type read back. */
data class StrictProfile(val name: String, val age: Int? = 7, val tags: List<String> = emptyList())

class StrictWrittenRepo(driver: KarangoDriver) :
    EntityRepository<StrictWritten>(name = STRICT_COLLECTION, storedType = kType(), driver = driver)

class StrictWrittenBareRepo(driver: KarangoDriver) :
    EntityRepository<StrictWrittenBare>(name = STRICT_COLLECTION, storedType = kType(), driver = driver)

class StrictProfileRepo(driver: KarangoDriver) :
    EntityRepository<StrictProfile>(name = STRICT_COLLECTION, storedType = kType(), driver = driver)

/**
 * ULTRA-00340 batch F3, decisions 1 and 9: stored documents read strictly. A present but unreadable value under a
 * nullable or defaulted field fails to load; an absent key takes the default; a stored null stays null.
 */
@Suppress("ClassName")
class `E2E-Crud-StrictRead-Spec` : StringSpec({

    val (db, _) = createDatabase { driver ->
        listOf(StrictWrittenRepo(driver), StrictWrittenBareRepo(driver), StrictProfileRepo(driver))
    }

    val written = db.getRepository<StrictWrittenRepo>()
    val bare = db.getRepository<StrictWrittenBareRepo>()
    val profiles = db.getRepository<StrictProfileRepo>()

    "an unreadable value under a nullable field with a default no longer loads (was null)" {
        written.removeAll()
        val stored = written.insert(StrictWritten("n", "x", emptyList()))

        shouldThrow<AwakerException> { profiles.findById(stored._id) }.path shouldBe "root.age"
    }

    "one unreadable element of a defaulted list no longer loads (was the empty default)" {
        written.removeAll()
        val stored = written.insert(StrictWritten("n", 1, listOf("a", mapOf("x" to 1))))

        shouldThrow<AwakerException> { profiles.findById(stored._id) }.path shouldBe "root.tags[1]"
    }

    "an absent key takes the default (was null for a nullable field), a stored null stays null" {
        written.removeAll()
        val absent = bare.insert(StrictWrittenBare("n"))
        val nulled = written.insert(StrictWritten("n", null, listOf("a")))

        profiles.findById(absent._id).shouldNotBeNull().value shouldBe StrictProfile("n", 7, emptyList())
        profiles.findById(nulled._id).shouldNotBeNull().value shouldBe StrictProfile("n", null, listOf("a"))
    }
})
