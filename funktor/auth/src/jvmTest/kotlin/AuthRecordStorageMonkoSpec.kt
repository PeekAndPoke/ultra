package io.peekandpoke.funktor.auth

import com.mongodb.client.model.Filters
import com.mongodb.client.model.Updates
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.peekandpoke.funktor.auth.domain.AuthRecord
import io.peekandpoke.funktor.auth.domain.TokenHash
import io.peekandpoke.funktor.auth.model.RealmId
import io.peekandpoke.funktor.auth.provider.EmailAndPasswordAuth
import io.peekandpoke.monko.MongoDbConfig
import io.peekandpoke.monko.MonkoDriver
import io.peekandpoke.monko.monko
import io.peekandpoke.ultra.kontainer.Kontainer
import io.peekandpoke.ultra.kontainer.KontainerBuilder
import io.peekandpoke.ultra.reflection.kType
import io.peekandpoke.ultra.security.user.OrgId
import io.peekandpoke.ultra.security.user.UserId
import io.peekandpoke.ultra.vault.Stored
import kotlinx.coroutines.flow.toList
import org.bson.Document
import org.bson.types.ObjectId
import kotlin.time.Duration.Companion.hours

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

    init {
        "of a record stored both as a legacy String and as the ObjectId, the conditional writes act on the ObjectId" {
            val kontainer = createKontainer()
            val authRecords = kontainer.funktorAuth.deps.storage.authRecords
            authRecords.adapter.removeAll()
            val driver = kontainer.get(MonkoDriver::class)
            val raw = driver.database.getCollection<Document>("system_auth_records")
            val key = "5f2b8c1e9d3a4b6c7e8f9b02"

            @Suppress("UNCHECKED_CAST")
            val written = driver.codec.slumber(
                kType<AuthRecord>().type, AuthRecord.PendingActivation(RealmId("realm"), UserId("owner1")),
            ) as Map<String, Any?>
            raw.insertOne(Document(written).append("_id", ObjectId(key)))
            raw.insertOne(Document(written).append("_id", key))

            suspend fun claimedBy(id: Any): Any? =
                raw.find(Filters.eq("_id", id)).toList().singleOrNull()?.get("claimedBy")

            @Suppress("UNCHECKED_CAST")
            val read = authRecords.findAllByOwner(AuthRecord.PendingActivation, RealmId("realm"), UserId("owner1"))
                .first() as Stored<AuthRecord.PendingActivation>

            authRecords.replaceIfClaimedBy(
                read.modify { it.copy(claimedBy = AuthRecord.PendingActivation.CLAIMED_BY_SSO) }, expected = null,
            ).shouldNotBeNull()
            claimedBy(ObjectId(key)) shouldBe AuthRecord.PendingActivation.CLAIMED_BY_SSO
            claimedBy(key) shouldBe null

            // Another pair, both unclaimed: the remove judges the ObjectId copy, and takes the String copy with it
            val other = "5f2b8c1e9d3a4b6c7e8f9b03"
            raw.insertOne(Document(written).append("_id", ObjectId(other)))
            raw.insertOne(Document(written).append("_id", other))

            authRecords.removeIfClaimedBy("system_auth_records/$other", expected = null) shouldBe true
            raw.countDocuments(Filters.eq("_id", ObjectId(other))) shouldBe 0L
            raw.countDocuments(Filters.eq("_id", other)) shouldBe 0L
        }
    }

    init {
        "a pair whose ObjectId copy is claimed and String copy is not: the conditional writes judge the ObjectId copy" {
            val kontainer = createKontainer()
            val authRecords = kontainer.funktorAuth.deps.storage.authRecords
            authRecords.adapter.removeAll()
            val driver = kontainer.get(MonkoDriver::class)
            val raw = driver.database.getCollection<Document>("system_auth_records")
            val key = "5f2b8c1e9d3a4b6c7e8f9b04"

            suspend fun seed(claimedBy: String?, id: Any) {
                @Suppress("UNCHECKED_CAST")
                val written = driver.codec.slumber(
                    kType<AuthRecord>().type,
                    AuthRecord.PendingActivation(RealmId("realm"), UserId("owner1"), claimedBy = claimedBy),
                ) as Map<String, Any?>
                raw.insertOne(Document(written).append("_id", id))
            }

            seed(AuthRecord.PendingActivation.CLAIMED_BY_SSO, ObjectId(key))
            seed(null, key)

            val stored = Stored(
                value = AuthRecord.PendingActivation(RealmId("realm"), UserId("owner1")),
                _id = "system_auth_records/$key", _key = key, _rev = "",
            )

            // The record (the ObjectId copy) is claimed: a claim expecting it unclaimed loses
            authRecords.replaceIfClaimedBy(
                stored.modify { it.copy(claimedBy = AuthRecord.PendingActivation.CLAIMED_BY_RETIRE) }, expected = null,
            ).shouldBeNull()
            authRecords.removeIfClaimedBy(stored._id, expected = null) shouldBe false
            raw.countDocuments() shouldBe 2L

            // Removed as claimed: no copy of the record is left to be read
            authRecords.removeIfClaimedBy(stored._id, expected = AuthRecord.PendingActivation.CLAIMED_BY_SSO)
                .shouldBe(true)
            raw.countDocuments() shouldBe 0L
        }

        "selectOrg with an org-selection token stored in both forms passes the single-use check" {
            val kontainer = createKontainer()
            val deps = kontainer.funktorAuth.deps
            deps.storage.authRecords.adapter.removeAll()
            val driver = kontainer.get(MonkoDriver::class)
            val raw = driver.database.getCollection<Document>("system_auth_records")
            val key = "5f2b8c1e9d3a4b6c7e8f9b06"

            @Suppress("UNCHECKED_CAST")
            val written = driver.codec.slumber(
                kType<AuthRecord>().type,
                AuthRecord.OrgSelectionToken(
                    RealmId("test-realm"), UserId("test_users/one"),
                    expiresAt = deps.kronos.instantNow().plus(1.hours).toEpochSeconds(),
                    tokenHash = TokenHash.of("pick"),
                ),
            ) as Map<String, Any?>
            raw.insertOne(Document(written).append("_id", ObjectId(key)))
            raw.insertOne(Document(written).append("_id", key))

            var loaded = false
            shouldThrow<AuthError> {
                MinimalTestRealm(getDeps = { deps }, onLoadUserById = { loaded = true; null })
                    .selectOrg(selectionToken = "pick", orgId = OrgId("orgs/one"))
            }

            // Past the single-use check: the remove of both copies counted as consuming the token
            loaded shouldBe true
            raw.countDocuments() shouldBe 0L
        }

        "removeAuthRecord of a record stored in both forms reports it removed" {
            val kontainer = createKontainer()
            val authRecords = kontainer.funktorAuth.deps.storage.authRecords
            authRecords.adapter.removeAll()
            val driver = kontainer.get(MonkoDriver::class)
            val raw = driver.database.getCollection<Document>("system_auth_records")
            val key = "5f2b8c1e9d3a4b6c7e8f9b05"

            @Suppress("UNCHECKED_CAST")
            val written = driver.codec.slumber(
                kType<AuthRecord>().type, AuthRecord.PendingActivation(RealmId("realm"), UserId("owner1")),
            ) as Map<String, Any?>
            raw.insertOne(Document(written).append("_id", ObjectId(key)))
            raw.insertOne(Document(written).append("_id", key))

            EmailAndPasswordAuth.Services(kontainer.funktorAuth.deps).removeAuthRecord("system_auth_records/$key")
                .shouldBe(true)
            raw.countDocuments() shouldBe 0L
        }
    }

    override suspend fun Kontainer.stripClaimedBy(key: String) {
        val bsonId: Any = if (ObjectId.isValid(key)) ObjectId(key) else key
        get(MonkoDriver::class).database.getCollection<Document>("system_auth_records")
            .updateOne(Filters.eq("_id", bsonId), Updates.unset("claimedBy"))
            .matchedCount shouldBe 1L
    }
}
