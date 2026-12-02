package io.peekandpoke.funktor.auth

import com.mongodb.client.model.Filters
import com.mongodb.client.model.Updates
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.peekandpoke.funktor.auth.domain.AuthRecord
import io.peekandpoke.funktor.auth.model.RealmId
import io.peekandpoke.monko.MongoDbConfig
import io.peekandpoke.monko.MonkoDriver
import io.peekandpoke.monko.monko
import io.peekandpoke.ultra.kontainer.Kontainer
import io.peekandpoke.ultra.kontainer.KontainerBuilder
import io.peekandpoke.ultra.reflection.kType
import io.peekandpoke.ultra.security.user.UserId
import io.peekandpoke.ultra.vault.Stored
import org.bson.Document
import org.bson.types.ObjectId

class AuthRecordStorageMonkoSpec : AuthRecordStorageBaseSpec() {

    override fun KontainerBuilder.configureKontainer() {
        monko(MongoDbConfig.forUnitTests)
    }

    override fun FunktorAuthBuilder.configureAuth() {
        useMonko()
    }

    init {
        "a record under a legacy String _id of 24 hex characters is reached by the conditional writes (ULTRA-00376)" {
            // As Monko wrote a caller-given 24-hex key before ULTRA-00376
            val kontainer = createKontainer()
            val authRecords = kontainer.funktorAuth.deps.storage.authRecords
            authRecords.adapter.removeAll()
            val driver = kontainer.get(MonkoDriver::class)
            val key = "5f2b8c1e9d3a4b6c7e8f9b01"

            @Suppress("UNCHECKED_CAST")
            val written = driver.codec.slumber(
                kType<AuthRecord>().type, AuthRecord.PendingActivation(RealmId("realm"), UserId("owner1")),
            ) as Map<String, Any?>
            driver.insertOne("system_auth_records", Document(written).append("_id", key))
            authRecords.create(AuthRecord.PendingActivation(RealmId("realm"), UserId("owner1")))

            val id = "system_auth_records/$key"

            authRecords.removeAllByOwner(
                AuthRecord.PendingActivation, RealmId("realm"), UserId("owner1"), exceptId = id,
            ).count shouldBe 1L

            val legacy = authRecords.findAllByOwner(AuthRecord.PendingActivation, RealmId("realm"), UserId("owner1"))
                .single()
            legacy._id shouldBe id

            @Suppress("UNCHECKED_CAST")
            val claimed = authRecords.replaceIfClaimedBy(
                (legacy as Stored<AuthRecord.PendingActivation>)
                    .modify { it.copy(claimedBy = AuthRecord.PendingActivation.CLAIMED_BY_SSO) },
                expected = null,
            ).shouldNotBeNull()

            authRecords.removeIfClaimedBy(claimed._id, expected = AuthRecord.PendingActivation.CLAIMED_BY_SSO)
                .shouldBe(true)
            authRecords.findAllByOwner(AuthRecord.PendingActivation, RealmId("realm"), UserId("owner1"))
                .shouldBe(emptyList())
        }
    }

    override suspend fun Kontainer.stripClaimedBy(key: String) {
        val bsonId: Any = if (ObjectId.isValid(key)) ObjectId(key) else key
        get(MonkoDriver::class).database.getCollection<Document>("system_auth_records")
            .updateOne(Filters.eq("_id", bsonId), Updates.unset("claimedBy"))
            .matchedCount shouldBe 1L
    }
}
