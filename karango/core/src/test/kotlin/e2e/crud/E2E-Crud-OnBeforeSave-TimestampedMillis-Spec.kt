package io.peekandpoke.karango.e2e.crud

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.longs.shouldBeGreaterThan
import io.kotest.matchers.longs.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.peekandpoke.karango.e2e.database
import io.peekandpoke.karango.e2e.kronos
import io.peekandpoke.karango.testdomain.TestTimestampedMillis
import io.peekandpoke.karango.testdomain.testTimestampedMillis
import io.peekandpoke.ultra.vault.value
import kotlinx.coroutines.delay

@Suppress("ClassName")
class `E2E-Crud-OnBeforeSave-TimestampedMillis-Spec` : StringSpec({

    "Creating a document must set the 'createdMs' and 'updatedMs' timestamps" {

        val coll = database.testTimestampedMillis.apply {
            removeAll()
        }

        val saved = coll.insert(TestTimestampedMillis(name = "Test"))

        val initialCreatedMs = saved.value.createdMs
        val initialUpdatedMs = saved.value.updatedMs

        withClue("createdMs must be set on initial save") {
            initialCreatedMs shouldBeGreaterThan kronos.millisNow() - 1_000
        }

        withClue("updatedMs must be set on initial save") {
            initialUpdatedMs shouldBeGreaterThan kronos.millisNow() - 1_000
        }

        withClue("what was written is what the insert returned") {
            coll.findById(saved._id)!!.value shouldBe saved.value
        }

        delay(100)

        val savedAgain = coll.save(saved)

        withClue("createdMs must NOT be changed on subsequent save") {
            savedAgain.value.createdMs shouldBe initialCreatedMs
        }

        withClue("updatedMs must be changed on subsequent save") {
            savedAgain.value.updatedMs shouldBeGreaterThan initialUpdatedMs + 99
            savedAgain.value.updatedMs shouldBeLessThan initialUpdatedMs + 1_000
        }

        withClue("the update was written") {
            coll.findById(saved._id)!!.value shouldBe savedAgain.value
        }
    }
})
