package io.peekandpoke.monko

import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.shouldBe
import org.bson.BsonArray
import org.bson.BsonObjectId
import org.bson.BsonString
import org.bson.types.ObjectId

/** ULTRA-00376: the form a key is written in, the forms its `_id` may have, and the filters built from them. */
class MonkoDriverIdFormsSpec : FreeSpec() {

    init {
        "idForms" - {

            "a lower-case key of 24 hex characters: the String, its upper case and the ObjectId" {
                val hex = "deadbeef0123456789abcdef"

                MonkoDriver.idForms(hex) shouldBe listOf(hex, hex.uppercase(), ObjectId(hex))
            }

            "an upper-case key of 24 hex characters: the String, its lower case and the ObjectId" {
                val hex = "DEADBEEF0123456789ABCDEF"

                MonkoDriver.idForms(hex) shouldBe listOf(hex, hex.lowercase(), ObjectId(hex.lowercase()))
            }

            "a mixed-case key of 24 hex characters: as given, lower, upper and the ObjectId" {
                val hex = "DeadBeef0123456789abcdef"

                MonkoDriver.idForms(hex) shouldBe
                        listOf(hex, hex.lowercase(), hex.uppercase(), ObjectId(hex.lowercase()))
            }

            "any other key: the String only" {
                for (key in listOf("my-key", "", "abcdef", "gggggggggggggggggggggggg", "deadbeef0123456789abcdef0", "a/b")) {
                    MonkoDriver.idForms(key) shouldBe listOf(key)
                }
            }
        }

        "canonicalKey" - {

            "a 24-hex key all in one case in lower case, a mixed-case one none, any other key as it is" {
                MonkoDriver.canonicalKey("DEADBEEF0123456789ABCDEF") shouldBe "deadbeef0123456789abcdef"
                MonkoDriver.canonicalKey("deadbeef0123456789abcdef") shouldBe "deadbeef0123456789abcdef"
                MonkoDriver.canonicalKey("DeadBeef0123456789abcdef") shouldBe null
                MonkoDriver.canonicalKey("My-Key") shouldBe "My-Key"
                MonkoDriver.canonicalKey("GGGGGGGGGGGGGGGGGGGGGGGG") shouldBe "GGGGGGGGGGGGGGGGGGGGGGGG"
            }
        }

        "storedId" - {

            "a key of 24 hex characters, in either case: its ObjectId" {
                MonkoDriver.storedId("deadbeef0123456789abcdef") shouldBe ObjectId("deadbeef0123456789abcdef")
                MonkoDriver.storedId("DEADBEEF0123456789ABCDEF") shouldBe ObjectId("deadbeef0123456789abcdef")
            }

            "any other key: the String" {
                for (key in listOf("my-key", "", "gggggggggggggggggggggggg", "deadbeef0123456789abcdef0")) {
                    MonkoDriver.storedId(key) shouldBe key
                }
            }
        }

        "idFilter" - {

            "a key of 24 hex characters: \$in over every form" {
                val hex = "deadbeef0123456789abcdef"
                val filter = MonkoDriver.idFilter(hex).toBsonDocument()

                filter["_id"]!!.asDocument()["\$in"] shouldBe
                        BsonArray(listOf(BsonString(hex), BsonString(hex.uppercase()), BsonObjectId(ObjectId(hex))))
            }

            "any other key: plain equality" {
                MonkoDriver.idFilter("my-key").toBsonDocument()["_id"] shouldBe BsonString("my-key")
            }
        }

        "idNotIn" - {

            "\$nin over every form of every key" {
                val hex = "deadbeef0123456789abcdef"
                val filter = MonkoDriver.idNotIn(listOf(hex, "my-key")).toBsonDocument()

                filter["_id"]!!.asDocument()["\$nin"] shouldBe BsonArray(
                    listOf(BsonString(hex), BsonString(hex.uppercase()), BsonObjectId(ObjectId(hex)), BsonString("my-key"))
                )
            }
        }
    }
}
