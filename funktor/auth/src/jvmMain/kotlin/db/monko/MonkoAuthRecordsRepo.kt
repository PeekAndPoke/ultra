package io.peekandpoke.funktor.auth.db.monko

import com.mongodb.client.model.Filters
import com.mongodb.client.model.ReplaceOptions
import com.mongodb.client.model.Sorts
import com.mongodb.client.model.Updates
import io.peekandpoke.funktor.auth.AuthRecordStorage
import io.peekandpoke.funktor.auth.domain.AuthRecord
import io.peekandpoke.funktor.auth.domain.TokenHash
import io.peekandpoke.funktor.auth.domain.createdAt
import io.peekandpoke.funktor.auth.domain.expiresAt
import io.peekandpoke.funktor.auth.domain.ownerId
import io.peekandpoke.funktor.auth.domain.realm
import io.peekandpoke.funktor.auth.domain.token
import io.peekandpoke.funktor.auth.domain.tokenHash
import io.peekandpoke.funktor.auth.model.RealmId
import io.peekandpoke.funktor.core.fixtures.RepoFixtureLoader
import io.peekandpoke.monko.MonkoDriver
import io.peekandpoke.monko.MonkoIndexBuilder
import io.peekandpoke.monko.MonkoRepository
import io.peekandpoke.monko.lang._type
import io.peekandpoke.monko.lang.dsl.and
import io.peekandpoke.monko.lang.dsl.desc
import io.peekandpoke.monko.lang.dsl.eq
import io.peekandpoke.monko.lang.dsl.toFieldPath
import io.peekandpoke.ultra.datetime.MpInstant
import io.peekandpoke.ultra.datetime.ts
import io.peekandpoke.ultra.reflection.kType
import io.peekandpoke.ultra.security.user.UserId
import io.peekandpoke.ultra.vault.RemoveResult
import io.peekandpoke.ultra.vault.Repository
import io.peekandpoke.ultra.vault.Stored
import io.peekandpoke.ultra.vault.firstOrNull
import io.peekandpoke.ultra.vault.hooks.TimestampedHook
import io.peekandpoke.ultra.vault.keyIn
import io.peekandpoke.ultra.vault.keyInForRemove
import io.peekandpoke.ultra.vault.requireValidIds
import org.bson.Document
import org.bson.types.ObjectId
import java.util.Date

class MonkoAuthRecordsRepo(
    name: String = "system_auth_records",
    driver: MonkoDriver,
    onAfterSaves: List<AuthRecordStorage.OnAfterSave>,
    timestamped: TimestampedHook,
) : AuthRecordStorage.Adapter.Vault.Repo, MonkoRepository<AuthRecord>(
    name = name,
    storedType = kType(),
    // Holds credentials (password hashes, token and session hashes): insights records these queries without their values (ULTRA-00171)
    driver = driver.withholdingQueryValues(),
    hooks = Repository.Hooks
        .of(onAfterSaves)
        .plus(timestamped.onBeforeSave())
) {
    class Fixtures(repo: MonkoAuthRecordsRepo) : RepoFixtureLoader<AuthRecord>(repo)

    private companion object {
        /** Fields of [AuthRecord.Session] only, so the typed DSL has no path to them. */
        const val PERMISSION_VERSION = "permissionVersion"
        const val LAST_SEEN_AT = "lastSeenAt"
    }

    override fun MonkoIndexBuilder<AuthRecord>.buildIndexes() {
        persistentIndex {
            field { it.realm }
            field { it.ownerId }
            field { it._type }
        }

        // The expiry sweep: markers of one realm by age.
        persistentIndex {
            field { it.realm }
            field { it._type }
            field { it.createdAt.ts }
        }

        // The one-shot lookup by its hash.
        persistentIndex {
            field { it.tokenHash }
        }

        // A permission bump of a user in every realm (no realm to lead with)
        persistentIndex {
            field { it.ownerId }
            field { it._type }
        }

        // Culls expired records; `hasNotExpired()` in AuthRecordStorage still guards reads until the server does.
        ttlIndex {
            fromEpochSeconds { it.expiresAt }
            expireAfter(0)
        }
    }

    override suspend fun findLatest(realm: RealmId, type: String, owner: UserId): Stored<AuthRecord>? {
        val found = find { r ->
            filter(
                and(
                    r._type eq type,
                    r.realm eq realm,
                    r.ownerId eq owner,
                )
            )
            sort(r.createdAt.ts.desc)
            limit(1)
        }

        return found.firstOrNull()
    }

    override suspend fun findByToken(realm: RealmId, type: String, token: String): Stored<AuthRecord>? {
        val found = find { r ->
            filter(
                and(
                    r._type eq type,
                    r.realm eq realm,
                    r.token eq token,
                )
            )
            limit(1)
        }

        return found.firstOrNull()
    }

    override suspend fun findByTokenHash(realm: RealmId, type: String, hash: TokenHash): Stored<AuthRecord>? {
        val found = find { r ->
            filter(
                and(
                    r._type eq type,
                    r.realm eq realm,
                    r.tokenHash eq hash,
                )
            )
            limit(1)
        }

        return found.firstOrNull()
    }

    override suspend fun findAllByOwner(
        realm: RealmId, type: String, owner: UserId,
    ): List<Stored<AuthRecord>> {
        val cursor = find { r ->
            filter(
                and(
                    r._type eq type,
                    r.realm eq realm,
                    r.ownerId eq owner,
                )
            )
            sort(r.createdAt.ts.desc)
        }
        return cursor.toList()
    }

    override suspend fun removeAllByOwner(
        realm: RealmId, type: String, owner: UserId, exceptId: String?,
    ): RemoveResult {
        val coll = driver.database.getCollection<Map<String, Any?>>(name)

        val filters = mutableListOf(
            Filters.eq(repoExpr._type.toFieldPath(), type),
            Filters.eq(repoExpr.realm.toFieldPath(), realm.value),
            Filters.eq(repoExpr.ownerId.toFieldPath(), owner.value),
        )
        // Stored._id is "$collection/$key"; the Mongo _id is an ObjectId (auto-generated) or the raw string key. An
        // id of another collection excepts nothing, as on Karango, which compares the full _id (ULTRA-00111).
        exceptId?.keyIn(name)?.let { key ->
            filters.add(Filters.ne("_id", bsonIdOf(key)))
        }

        val result = driver.sanitisingErrors(name, "deleteMany") { coll.deleteMany(Filters.and(filters)) }
        return RemoveResult(count = result.deletedCount, query = null)
    }

    override suspend fun removeAllOfOwner(realm: RealmId, owner: UserId, exceptType: String?): RemoveResult {
        val coll = driver.database.getCollection<Map<String, Any?>>(name)

        val filters = mutableListOf(
            Filters.eq(repoExpr.realm.toFieldPath(), realm.value),
            Filters.eq(repoExpr.ownerId.toFieldPath(), owner.value),
        )
        if (exceptType != null) {
            filters.add(Filters.ne(repoExpr._type.toFieldPath(), exceptType))
        }

        val result = driver.sanitisingErrors(name, "deleteMany") { coll.deleteMany(Filters.and(filters)) }
        return RemoveResult(count = result.deletedCount, query = null)
    }

    override suspend fun findCreatedBefore(
        realm: RealmId, type: String, before: MpInstant, orClaimedBy: String?, after: MpInstant?, limit: Int,
    ): List<Stored<AuthRecord>> {
        val createdAt = repoExpr.createdAt.ts.toFieldPath()
        val aged = Filters.lt(createdAt, before.toEpochMillis())

        val filter = Filters.and(
            listOfNotNull(
                Filters.eq(repoExpr._type.toFieldPath(), type),
                Filters.eq(repoExpr.realm.toFieldPath(), realm.value),
                // `claimedBy` lives on one record type only, so it is addressed by name.
                orClaimedBy?.let { Filters.or(aged, Filters.eq("claimedBy", it)) } ?: aged,
                after?.let { Filters.gt(createdAt, it.toEpochMillis()) },
            )
        )

        val cursor = find { _ ->
            filter(filter)
            sort(Sorts.ascending(createdAt))
            limit(limit)
        }
        return cursor.toList()
    }

    override suspend fun <T : AuthRecord> replaceIfClaimedBy(
        stored: Stored<T>, expected: String?, expectedResends: Int?,
    ): Stored<T>? {
        stored.requireValidIds(name)

        // As the sealed AuthRecord, so the document carries its `_type` exactly like an inserted one.
        @Suppress("UNCHECKED_CAST")
        val document = Document(driver.codec.slumber(kType<AuthRecord>().type, stored.resolve()) as Map<String, Any?>)
        val bsonId = bsonIdOf(stored._key)
        document["_id"] = bsonId
        // The Date copy that the TTL index covers, as insert and save write it
        withTtlDate(document)

        val coll = driver.database.getCollection<Document>(name)
        val filter = claimedBy(bsonId, expected, expectedResends)
        val options = ReplaceOptions().upsert(false)

        val result = driver.sanitisingErrors(name, "replaceOne", fieldNameChecks = true) {
            coll.replaceOne(filter, document, options)
        }

        return stored.takeIf { result.matchedCount == 1L }
    }

    override suspend fun removeIfClaimedBy(id: String, expected: String?): RemoveResult {
        val key = id.keyInForRemove(name) ?: return RemoveResult(count = 0, query = null)

        val result = driver.sanitisingErrors(name, "deleteOne") {
            driver.database.getCollection<Document>(name)
                .deleteOne(claimedBy(bsonIdOf(key), expected))
        }

        return RemoveResult(count = result.deletedCount, query = null)
    }

    override suspend fun bumpSessionVersions(realm: RealmId?, owners: Collection<UserId>): Long {
        if (owners.isEmpty()) return 0

        val filter = Filters.and(
            listOfNotNull(
                Filters.eq(repoExpr._type.toFieldPath(), AuthRecord.Session.identifier),
                Filters.`in`(repoExpr.ownerId.toFieldPath(), owners.map { it.value }.distinct()),
                realm?.let { Filters.eq(repoExpr.realm.toFieldPath(), it.value) },
            )
        )

        // `$inc` on a missing field (a row written before it existed) sets it to 1
        val result = driver.sanitisingErrors(name, "updateMany") {
            driver.database.getCollection<Document>(name).updateMany(filter, Updates.inc(PERMISSION_VERSION, 1L))
        }

        return result.modifiedCount
    }

    override suspend fun updateSession(id: String, lastSeenAt: MpInstant?, expiresAt: Long?): Boolean {
        val key = id.keyInForRemove(name) ?: return false

        val updates = listOfNotNull(
            lastSeenAt?.let {
                @Suppress("UNCHECKED_CAST")
                Updates.set(LAST_SEEN_AT, Document(driver.codec.slumber(kType<MpInstant>().type, it) as Map<String, Any?>))
            },
            expiresAt?.let { Updates.set(repoExpr.expiresAt.toFieldPath(), it) },
            // The Date copy the TTL index covers moves with `expiresAt`, see MonkoRepository.withTtlDate
            expiresAt?.let { Updates.set(MonkoIndexBuilder.TtlIndexBuilder.DATE_FIELD, Date(it * 1000)) },
        )

        if (updates.isEmpty()) return false

        val filter = Filters.and(
            Filters.eq("_id", bsonIdOf(key)),
            Filters.eq(repoExpr._type.toFieldPath(), AuthRecord.Session.identifier),
        )

        val result = driver.sanitisingErrors(name, "updateOne") {
            driver.database.getCollection<Document>(name).updateOne(filter, Updates.combine(updates))
        }

        return result.matchedCount == 1L
    }

    /**
     * The document [bsonId] while its `claimedBy` equals [expected] (`eq(null)` also matches a missing field) and, when
     * given, its `resends` equals [expectedResends].
     */
    private fun claimedBy(bsonId: Any, expected: String?, expectedResends: Int? = null) = Filters.and(
        listOfNotNull(
            Filters.eq("_id", bsonId),
            Filters.eq("claimedBy", expected),
            expectedResends?.let { Filters.eq("resends", it) },
        )
    )

    /** The Mongo `_id` of [key]: an ObjectId when the key is one, else the raw string. */
    private fun bsonIdOf(key: String): Any = if (ObjectId.isValid(key)) ObjectId(key) else key
}
