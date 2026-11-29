package io.peekandpoke.karango.e2e.crud

import com.arangodb.model.PersistentIndexOptions
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.peekandpoke.karango.KarangoQueryException
import io.peekandpoke.karango.e2e.createDatabase
import io.peekandpoke.karango.testdomain.TestPerson
import io.peekandpoke.karango.testdomain.TestPersonsRepository
import io.peekandpoke.karango.vault.AqlTypedQuery
import io.peekandpoke.karango.vault.EntityRepository
import io.peekandpoke.karango.vault.KarangoDriver
import io.peekandpoke.ultra.reflection.kType
import io.peekandpoke.ultra.vault.New
import kotlinx.coroutines.future.await
import java.util.UUID

/**
 * A query error leaves no trace of the stored or queried value in its message or stack trace (ULTRA-00300). Arango's
 * own texts quote it: 1210 the conflicting key, a parse error the query text. Needs ArangoDB.
 */
@Suppress("ClassName")
class `E2E-Crud-ErrorMessages-Spec` : StringSpec() {

    /** Its own collection, with a unique index over `name`: a value, as an email would be. */
    class UniqueNamesRepository(driver: KarangoDriver) : EntityRepository<TestPerson>(
        name = "karango-error-messages-unique-names",
        storedType = kType(),
        driver = driver,
    )

    private val driver: KarangoDriver by lazy {
        createDatabase { driver -> listOf(TestPersonsRepository(driver), UniqueNamesRepository(driver)) }.second
    }

    private val persons by lazy { TestPersonsRepository(driver = driver) }

    private val uniqueNames by lazy { UniqueNamesRepository(driver = driver) }

    /** Seeded per JVM, so a value from an earlier run can never make a check pass by accident. */
    private val secret = "karango-secret-${UUID.randomUUID()}"

    private fun KarangoQueryException.shouldNotQuote(value: String, experiment: String) {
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
        "a duplicate _key (1210 on the primary index) does not quote the key" {
            persons.insert(New(_key = secret, value = TestPerson(name = "first")))

            val error = shouldThrow<KarangoQueryException> {
                persons.insert(New(_key = secret, value = TestPerson(name = "second")))
            }

            error.shouldNotQuote(secret, "B1 duplicate _key")
            error.errorNum shouldBe 1210
            error.responseCode shouldBe 409

            withClue("the DSL printed the AQL, every value a bind parameter: it stays, with the parameter names") {
                error.message shouldBe "Error while querying (errorNum 1210, responseCode 409):\n\n" +
                        "${error.query.query}\nwith params [${error.query.vars.keys.joinToString(", ")}]"
                error.message shouldContain "INSERT @"
            }
        }

        "a duplicate value under a unique index (1210) does not quote the value" {
            uniqueNames.removeAll()
            driver.arangoDb.collection(uniqueNames.name)
                .ensurePersistentIndex(listOf("name"), PersistentIndexOptions().unique(true).name("unique-name"))
                .await()

            uniqueNames.insert(TestPerson(name = secret))

            val error = shouldThrow<KarangoQueryException> { uniqueNames.insert(TestPerson(name = secret)) }

            error.shouldNotQuote(secret, "B2 unique index 1210")
            error.errorNum shouldBe 1210
        }

        "a parse error in raw AQL holding a literal does not quote the query text" {
            val raw = AqlTypedQuery.of(kType<Any>(), "FOR d IN `${persons.name}` FILTER d.name == \"$secret\" RETURN")

            val error = shouldThrow<KarangoQueryException> { driver.query(raw).toList() }

            error.shouldNotQuote(secret, "B3 raw AQL parse error")
            error.errorNum shouldBe 1501
            error.message shouldContain "<raw AQL, not shown: it may hold literal values>"
            withClue("the query stays on the exception for code that wants it") {
                error.query shouldBe raw
            }
        }
    }
}
