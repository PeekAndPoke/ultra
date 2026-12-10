package io.peekandpoke.funktor.auth.db.karango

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
import io.peekandpoke.karango.KarangoQueryException
import io.peekandpoke.karango.aql.AqlPrinter
import io.peekandpoke.karango.aql.AqlTerminalExpr
import io.peekandpoke.karango.aql.DESC
import io.peekandpoke.karango.aql.EQ
import io.peekandpoke.karango.aql.FOR
import io.peekandpoke.karango.aql.NE
import io.peekandpoke.karango.aql.REMOVE
import io.peekandpoke.karango.aql.RETURN
import io.peekandpoke.karango.aql._type
import io.peekandpoke.karango.vault.EntityRepository
import io.peekandpoke.karango.vault.KarangoDriver
import io.peekandpoke.karango.vault.KarangoIndexBuilder
import io.peekandpoke.karango.vault.KarangoRepository
import io.peekandpoke.karango.vault._key
import io.peekandpoke.ultra.datetime.MpInstant
import io.peekandpoke.ultra.datetime.ts
import io.peekandpoke.ultra.reflection.TypeRef
import io.peekandpoke.ultra.reflection.kType
import io.peekandpoke.ultra.security.user.UserId
import io.peekandpoke.ultra.vault.RemoveResult
import io.peekandpoke.ultra.vault.Repository
import io.peekandpoke.ultra.vault.Stored
import io.peekandpoke.ultra.vault.hooks.TimestampedHook
import io.peekandpoke.ultra.vault.keyIn
import io.peekandpoke.ultra.vault.keyInForRemove
import io.peekandpoke.ultra.vault.requireValidIds
import kotlin.coroutines.cancellation.CancellationException
import kotlin.random.Random
import kotlinx.coroutines.delay

class KarangoAuthRecordsRepo(
    name: String = "system_auth_records",
    driver: KarangoDriver,
    onAfterSaves: List<AuthRecordStorage.OnAfterSave>,
    timestamped: TimestampedHook,
) : AuthRecordStorage.Adapter.Vault.Repo, EntityRepository<AuthRecord>(
    name = name,
    storedType = kType(),
    // Holds credentials (password hashes, token and session hashes): insights records these queries without their values (ULTRA-00171)
    driver = driver.withholdingQueryValues(),
    hooks = Repository.Hooks
        .of(onAfterSaves)
        .plus(timestamped.onBeforeSave())
) {
    class Fixtures(repo: KarangoAuthRecordsRepo) : RepoFixtureLoader<AuthRecord>(repo)

    private companion object {
        /** Arango's `ERROR_ARANGO_CONFLICT`: the document was written by another transaction meanwhile. */
        const val WRITE_WRITE_CONFLICT = 1200

        /** Runs of one write before a conflict is thrown; each re-run sees the writes that beat the last. */
        const val CONFLICT_ATTEMPTS = 8

        /** Owners per permission-bump statement. */
        const val BUMP_CHUNK = 200

        /** Arango's `ERROR_ARANGO_UNIQUE_CONSTRAINT_VIOLATED`: the `_key` is taken. */
        const val UNIQUE_CONSTRAINT_VIOLATED = 1210
    }

    override fun KarangoIndexBuilder<AuthRecord>.buildIndexes() {
        persistentIndex {
            field { realm }
            field { ownerId }
            field { _type }
        }

        // The expiry sweep: markers of one realm by age.
        persistentIndex {
            field { realm }
            field { _type }
            field { createdAt.ts }
        }

        // The one-shot lookup by its hash.
        persistentIndex {
            field { tokenHash }
        }

        // A permission bump of a user in every realm (no realm to lead with)
        persistentIndex {
            field { ownerId }
            field { _type }
        }

        ttlIndex {
            field { expiresAt }
        }
    }

    override suspend fun findLatest(realm: RealmId, type: String, owner: UserId): Stored<AuthRecord>? {
        return findFirst {
            FOR(repo) { r ->
                FILTER(r._type EQ type)
                FILTER(r.realm EQ realm)
                FILTER(r.ownerId EQ owner)

                SORT(r.createdAt.ts.DESC)

                LIMIT(1)

                RETURN(r)
            }
        }
    }

    override suspend fun findByToken(realm: RealmId, type: String, token: String): Stored<AuthRecord>? {
        return findFirst {
            FOR(repo) { r ->
                FILTER(r._type EQ type)
                FILTER(r.realm EQ realm)
                FILTER(r.token EQ token)

                LIMIT(1)

                RETURN(r)
            }
        }
    }

    override suspend fun findByTokenHash(realm: RealmId, type: String, hash: TokenHash): Stored<AuthRecord>? {
        return findFirst {
            FOR(repo) { r ->
                FILTER(r._type EQ type)
                FILTER(r.realm EQ realm)
                FILTER(r.tokenHash EQ hash)

                LIMIT(1)

                RETURN(r)
            }
        }
    }

    override suspend fun findAllByOwner(
        realm: RealmId, type: String, owner: UserId,
    ): List<Stored<AuthRecord>> {
        val cursor = find {
            FOR(repo) { r ->
                FILTER(r._type EQ type)
                FILTER(r.realm EQ realm)
                FILTER(r.ownerId EQ owner)
                SORT(r.createdAt.ts.DESC)
                RETURN(r)
            }
        }
        return cursor.toList()
    }

    override suspend fun removeAllByOwner(
        realm: RealmId, type: String, owner: UserId, exceptId: String?,
    ): RemoveResult {
        // An id or bare key of this collection; one of another collection excepts nothing, as on Monko (ULTRA-00111)
        val exceptKey = exceptId?.keyIn(name)

        val result = retryOnConflict {
            query {
                FOR(repo) { r ->
                    FILTER(r._type EQ type)
                    FILTER(r.realm EQ realm)
                    FILTER(r.ownerId EQ owner)
                    if (exceptKey != null) {
                        FILTER(r._key NE exceptKey)
                    }
                    REMOVE(r) IN repo
                }
            }
        }

        return RemoveResult(count = result.count, query = result.query)
    }

    override suspend fun removeAllOfOwner(realm: RealmId, owner: UserId, exceptType: String?): RemoveResult {
        val result = retryOnConflict {
            query {
                FOR(repo) { r ->
                    FILTER(r.realm EQ realm)
                    FILTER(r.ownerId EQ owner)
                    // The generation never goes back: a sign-in in flight must not find it reset to 0
                    FILTER(r._type NE AuthRecord.AuthGeneration.identifier)
                    if (exceptType != null) {
                        FILTER(r._type NE exceptType)
                    }
                    REMOVE(r) IN repo
                }
            }
        }

        return RemoveResult(count = result.count, query = result.query)
    }

    override suspend fun findCreatedBefore(
        realm: RealmId, type: String, before: MpInstant, orClaimedBy: String?, after: MpInstant?, limit: Int,
    ): List<Stored<AuthRecord>> {
        // Hand-written: `claimedBy` lives on one record type only, so the typed DSL has no path to it.
        val cursor = find {
            Aql(repo) { p ->
                p.append("FOR r IN ").append(repo).appendLine()
                p.indent {
                    append("FILTER r._type == ").value("type", type).append(" && r.realm == ").value("realm", realm.value)
                        .appendLine()
                    append("FILTER r.createdAt.ts < ").value("before", before.toEpochMillis())
                    if (orClaimedBy != null) append(" || r.claimedBy == ").value("claimedBy", orClaimedBy)
                    appendLine()
                    if (after != null) append("FILTER r.createdAt.ts > ").value("after", after.toEpochMillis()).appendLine()
                    append("SORT r.createdAt.ts ASC").appendLine()
                    append("LIMIT ").value("limit", limit).appendLine()
                    append("RETURN r").appendLine()
                }
            }
        }
        return cursor.toList()
    }

    override suspend fun <T : AuthRecord> replaceIfClaimedBy(
        stored: Stored<T>, expected: String?, expectedResends: Int?,
    ): Stored<T>? {
        stored.requireValidIds(name)

        @Suppress("UNCHECKED_CAST")
        return retryOnConflict {
            findFirst {
                IfClaimedBy(stored._key, expected, repo, expectedResends = expectedResends) { p -> p.value("v", stored) }
            }
        } as Stored<T>?
    }

    override suspend fun removeIfClaimedBy(id: String, expected: String?): RemoveResult {
        val key = id.keyInForRemove(name) ?: return RemoveResult(count = 0, query = null)

        val removed = retryOnConflict {
            find { IfClaimedBy(key, expected, repo, replaceWith = null) }.toList()
        }

        return RemoveResult(count = removed.size.toLong(), query = null)
    }

    override suspend fun bumpSessionVersions(realm: RealmId?, owners: Collection<UserId>): Long {
        if (owners.isEmpty()) return 0

        var bumped = 0L
        var failure: Throwable? = null

        // In chunks: each statement stays short, and a conflict that outlasts its retries costs one chunk only
        owners.map { it.value }.distinct().chunked(BUMP_CHUNK).forEach { chunk ->
            try {
                bumped += retryOnConflict { bumpChunk(realm, chunk) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (failure == null) failure = e else failure?.addSuppressed(e)
            }
        }

        failure?.let { throw it }

        return bumped
    }

    /** One statement for the session rows of [owners]; answers how many it bumped, decoding none of them. */
    private suspend fun bumpChunk(realm: RealmId?, owners: List<String>): Long {
        // Hand-written: a row without the field (written before it existed) reads as null, and null + 1 is 1 in AQL.
        val counted = query {
            Count { p ->
                p.append("FOR r IN ").append(repo).appendLine()
                p.indent {
                    append("FILTER r._type == ").value("type", AuthRecord.Session.identifier)
                        .append(" && r.ownerId IN ").value("owners", owners).appendLine()
                    if (realm != null) append("FILTER r.realm == ").value("realm", realm.value).appendLine()
                    append("UPDATE r WITH { permissionVersion: r.permissionVersion + 1 } IN ").append(repo).appendLine()
                    append("COLLECT WITH COUNT INTO n").appendLine()
                    append("RETURN n").appendLine()
                }
            }
        }

        return counted.toList().firstOrNull() ?: 0L
    }

    override suspend fun updateSession(id: String, lastSeenAt: MpInstant?, expiresAt: Long?): Boolean {
        val key = id.keyInForRemove(name) ?: return false

        if (lastSeenAt == null && expiresAt == null) return false

        val updated = retryOnConflict {
            find {
                Aql(repo) { p ->
                    p.append("FOR r IN ").append(repo)
                        .append(" FILTER r._key == ").value("key", key)
                        .append(" && r._type == ").value("type", AuthRecord.Session.identifier).appendLine()
                    p.indent {
                        var separator = ""
                        append("UPDATE r WITH { ")
                        if (lastSeenAt != null) {
                            append(separator).append("lastSeenAt: ").value("lastSeenAt", lastSeenAt)
                            separator = ", "
                        }
                        if (expiresAt != null) append(separator).append("expiresAt: ").value("expiresAt", expiresAt)
                        append(" } IN ").append(repo).appendLine()
                        append("RETURN NEW").appendLine()
                    }
                }
            }.toList()
        }

        return updated.isNotEmpty()
    }

    override suspend fun raiseSessionGeneration(id: String, owner: UserId, generation: Long): Boolean {
        val key = id.keyInForRemove(name) ?: return false

        // One statement: the owner and the "only upward" are part of the condition. A row without the field reads null,
        // and null < n in AQL.
        val counted = retryOnConflict {
            query {
                Count { p ->
                    p.append("FOR r IN ").append(repo)
                        .append(" FILTER r._key == ").value("key", key)
                        .append(" && r._type == ").value("type", AuthRecord.Session.identifier)
                        .append(" && r.ownerId == ").value("owner", owner.value)
                        .append(" && r.generation < ").value("generation", generation).appendLine()
                    p.indent {
                        append("UPDATE r WITH { generation: ").value("generation", generation)
                            .append(" } IN ").append(repo).appendLine()
                        append("COLLECT WITH COUNT INTO n").appendLine()
                        append("RETURN n").appendLine()
                    }
                }
            }.toList().firstOrNull() ?: 0L
        }

        return counted == 1L
    }

    override suspend fun adoptGeneration(realm: RealmId, owner: UserId, password: String): Boolean =
        insertGeneration(AuthRecord.AuthGeneration(realm = realm, ownerId = owner, generation = 0, password = password))

    /** Inserts [record] under its fixed key; false when the key is taken. */
    private suspend fun insertGeneration(record: AuthRecord.AuthGeneration): Boolean =
        insertUnderKey(AuthRecord.AuthGeneration.keyOf(record.realm, record.ownerId), record)

    /**
     * Inserts [record] under [key]; false when the key is taken. An insert racing another of the same key may be
     * aborted with a conflict (1200) instead: re-run, it then finds the key taken.
     */
    override suspend fun insertUnderKey(key: String, record: AuthRecord): Boolean = try {
        retryOnConflict { insert(key, record) }
        true
    } catch (e: KarangoQueryException) {
        if (e.errorNum == UNIQUE_CONSTRAINT_VIOLATED) false else throw e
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

        // Hand-written: the fields live on one record type only. One statement: the condition and the step are atomic,
        // and a re-run after a conflict decides against the committed record (see retryOnConflict).
        val counted = retryOnConflict {
            query {
                Count { p ->
                    p.append("FOR r IN ").append(repo)
                        .append(" FILTER r._key == ").value("key", key)
                        .append(" && r._type == ").value("type", AuthRecord.AuthGeneration.identifier)
                        .append(" && r.generation == ").value("expected", expected).appendLine()
                    p.indent {
                        append("UPDATE r WITH { generation: r.generation + 1, keep: ").value("keep", keep?.value)
                        // No password: the named one stays (a retirement or a bare step changes no password)
                        if (password != null) append(", password: ").value("password", password)
                        append(" } IN ").append(repo).appendLine()
                        append("COLLECT WITH COUNT INTO n").appendLine()
                        append("RETURN n").appendLine()
                    }
                }
            }.toList().firstOrNull() ?: 0L
        }

        return counted == 1L
    }

    override suspend fun removeSessionsBelow(realm: RealmId, owner: UserId, below: Long, exceptId: String?): RemoveResult {
        // An id or bare key of this collection; one of another collection excepts nothing, as on Monko (ULTRA-00111)
        val exceptKey = exceptId?.keyIn(name)

        // Hand-written: `generation` lives on sessions only. A row without it reads null, and null < n in AQL.
        val counted = retryOnConflict {
            query {
                Count { p ->
                    p.append("FOR r IN ").append(repo).appendLine()
                    p.indent {
                        append("FILTER r._type == ").value("type", AuthRecord.Session.identifier)
                            .append(" && r.realm == ").value("realm", realm.value)
                            .append(" && r.ownerId == ").value("owner", owner.value).appendLine()
                        append("FILTER r.generation < ").value("below", below).appendLine()
                        if (exceptKey != null) append("FILTER r._key != ").value("except", exceptKey).appendLine()
                        append("REMOVE r IN ").append(repo).appendLine()
                        append("COLLECT WITH COUNT INTO n").appendLine()
                        append("RETURN n").appendLine()
                    }
                }
            }.toList().firstOrNull() ?: 0L
        }

        return RemoveResult(count = counted, query = null)
    }

    /**
     * Runs a write [block] again when Arango aborted it with a write-write conflict (1200): another write of the same
     * document committed meanwhile. The aborted statement wrote nothing, and its FILTER never saw the other's result,
     * so the re-run decides against the committed document — a conditional write then loses exactly when its
     * condition fails, as on Mongo. Not a 500 for the slower of two re-sends, claims or removes (ULTRA-00130). A
     * conflict that persists over [CONFLICT_ATTEMPTS] runs is thrown. A short random pause before each re-run keeps
     * the writers that collided from colliding again in lockstep.
     */
    private suspend inline fun <R> retryOnConflict(block: () -> R): R {
        var attempt = 1

        while (true) {
            try {
                return block()
            } catch (e: KarangoQueryException) {
                val conflict = e.errorNum == WRITE_WRITE_CONFLICT
                if (!conflict || attempt >= CONFLICT_ATTEMPTS) throw e
                delay(Random.nextLong(1, 5L * attempt + 1))
                attempt++
            }
        }
    }

    /** A hand-written AQL statement that returns one number. */
    private class Count(private val printer: (AqlPrinter) -> Unit) : AqlTerminalExpr<Long> {

        override fun innerType(): TypeRef<Long> = kType<Long>()

        override fun getType(): TypeRef<List<Long>> = kType<List<Long>>()

        override fun print(p: AqlPrinter) = printer(p)
    }

    /** A hand-written AQL query over [repo], returning its documents. */
    private class Aql<T : Any>(
        private val repo: KarangoRepository<T>,
        private val printer: (AqlPrinter) -> Unit,
    ) : AqlTerminalExpr<T> {

        override fun innerType(): TypeRef<T> = repo.storedType

        override fun getType() = repo.getType()

        override fun print(p: AqlPrinter) = printer(p)
    }

    /**
     * One AQL statement on the document [key] while it exists and its `claimedBy` equals [expected] (null:
     * unclaimed — a missing attribute reads as null, so other record types qualify) and, when given, its `resends`
     * equals [expectedResends]: `REPLACE` it with [replaceWith], or `REMOVE` it when that is null. Atomic, unlike a
     * read followed by a write.
     */
    private class IfClaimedBy<T : Any>(
        private val key: String,
        private val expected: String?,
        private val repo: KarangoRepository<T>,
        private val expectedResends: Int? = null,
        private val replaceWith: ((AqlPrinter) -> Unit)?,
    ) : AqlTerminalExpr<T> {

        override fun innerType(): TypeRef<T> = repo.storedType

        override fun getType() = repo.getType()

        override fun print(p: AqlPrinter) {
            p.append("FOR doc IN ").append(repo)
                .append(" FILTER doc._key == ").value("key", key)
                .append(" && doc.claimedBy == ").value("expected", expected)
            if (expectedResends != null) p.append(" && doc.resends == ").value("resends", expectedResends)
            p.appendLine()
            p.indent {
                when (replaceWith) {
                    null -> append("REMOVE doc IN ").append(repo).appendLine().append("RETURN OLD").appendLine()
                    else -> {
                        append("REPLACE doc WITH ")
                        replaceWith(this)
                        append(" IN ").append(repo).appendLine()
                        append("RETURN NEW").appendLine()
                    }
                }
            }
        }
    }
}
