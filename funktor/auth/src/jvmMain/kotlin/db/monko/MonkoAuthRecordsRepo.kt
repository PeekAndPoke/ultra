package io.peekandpoke.funktor.auth.db.monko

import com.mongodb.client.model.Filters
import com.mongodb.client.model.Projections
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
import io.peekandpoke.monko.MonkoQueryException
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
import kotlinx.coroutines.flow.firstOrNull
import org.bson.Document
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
        const val GENERATION = "generation"

        /** Fields of [AuthRecord.AuthGeneration] only. */
        const val PASSWORD = "password"
        const val KEEP = "keep"

        /** Mongo's duplicate key error: the `_id` is taken. */
        const val DUPLICATE_KEY = 11000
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
        // Stored._id is "$collection/$key"; the Mongo _id is an ObjectId (auto-generated) or the String key, so every
        // form is excepted (ULTRA-00376). An id of another collection excepts nothing, as on Karango, which compares
        // the full _id (ULTRA-00111).
        exceptId?.keyIn(name)?.let { key ->
            filters.add(MonkoDriver.idNotIn(listOf(key)))
        }

        val result = driver.sanitisingErrors(name, "deleteMany") { coll.deleteMany(Filters.and(filters)) }
        return RemoveResult(count = result.deletedCount, query = null)
    }

    override suspend fun removeAllOfOwner(realm: RealmId, owner: UserId, exceptType: String?): RemoveResult {
        val coll = driver.database.getCollection<Map<String, Any?>>(name)

        val filters = mutableListOf(
            Filters.eq(repoExpr.realm.toFieldPath(), realm.value),
            Filters.eq(repoExpr.ownerId.toFieldPath(), owner.value),
            // The generation never goes back: a sign-in in flight must not find it reset to 0
            Filters.ne(repoExpr._type.toFieldPath(), AuthRecord.AuthGeneration.identifier),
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
        // Without an _id: the record keeps its own, in whichever form it is stored (ULTRA-00376)
        document.remove("_id")
        // The Date copy that the TTL index covers, as insert and save write it
        withTtlDate(document)

        val coll = driver.database.getCollection<Document>(name)

        val replaced = onWinningCopy(stored._key) { recordId ->
            val filter = claimedBy(recordId, expected, expectedResends)

            driver.sanitisingErrors(name, "replaceOne", fieldNameChecks = true) {
                coll.replaceOne(filter, document, ReplaceOptions().upsert(false)).matchedCount
            }
        }

        return stored.takeIf { replaced == 1L }
    }

    override suspend fun removeIfClaimedBy(id: String, expected: String?): RemoveResult {
        val key = id.keyInForRemove(name) ?: return RemoveResult(count = 0, query = null)

        val coll = driver.database.getCollection<Document>(name)

        val deleted = onWinningCopy(key) { recordId ->
            driver.sanitisingErrors(name, "deleteOne") { coll.deleteOne(claimedBy(recordId, expected)).deletedCount }
        }

        if (deleted == 1L) {
            // The record is gone: so are its other copies, which would otherwise be read as it (ULTRA-00376). Not
            // atomic with the delete; copies exist only where an old version left them.
            driver.sanitisingErrors(name, "deleteMany") { coll.deleteMany(MonkoDriver.idFilter(key)) }
        }

        return RemoveResult(count = deleted, query = null)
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

        val coll = driver.database.getCollection<Document>(name)

        // The copy findById reads, and only while it is a session; never an upsert (ULTRA-00376)
        val updated = onWinningCopy(key) { recordId ->
            val filter = Filters.and(
                Filters.eq("_id", recordId),
                Filters.eq(repoExpr._type.toFieldPath(), AuthRecord.Session.identifier),
            )

            driver.sanitisingErrors(name, "updateOne") { coll.updateOne(filter, Updates.combine(updates)).matchedCount }
        }

        return updated == 1L
    }

    override suspend fun raiseSessionGeneration(id: String, owner: UserId, generation: Long): Boolean {
        val key = id.keyInForRemove(name) ?: return false

        val coll = driver.database.getCollection<Document>(name)

        // One updateOne: the owner and the "only upward" are part of the filter; `$not $gte` also matches a row
        // without the field (generation 0)
        val updated = onWinningCopy(key) { recordId ->
            val filter = Filters.and(
                Filters.eq("_id", recordId),
                Filters.eq(repoExpr._type.toFieldPath(), AuthRecord.Session.identifier),
                Filters.eq(repoExpr.ownerId.toFieldPath(), owner.value),
                Filters.not(Filters.gte(GENERATION, generation)),
            )

            driver.sanitisingErrors(name, "updateOne") {
                coll.updateOne(filter, Updates.set(GENERATION, generation)).matchedCount
            }
        }

        return updated == 1L
    }

    override suspend fun adoptGeneration(realm: RealmId, owner: UserId, password: String): Boolean =
        insertGeneration(AuthRecord.AuthGeneration(realm = realm, ownerId = owner, generation = 0, password = password))

    /** Inserts [record] under its fixed key; false when the key is taken. */
    private suspend fun insertGeneration(record: AuthRecord.AuthGeneration): Boolean =
        insertUnderKey(AuthRecord.AuthGeneration.keyOf(record.realm, record.ownerId), record)

    /** Inserts [record] under [key]; false when the key is taken. */
    override suspend fun insertUnderKey(key: String, record: AuthRecord): Boolean = try {
        insert(key, record)
        true
    } catch (e: MonkoQueryException) {
        if (e.code == DUPLICATE_KEY) false else throw e
    }

    override suspend fun advanceGeneration(
        realm: RealmId, owner: UserId, expected: Long, password: String?, keep: TokenHash?,
    ): Boolean {
        val key = AuthRecord.AuthGeneration.keyOf(realm, owner)

        // The first step creates the record; its fixed key lets exactly one of two first steps in. Taken: by another
        // first step (the update below then finds 1, not 0), or by an adoption at 0 (the update below steps it).
        if (expected == 0L) {
            val first = AuthRecord.AuthGeneration(
                realm = realm, ownerId = owner, generation = 1, password = password, keep = keep,
            )

            if (insertGeneration(first)) return true
        }

        val coll = driver.database.getCollection<Document>(name)

        // One updateOne: the condition and the step are atomic; `$inc` steps exactly the generation that matched
        val updated = onWinningCopy(key) { recordId ->
            val filter = Filters.and(
                Filters.eq("_id", recordId),
                Filters.eq(repoExpr._type.toFieldPath(), AuthRecord.AuthGeneration.identifier),
                Filters.eq(GENERATION, expected),
            )
            val update = Updates.combine(
                listOfNotNull(
                    Updates.inc(GENERATION, 1L),
                    // No password: the named one stays (a retirement or a bare step changes no password)
                    password?.let { Updates.set(PASSWORD, it) },
                    Updates.set(KEEP, keep?.value),
                )
            )

            driver.sanitisingErrors(name, "updateOne") { coll.updateOne(filter, update).matchedCount }
        }

        return updated == 1L
    }

    override suspend fun removeSessionsBelow(realm: RealmId, owner: UserId, below: Long, exceptId: String?): RemoveResult {
        val coll = driver.database.getCollection<Map<String, Any?>>(name)

        val filters = mutableListOf(
            Filters.eq(repoExpr._type.toFieldPath(), AuthRecord.Session.identifier),
            Filters.eq(repoExpr.realm.toFieldPath(), realm.value),
            Filters.eq(repoExpr.ownerId.toFieldPath(), owner.value),
            // `$not $gte` also matches a row without the field (written before it existed): generation 0
            Filters.not(Filters.gte(GENERATION, below)),
        )
        // Every form of the excepted id, as removeAllByOwner (ULTRA-00376, ULTRA-00111)
        exceptId?.keyIn(name)?.let { key ->
            filters.add(MonkoDriver.idNotIn(listOf(key)))
        }

        val result = driver.sanitisingErrors(name, "deleteMany") { coll.deleteMany(Filters.and(filters)) }
        return RemoveResult(count = result.deletedCount, query = null)
    }

    /**
     * Runs the conditional [write] (returning the count it matched) on the copy of [key] that findById reads, by plain
     * `_id` equality, which a sharded collection serves (ULTRA-00376). A 24-hex key first as its ObjectId, the copy
     * that wins, with no read; only when that writes nothing, on the `_id` [recordIdOf] reads. An ObjectId copy that
     * fails the condition fails it again there.
     */
    private suspend fun onWinningCopy(key: String, write: suspend (recordId: Any) -> Long): Long {
        MonkoDriver.objectIdOrNull(key)?.let { objectId ->
            write(objectId).takeIf { it > 0 }?.let { return it }
        }

        val recordId = recordIdOf(key) ?: return 0

        return write(recordId)
    }

    /**
     * The `_id` of the copy of [key] that findById reads ([MonkoDriver.idSort]), null when there is none: a conditional
     * write judges that copy, and by plain `_id` equality, which a sharded collection serves (ULTRA-00376).
     */
    private suspend fun recordIdOf(key: String): Any? = driver.sanitisingErrors(name, "find") {
        driver.database.getCollection<Document>(name)
            .find(MonkoDriver.idFilter(key))
            .sort(MonkoDriver.idSort)
            .projection(Projections.include("_id"))
            .limit(1)
            .firstOrNull()
            ?.get("_id")
    }

    /**
     * The document with the `_id` [id] while its `claimedBy` equals [expected] (`eq(null)` also matches a missing
     * field) and, when given, its `resends` equals [expectedResends].
     */
    private fun claimedBy(id: Any, expected: String?, expectedResends: Int? = null) = Filters.and(
        listOfNotNull(
            Filters.eq("_id", id),
            Filters.eq("claimedBy", expected),
            expectedResends?.let { Filters.eq("resends", it) },
        )
    )
}
