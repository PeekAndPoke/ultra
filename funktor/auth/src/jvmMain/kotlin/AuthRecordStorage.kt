package io.peekandpoke.funktor.auth

import io.peekandpoke.funktor.auth.domain.AuthRecord
import io.peekandpoke.funktor.auth.domain.TokenHash
import io.peekandpoke.funktor.auth.model.RealmId
import io.peekandpoke.ultra.datetime.Kronos
import io.peekandpoke.ultra.datetime.MpInstant
import io.peekandpoke.ultra.security.user.UserId
import io.peekandpoke.ultra.slumber.Polymorphic
import io.peekandpoke.ultra.vault.RemoveResult
import io.peekandpoke.ultra.vault.Repository
import io.peekandpoke.ultra.vault.Stored
import io.peekandpoke.ultra.vault.value

class AuthRecordStorage(adapter: Lazy<Adapter>, kronos: Lazy<Kronos>) {
    interface OnAfterSave : Repository.Hooks.OnAfterSave<AuthRecord>

    interface Adapter {

        object Null : Adapter {
            override suspend fun <T : AuthRecord> createRecord(new: T): Stored<T> {
                error("Not yet implemented")
            }

            override suspend fun removeById(id: String): RemoveResult {
                return RemoveResult.empty
            }

            override suspend fun removeAll(): RemoveResult {
                return RemoveResult.empty
            }

            override suspend fun findLatest(realm: RealmId, type: String, owner: UserId): Stored<AuthRecord>? {
                return null
            }

            override suspend fun findByToken(realm: RealmId, type: String, token: String): Stored<AuthRecord>? {
                return null
            }

            override suspend fun findByTokenHash(realm: RealmId, type: String, hash: TokenHash): Stored<AuthRecord>? {
                return null
            }

            override suspend fun findAllByOwner(realm: RealmId, type: String, owner: UserId): List<Stored<AuthRecord>> {
                return emptyList()
            }

            override suspend fun findByKey(key: String): Stored<AuthRecord>? {
                return null
            }

            override suspend fun removeAllByOwner(
                realm: RealmId, type: String, owner: UserId, exceptId: String?,
            ): RemoveResult {
                return RemoveResult.empty
            }

            override suspend fun <T : AuthRecord> replaceRecordIfClaimedBy(
                stored: Stored<T>, expected: String?, expectedResends: Int?,
            ): Stored<T>? {
                return null
            }

            override suspend fun removeRecordIfClaimedBy(id: String, expected: String?): RemoveResult {
                return RemoveResult.empty
            }

            override suspend fun removeAllOfOwner(realm: RealmId, owner: UserId, exceptType: String?): RemoveResult {
                return RemoveResult.empty
            }

            override suspend fun findCreatedBefore(
                realm: RealmId, type: String, before: MpInstant, orClaimedBy: String?, after: MpInstant?, limit: Int,
            ): List<Stored<AuthRecord>> {
                return emptyList()
            }

            override suspend fun bumpSessionVersions(realm: RealmId?, owners: Collection<UserId>): Long {
                return 0
            }

            override suspend fun updateSession(id: String, lastSeenAt: MpInstant?, expiresAt: Long?): Boolean {
                return false
            }

            override suspend fun raiseSessionGeneration(id: String, owner: UserId, generation: Long): Boolean {
                return false
            }

            override suspend fun adoptGeneration(realm: RealmId, owner: UserId, password: String): Boolean {
                return false
            }

            override suspend fun insertRecordUnderKey(key: String, record: AuthRecord): Boolean {
                return false
            }

            override suspend fun advanceGeneration(
                realm: RealmId, owner: UserId, expected: Long, password: String?, keep: TokenHash?,
            ): Boolean {
                return false
            }

            override suspend fun removeSessionsBelow(
                realm: RealmId, owner: UserId, below: Long, exceptId: String?,
            ): RemoveResult {
                return RemoveResult.empty
            }
        }

        class Vault(val inner: Repo) : Adapter {
            interface Repo : Repository<AuthRecord> {

                suspend fun findLatest(realm: RealmId, type: String, owner: UserId): Stored<AuthRecord>?

                suspend fun findByToken(realm: RealmId, type: String, token: String): Stored<AuthRecord>?

                suspend fun findByTokenHash(realm: RealmId, type: String, hash: TokenHash): Stored<AuthRecord>?

                suspend fun findAllByOwner(realm: RealmId, type: String, owner: UserId): List<Stored<AuthRecord>>

                suspend fun removeAllByOwner(
                    realm: RealmId, type: String, owner: UserId, exceptId: String?,
                ): RemoveResult

                suspend fun removeAllOfOwner(realm: RealmId, owner: UserId, exceptType: String?): RemoveResult

                suspend fun findCreatedBefore(
                    realm: RealmId, type: String, before: MpInstant, orClaimedBy: String?, after: MpInstant?, limit: Int,
                ): List<Stored<AuthRecord>>

                suspend fun <T : AuthRecord> replaceIfClaimedBy(
                    stored: Stored<T>, expected: String?, expectedResends: Int?,
                ): Stored<T>?

                suspend fun removeIfClaimedBy(id: String, expected: String?): RemoveResult

                suspend fun bumpSessionVersions(realm: RealmId?, owners: Collection<UserId>): Long

                suspend fun updateSession(id: String, lastSeenAt: MpInstant?, expiresAt: Long?): Boolean

                suspend fun raiseSessionGeneration(id: String, owner: UserId, generation: Long): Boolean

                suspend fun adoptGeneration(realm: RealmId, owner: UserId, password: String): Boolean

                suspend fun insertUnderKey(key: String, record: AuthRecord): Boolean

                suspend fun advanceGeneration(
                    realm: RealmId, owner: UserId, expected: Long, password: String?, keep: TokenHash?,
                ): Boolean

                suspend fun removeSessionsBelow(realm: RealmId, owner: UserId, below: Long, exceptId: String?): RemoveResult
            }

            override suspend fun removeById(id: String): RemoveResult {
                return inner.remove(id)
            }

            override suspend fun removeAll(): RemoveResult {
                return inner.removeAll()
            }

            override suspend fun <T : AuthRecord> createRecord(new: T): Stored<T> {
                return inner.insert(new)
            }

            override suspend fun findLatest(realm: RealmId, type: String, owner: UserId): Stored<AuthRecord>? {
                return inner.findLatest(realm, type, owner)
            }

            override suspend fun findByToken(realm: RealmId, type: String, token: String): Stored<AuthRecord>? {
                return inner.findByToken(realm, type, token)
            }

            override suspend fun findByTokenHash(realm: RealmId, type: String, hash: TokenHash): Stored<AuthRecord>? {
                return inner.findByTokenHash(realm, type, hash)
            }

            override suspend fun findAllByOwner(realm: RealmId, type: String, owner: UserId): List<Stored<AuthRecord>> {
                return inner.findAllByOwner(realm, type, owner)
            }

            override suspend fun findByKey(key: String): Stored<AuthRecord>? {
                return inner.findById(key)
            }

            override suspend fun removeAllByOwner(
                realm: RealmId, type: String, owner: UserId, exceptId: String?,
            ): RemoveResult {
                return inner.removeAllByOwner(realm, type, owner, exceptId)
            }

            override suspend fun <T : AuthRecord> replaceRecordIfClaimedBy(
                stored: Stored<T>, expected: String?, expectedResends: Int?,
            ): Stored<T>? {
                return inner.replaceIfClaimedBy(stored, expected, expectedResends)
            }

            override suspend fun removeRecordIfClaimedBy(id: String, expected: String?): RemoveResult {
                return inner.removeIfClaimedBy(id, expected)
            }

            override suspend fun removeAllOfOwner(realm: RealmId, owner: UserId, exceptType: String?): RemoveResult {
                return inner.removeAllOfOwner(realm, owner, exceptType)
            }

            override suspend fun findCreatedBefore(
                realm: RealmId, type: String, before: MpInstant, orClaimedBy: String?, after: MpInstant?, limit: Int,
            ): List<Stored<AuthRecord>> {
                return inner.findCreatedBefore(realm, type, before, orClaimedBy, after, limit)
            }

            override suspend fun bumpSessionVersions(realm: RealmId?, owners: Collection<UserId>): Long {
                return inner.bumpSessionVersions(realm, owners)
            }

            override suspend fun updateSession(id: String, lastSeenAt: MpInstant?, expiresAt: Long?): Boolean {
                return inner.updateSession(id, lastSeenAt, expiresAt)
            }

            override suspend fun raiseSessionGeneration(id: String, owner: UserId, generation: Long): Boolean {
                return inner.raiseSessionGeneration(id, owner, generation)
            }

            override suspend fun adoptGeneration(realm: RealmId, owner: UserId, password: String): Boolean {
                return inner.adoptGeneration(realm, owner, password)
            }

            override suspend fun insertRecordUnderKey(key: String, record: AuthRecord): Boolean {
                return inner.insertUnderKey(key, record)
            }

            override suspend fun advanceGeneration(
                realm: RealmId, owner: UserId, expected: Long, password: String?, keep: TokenHash?,
            ): Boolean {
                return inner.advanceGeneration(realm, owner, expected, password, keep)
            }

            override suspend fun removeSessionsBelow(
                realm: RealmId, owner: UserId, below: Long, exceptId: String?,
            ): RemoveResult {
                return inner.removeSessionsBelow(realm, owner, below, exceptId)
            }
        }

        suspend fun <T : AuthRecord> createRecord(new: T): Stored<T>

        suspend fun removeById(id: String): RemoveResult

        suspend fun removeAll(): RemoveResult

        suspend fun findLatest(realm: RealmId, type: String, owner: UserId): Stored<AuthRecord>?

        /** The record whose [AuthRecord.token] equals [token]: a password hash. */
        suspend fun findByToken(realm: RealmId, type: String, token: String): Stored<AuthRecord>?

        /** The record whose [AuthRecord.tokenHash] equals [hash]: a one-shot secret or a session. */
        suspend fun findByTokenHash(realm: RealmId, type: String, hash: TokenHash): Stored<AuthRecord>?

        /** Returns all records of [type] in [realm] owned by [owner], unsorted. */
        suspend fun findAllByOwner(realm: RealmId, type: String, owner: UserId): List<Stored<AuthRecord>>

        /** The record with the `_key` [key], of any type, realm and owner; null when there is none. */
        suspend fun findByKey(key: String): Stored<AuthRecord>?

        /** Removes all records of [type] in [realm] owned by [owner], optionally excluding [exceptId]. */
        suspend fun removeAllByOwner(
            realm: RealmId, type: String, owner: UserId, exceptId: String? = null,
        ): RemoveResult

        /**
         * Replaces [stored] only while a record with its `_id` exists AND its stored `claimedBy` equals [expected]
         * (null: unclaimed, which an absent field also is) and, when [expectedResends] is given, its stored `resends`
         * equals it — in one atomic statement, never inserting; null otherwise.
         */
        suspend fun <T : AuthRecord> replaceRecordIfClaimedBy(
            stored: Stored<T>, expected: String?, expectedResends: Int?,
        ): Stored<T>?

        /** Removes the record [id] only while its `claimedBy` equals [expected] — in one atomic statement. */
        suspend fun removeRecordIfClaimedBy(id: String, expected: String?): RemoveResult

        /**
         * Removes every record of [owner] in [realm], of ANY type except [exceptType] and except the
         * [AuthRecord.AuthGeneration], which must never go back.
         */
        suspend fun removeAllOfOwner(realm: RealmId, owner: UserId, exceptType: String? = null): RemoveResult

        /**
         * Returns up to [limit] records of [type] in [realm] created before [before] OR, when given, claimed by
         * [orClaimedBy] at any age — and, when given, created after [after] — oldest first.
         */
        suspend fun findCreatedBefore(
            realm: RealmId, type: String, before: MpInstant, orClaimedBy: String?, after: MpInstant?, limit: Int,
        ): List<Stored<AuthRecord>>

        /**
         * Adds one to the `permissionVersion` of every [AuthRecord.Session] of the [owners] (in [realm], or in every
         * realm when null), in one statement; returns how many rows it changed.
         */
        suspend fun bumpSessionVersions(realm: RealmId?, owners: Collection<UserId>): Long

        /**
         * Sets `lastSeenAt` and / or `expiresAt` of the [AuthRecord.Session] [id] and nothing else, so a concurrent
         * version bump is never written back; false when no session row has that id.
         */
        suspend fun updateSession(id: String, lastSeenAt: MpInstant?, expiresAt: Long?): Boolean

        /**
         * Sets the `generation` of the [AuthRecord.Session] [id] to [generation] in one conditional write, only while
         * [owner] owns it and its generation is below [generation] (a row without one counts as 0); true when it did.
         */
        suspend fun raiseSessionGeneration(id: String, owner: UserId, generation: Long): Boolean

        /**
         * Inserts the [AuthRecord.AuthGeneration] of [owner] in [realm] at generation 0, naming [password]; false when
         * the user has one already (then nothing is written).
         */
        suspend fun adoptGeneration(realm: RealmId, owner: UserId, password: String): Boolean

        /** Inserts [record] under the fixed [key]; false when the key is taken (then nothing is written). */
        suspend fun insertRecordUnderKey(key: String, record: AuthRecord): Boolean

        /**
         * One atomic conditional write: while the [AuthRecord.AuthGeneration] of [owner] in [realm] is at [expected]
         * (0: there is none, or one adopted at 0), steps it to [expected] + 1 with [password] (null: the named password
         * stays) and [keep]; true when THIS call did. Of two calls with the same [expected], exactly one wins. Never
         * inserts over an existing record.
         */
        suspend fun advanceGeneration(
            realm: RealmId, owner: UserId, expected: Long, password: String?, keep: TokenHash?,
        ): Boolean

        /**
         * Removes the [AuthRecord.Session] rows of [owner] in [realm] whose `generation` is below [below] (a row
         * without the field counts as 0), except [exceptId], in one statement.
         */
        suspend fun removeSessionsBelow(realm: RealmId, owner: UserId, below: Long, exceptId: String?): RemoveResult
    }

    val adapter by adapter
    val kronos by kronos

    /** Create a new auth record returned by [block] */
    suspend fun <T : AuthRecord> create(block: AuthRecordStorage.() -> T): Stored<T> {
        return create(block(this))
    }

    /** Create a [new] auth record */
    suspend fun <T : AuthRecord> create(new: T): Stored<T> {
        return adapter.createRecord(new)
    }

    /** Remove an auth record by its [id] */
    suspend fun removeById(id: String): RemoveResult {
        return adapter.removeById(id)
    }

    /**
     * Find the latest auth record of type [type], [realm] and [owner]. For [AuthRecord.Password] the newest is NOT the
     * current password: use [findCurrentPassword].
     */
    suspend inline fun <reified T : AuthRecord> findLatestRecordBy(
        type: Polymorphic.TypedChild<T>, realm: RealmId, owner: UserId,
    ): Stored<T>? {
        return adapter.findLatest(type = type.identifier, realm = realm, owner = owner)
            ?.takeIf { it.hasNotExpired() }
            ?.castTyped()
    }

    /**
     * The live one-shot record of [type] in [realm] for the RAW token [raw], as mailed or handed out: hashed here,
     * so no caller can look up, or store, the clear text by mistake. See [TokenHash].
     */
    suspend inline fun <reified T : AuthRecord> findByRawToken(
        type: Polymorphic.TypedChild<T>, realm: RealmId, raw: String,
    ): Stored<T>? {
        return adapter
            .findByTokenHash(type = type.identifier, realm = realm, hash = TokenHash.of(raw))
            ?.takeIf { it.hasNotExpired() }
            ?.castTyped()
    }

    /** The live record of [type] in [realm] whose [AuthRecord.token] is [token]. */
    suspend inline fun <reified T : AuthRecord> findByToken(
        type: Polymorphic.TypedChild<T>, realm: RealmId, token: String,
    ): Stored<T>? {
        return adapter
            .findByToken(type = type.identifier, realm = realm, token = token)
            ?.takeIf { it.hasNotExpired() }
            ?.castTyped()
    }

    /** List all non-expired records of [type] for [realm] / [owner]. */
    suspend inline fun <reified T : AuthRecord> findAllByOwner(
        type: Polymorphic.TypedChild<T>, realm: RealmId, owner: UserId,
    ): List<Stored<T>> {
        return adapter.findAllByOwner(type = type.identifier, realm = realm, owner = owner)
            .filter { it.hasNotExpired() }
            .mapNotNull { it.castTyped() }
    }

    /** Remove all records of [type] for [realm] / [owner], optionally keeping [exceptId]. */
    suspend inline fun <reified T : AuthRecord> removeAllByOwner(
        type: Polymorphic.TypedChild<T>, realm: RealmId, owner: UserId, exceptId: String? = null,
    ): RemoveResult {
        return adapter.removeAllByOwner(
            type = type.identifier, realm = realm, owner = owner, exceptId = exceptId,
        )
    }

    /**
     * Replaces [stored] only while it still exists and is unclaimed (see [AuthRecord.PendingActivation.claimedBy]),
     * stamping `updatedAt`; null otherwise. Atomic on both backends — the write for state another request may
     * have deleted or claimed meanwhile. Never inserts.
     */
    suspend fun <T : AuthRecord> replaceIfUnclaimed(stored: Stored<T>): Stored<T>? = replaceIfClaimedBy(stored, expected = null)

    /**
     * Replaces [stored] only while it still exists and its stored `claimedBy` equals [expected] (null: unclaimed),
     * stamping `updatedAt`; null otherwise. One atomic statement on both backends — e.g. a claim TAKEOVER, which
     * must lose if the claimant finished meanwhile.
     */
    suspend fun <T : AuthRecord> replaceIfClaimedBy(stored: Stored<T>, expected: String?): Stored<T>? {
        @Suppress("UNCHECKED_CAST")
        val stamped = stored.modify { it.withUpdatedAt(kronos.instantNow()) as T }

        return adapter.replaceRecordIfClaimedBy(stamped, expected, expectedResends = null)
    }

    /**
     * Replaces the pending-activation marker with [next] only while it is unclaimed AND still holds the `resends` of
     * [read], stamping `updatedAt`; null otherwise. Atomic on both backends: of two re-sends that read the same
     * marker, only the first one's write lands, so only it may send (ULTRA-00130).
     */
    suspend fun replacePendingActivationIfUnchanged(
        read: Stored<AuthRecord.PendingActivation>,
        next: Stored<AuthRecord.PendingActivation>,
    ): Stored<AuthRecord.PendingActivation>? {
        require(next._id == read._id) { "next must be the marker that was read" }

        val stamped = next.modify { it.withUpdatedAt(kronos.instantNow()) }

        return adapter.replaceRecordIfClaimedBy(stamped, expected = null, expectedResends = read.resolve().resends)
    }

    /** The [AuthRecord.SignUpAttemptNotice] of [owner] in [realm], read by its fixed key; null when there is none. */
    suspend fun findSignUpAttemptNotice(realm: RealmId, owner: UserId): Stored<AuthRecord.SignUpAttemptNotice>? {
        val found = adapter.findByKey(AuthRecord.SignUpAttemptNotice.keyOf(realm, owner)) ?: return null

        @Suppress("UNCHECKED_CAST")
        return found.takeIf { it.value is AuthRecord.SignUpAttemptNotice } as Stored<AuthRecord.SignUpAttemptNotice>?
    }

    /** Inserts the first [AuthRecord.SignUpAttemptNotice] of its owner under its fixed key; false when one exists. */
    suspend fun insertSignUpAttemptNotice(record: AuthRecord.SignUpAttemptNotice): Boolean {
        return adapter.insertRecordUnderKey(AuthRecord.SignUpAttemptNotice.keyOf(record.realm, record.ownerId), record)
    }

    /**
     * Replaces the notice record with [next] only while it still holds the `resends` of [read], stamping `updatedAt`;
     * null otherwise. Atomic on both backends: of two notices that read the same record, only the first write lands,
     * so only it may send.
     */
    suspend fun replaceSignUpAttemptNoticeIfUnchanged(
        read: Stored<AuthRecord.SignUpAttemptNotice>,
        next: Stored<AuthRecord.SignUpAttemptNotice>,
    ): Stored<AuthRecord.SignUpAttemptNotice>? {
        require(next._id == read._id) { "next must be the record that was read" }

        val stamped = next.modify { it.withUpdatedAt(kronos.instantNow()) }

        return adapter.replaceRecordIfClaimedBy(stamped, expected = null, expectedResends = read.resolve().resends)
    }

    /** Removes the record [id] only while it is unclaimed; atomic on both backends. True when THIS call removed it. */
    suspend fun removeIfUnclaimed(id: String): Boolean = removeIfClaimedBy(id, expected = null)

    /** Removes the record [id] only while its `claimedBy` equals [expected]; atomic. True when THIS call removed it. */
    suspend fun removeIfClaimedBy(id: String, expected: String?): Boolean {
        return adapter.removeRecordIfClaimedBy(id, expected).count == 1L
    }

    /**
     * Remove every record of [owner] in [realm], of any type, optionally keeping those of [except]. The
     * [AuthRecord.AuthGeneration] always stays; `removeById(AuthGeneration.keyOf(...))` removes it.
     */
    suspend fun removeAllOfOwner(
        realm: RealmId, owner: UserId, except: Polymorphic.TypedChild<*>? = null,
    ): RemoveResult {
        return adapter.removeAllOfOwner(realm = realm, owner = owner, exceptType = except?.identifier)
    }

    /**
     * Up to [limit] records of [type] in [realm] created before [before] — or claimed by [orClaimedBy] at any age —
     * and after [after] (to page on), oldest first, expired or not.
     */
    suspend inline fun <reified T : AuthRecord> findCreatedBefore(
        type: Polymorphic.TypedChild<T>,
        realm: RealmId,
        before: MpInstant,
        orClaimedBy: String? = null,
        after: MpInstant? = null,
        limit: Int,
    ): List<Stored<T>> {
        return adapter
            .findCreatedBefore(
                realm = realm, type = type.identifier, before = before, orClaimedBy = orClaimedBy, after = after,
                limit = limit,
            )
            .mapNotNull { it.castTyped() }
    }

    /** Adds one to the permission version of every session row of the [owners], in [realm] or in all realms when null. */
    suspend fun bumpSessionVersions(owners: Collection<UserId>, realm: RealmId? = null): Long {
        if (owners.isEmpty()) return 0

        return adapter.bumpSessionVersions(realm = realm, owners = owners)
    }

    /** Writes the session row's `lastSeenAt` only. */
    suspend fun touchSession(id: String, lastSeenAt: MpInstant): Boolean {
        return adapter.updateSession(id = id, lastSeenAt = lastSeenAt, expiresAt = null)
    }

    /** Writes the session row's `expiresAt` (epoch seconds) only. */
    suspend fun extendSession(id: String, expiresAt: Long): Boolean {
        return adapter.updateSession(id = id, lastSeenAt = null, expiresAt = expiresAt)
    }

    /** Raises the session row's `generation` only, while [owner] owns it and it is lower; see [Adapter.raiseSessionGeneration]. */
    suspend fun restampSession(id: String, owner: UserId, generation: Long): Boolean {
        return adapter.raiseSessionGeneration(id = id, owner = owner, generation = generation)
    }

    /** The [AuthRecord.AuthGeneration] of [owner] in [realm], read from the database; null: generation 0. */
    suspend fun generationOf(realm: RealmId, owner: UserId): AuthRecord.AuthGeneration? {
        return findLatestRecordBy(type = AuthRecord.AuthGeneration, realm = realm, owner = owner)?.value
    }

    /**
     * Before a password record is written inert: a user without an [AuthRecord.AuthGeneration] (stored before they
     * existed) gets one at generation 0 naming the newest password, so the inert record never counts as the newest.
     * Nothing for a user with a generation record or without a password.
     */
    suspend fun adoptGeneration(realm: RealmId, owner: UserId) {
        if (generationOf(realm, owner) != null) return

        val newest = findLatestRecordBy(type = AuthRecord.Password, realm = realm, owner = owner) ?: return

        // Lost to another adoption or a first step: that one read the same newest record, or came later
        adapter.adoptGeneration(realm = realm, owner = owner, password = newest._key)
    }

    /** See [Adapter.advanceGeneration]; [keep] is the RAW session id, stored hashed. */
    suspend fun advanceGeneration(
        realm: RealmId, owner: UserId, expected: Long, password: String?, keep: String?,
    ): Boolean {
        require(expected >= 0) { "A generation is never negative" }

        return adapter.advanceGeneration(
            realm = realm, owner = owner, expected = expected, password = password, keep = keep?.let { TokenHash.of(it) },
        )
    }

    /** See [Adapter.removeSessionsBelow]. */
    suspend fun removeSessionsBelow(realm: RealmId, owner: UserId, below: Long, exceptId: String? = null): RemoveResult {
        return adapter.removeSessionsBelow(realm = realm, owner = owner, below = below, exceptId = exceptId)
    }

    /**
     * The current [AuthRecord.Password] of [owner] in [realm]: the one the user's [AuthRecord.AuthGeneration] names
     * (none when that record is gone); without a named one, the newest, as before generations existed.
     */
    suspend fun findCurrentPassword(realm: RealmId, owner: UserId): Stored<AuthRecord.Password>? {
        val named = generationOf(realm, owner)?.password
            ?: return findLatestRecordBy(type = AuthRecord.Password, realm = realm, owner = owner)

        val found = adapter.findByKey(named) ?: return null
        val password = found.value as? AuthRecord.Password ?: return null

        // The key is the user's own record, or nothing: never another realm's or user's
        if (password.realm != realm || password.ownerId != owner) return null

        @Suppress("UNCHECKED_CAST")
        return found as Stored<AuthRecord.Password>
    }

    /** Checks if the given record has not yet expired */
    suspend fun <T : AuthRecord> Stored<T>.hasNotExpired(): Boolean {
        val expiresAt = resolve().expiresAt ?: return true

        return expiresAt > kronos.secondsNow()
    }

    /** Checks if the given record has expired */
    suspend fun <T : AuthRecord> Stored<T>.hasExpired(): Boolean {
        return hasNotExpired().not()
    }
}
