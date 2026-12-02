package io.peekandpoke.funktor.auth

import io.peekandpoke.funktor.auth.domain.AuthRecord
import io.peekandpoke.funktor.auth.domain.TokenHash
import io.peekandpoke.funktor.auth.model.RealmId
import io.peekandpoke.ultra.datetime.Kronos
import io.peekandpoke.ultra.datetime.MpInstant
import io.peekandpoke.ultra.security.user.UserId
import io.peekandpoke.ultra.vault.Stored
import io.peekandpoke.ultra.vault.value
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration

/**
 * The [AuthRecord.Session] rows: one per sign-in. The JWT carries the raw session id (`funktor:sid`); the row keeps
 * only its hash. The per-request check resolves the row through [Cached].
 *
 * Implementations:
 * - [Vault]: backs onto [AuthRecordStorage].
 * - [Cached]: another store with the per-instance cache ([SessionCache]) in front of the per-request lookup.
 * - [Null]: sessions off ([isEnabled] false): no rows, no session claims, no per-request check. For tests and an
 *   explicit opt-out only.
 */
interface SessionStore {

    /** A new session: [sessionId] is the raw id for the JWT, [session] the stored row, which holds only its hash. */
    data class Created(val sessionId: String, val session: Stored<AuthRecord.Session>)

    /** False for [Null]: sessions are off. */
    val isEnabled: Boolean get() = true

    /** Creates the row of a new sign-in that expires in [ttl]. */
    suspend fun create(
        realm: RealmId,
        ownerId: UserId,
        userAgent: String?,
        ipAddress: String?,
        ttl: Duration,
    ): Created

    /** The live row of [sessionId] in [realm], or null (unknown, revoked, expired). [Cached] may serve it from memory. */
    suspend fun getById(realm: RealmId, sessionId: String): Stored<AuthRecord.Session>?

    /** As [getById], but always read from the database. */
    suspend fun getFresh(realm: RealmId, sessionId: String): Stored<AuthRecord.Session>? = getById(realm, sessionId)

    /** Writes `lastSeenAt` = [now], unless the last write is less than [interval] ago. */
    suspend fun touch(session: Stored<AuthRecord.Session>, now: MpInstant, interval: Duration)

    /** Sets the row's `expiresAt` (epoch seconds); false when the row is gone. */
    suspend fun extend(session: Stored<AuthRecord.Session>, expiresAt: Long): Boolean

    /** The live rows of [ownerId] in [realm], most recently seen first. */
    suspend fun listForUser(realm: RealmId, ownerId: UserId): List<Stored<AuthRecord.Session>>

    /** Ends the session [sessionId] (the raw id). */
    suspend fun revoke(realm: RealmId, sessionId: String)

    /** Ends the row [id] (its public id: the row's `_id` or `_key`) only when [ownerId] owns it; true when it did. */
    suspend fun revokeOwned(realm: RealmId, ownerId: UserId, id: String): Boolean

    /** Ends every session of [ownerId] in [realm], except the one with the raw id [except]. */
    suspend fun revokeAllForUser(realm: RealmId, ownerId: UserId, except: String? = null)

    /** Bumps the permission version of every session of [ownerId] (in [realm], or in all realms when null). */
    suspend fun bumpPermissionVersion(realm: RealmId?, ownerId: UserId)

    object Null : SessionStore {
        override val isEnabled: Boolean = false

        override suspend fun create(
            realm: RealmId, ownerId: UserId, userAgent: String?, ipAddress: String?, ttl: Duration,
        ): Created = error("Sessions are off (SessionStore.Null)")

        override suspend fun getById(realm: RealmId, sessionId: String): Stored<AuthRecord.Session>? = null
        override suspend fun touch(session: Stored<AuthRecord.Session>, now: MpInstant, interval: Duration) = Unit
        override suspend fun extend(session: Stored<AuthRecord.Session>, expiresAt: Long): Boolean = false
        override suspend fun listForUser(realm: RealmId, ownerId: UserId): List<Stored<AuthRecord.Session>> =
            emptyList()

        override suspend fun revoke(realm: RealmId, sessionId: String) = Unit
        override suspend fun revokeOwned(realm: RealmId, ownerId: UserId, id: String): Boolean = false
        override suspend fun revokeAllForUser(realm: RealmId, ownerId: UserId, except: String?) = Unit
        override suspend fun bumpPermissionVersion(realm: RealmId?, ownerId: UserId) = Unit
    }

    /** Vault-backed: sessions are [AuthRecord] rows in the auth records repo; revoking is deleting the row. */
    class Vault(
        private val storage: AuthRecordStorage,
        private val random: AuthRandom,
        private val kronos: Kronos,
        private val tokenByteLength: Int = 256,
    ) : SessionStore {

        override suspend fun create(
            realm: RealmId, ownerId: UserId, userAgent: String?, ipAddress: String?, ttl: Duration,
        ): Created {
            val now = kronos.instantNow()
            val sessionId = random.getTokenAsBase64(tokenByteLength)

            val stored = storage.create {
                AuthRecord.Session(
                    realm = realm,
                    ownerId = ownerId,
                    expiresAt = now.plus(ttl).toEpochSeconds(),
                    tokenHash = TokenHash.of(sessionId),
                    userAgent = userAgent?.take(MAX_INFO_LENGTH),
                    ipAddress = ipAddress?.take(MAX_INFO_LENGTH),
                    lastSeenAt = now,
                )
            }

            return Created(sessionId = sessionId, session = stored)
        }

        override suspend fun getById(realm: RealmId, sessionId: String): Stored<AuthRecord.Session>? {
            if (sessionId.length !in SESSION_ID_MIN_LEN..SESSION_ID_MAX_LEN) return null

            return storage.findByRawToken(type = AuthRecord.Session, realm = realm, raw = sessionId)
        }

        override suspend fun touch(session: Stored<AuthRecord.Session>, now: MpInstant, interval: Duration) {
            if (now < session.value.lastSeenAt.plus(interval)) return

            storage.touchSession(id = session._id, lastSeenAt = now)
        }

        override suspend fun extend(session: Stored<AuthRecord.Session>, expiresAt: Long): Boolean {
            return storage.extendSession(id = session._id, expiresAt = expiresAt)
        }

        override suspend fun listForUser(realm: RealmId, ownerId: UserId): List<Stored<AuthRecord.Session>> {
            return storage.findAllByOwner(type = AuthRecord.Session, realm = realm, owner = ownerId)
                .sortedByDescending { it.value.lastSeenAt }
        }

        override suspend fun revoke(realm: RealmId, sessionId: String) {
            val found = getById(realm, sessionId) ?: return

            storage.removeById(found._id)
        }

        override suspend fun revokeOwned(realm: RealmId, ownerId: UserId, id: String): Boolean {
            // Looked up among the owner's own rows: the id of anybody else's session matches nothing
            val found = listForUser(realm, ownerId).firstOrNull { it._id == id || it._key == id } ?: return false

            return storage.removeById(found._id).count == 1L
        }

        override suspend fun revokeAllForUser(realm: RealmId, ownerId: UserId, except: String?) {
            val exceptRowId = except?.let { getById(realm, it)?._id }

            storage.removeAllByOwner(type = AuthRecord.Session, realm = realm, owner = ownerId, exceptId = exceptRowId)
        }

        override suspend fun bumpPermissionVersion(realm: RealmId?, ownerId: UserId) {
            storage.bumpSessionVersions(owner = ownerId, realm = realm)
        }
    }

    /**
     * [inner] with the per-instance [cache] in front of [getById]: the per-request check reads the database at most
     * once per [ttlMs] per session. A revoke or bump through any [Cached] of this instance drops the owner's cached
     * rows; other instances see it within [ttlMs]. Negative lookups are cached for [negativeTtlMs].
     */
    class Cached(
        private val inner: SessionStore,
        private val ttlMs: Long,
        private val negativeTtlMs: Long = (ttlMs / 10).coerceAtLeast(1_000L),
        private val cache: SessionCache = SessionCache(),
    ) : SessionStore by inner {

        override suspend fun getById(realm: RealmId, sessionId: String): Stored<AuthRecord.Session>? {
            val key = cache.key(realm, sessionId)
            val now = cache.nowMs()
            val cached = cache.entries[key]

            if (cached != null && cached.expiresAtMs > now) {
                val value = cached.value
                // A row that expired while cached is not served
                if (value == null || !isExpired(value, now)) return value

                cache.entries.remove(key, cached)
            }

            val fresh = inner.getById(realm, sessionId)?.takeUnless { isExpired(it, now) }

            cache.pruneEntries(now)

            val entryTtl = if (fresh != null) ttlMs else negativeTtlMs
            // The first writer wins, so concurrent misses do not overwrite each other
            cache.entries.putIfAbsent(key, SessionCache.Entry(value = fresh, expiresAtMs = now + entryTtl))

            return fresh
        }

        override suspend fun getFresh(realm: RealmId, sessionId: String): Stored<AuthRecord.Session>? {
            return inner.getFresh(realm, sessionId)
        }

        override suspend fun touch(session: Stored<AuthRecord.Session>, now: MpInstant, interval: Duration) {
            // The cached row's lastSeenAt is old after a write, so the last write of this instance counts too
            val stored = session.value.lastSeenAt
            val last = cache.touched[session._id]?.takeIf { it > stored } ?: stored

            if (now < last.plus(interval)) return

            cache.pruneTouched(now, interval)
            cache.touched[session._id] = now
            inner.touch(session.modify { it.copy(lastSeenAt = last) }, now, interval)
        }

        override suspend fun revoke(realm: RealmId, sessionId: String) {
            inner.revoke(realm, sessionId)
            cache.entries.remove(cache.key(realm, sessionId))
        }

        override suspend fun revokeOwned(realm: RealmId, ownerId: UserId, id: String): Boolean {
            return inner.revokeOwned(realm, ownerId, id).also { cache.forget(ownerId) }
        }

        override suspend fun revokeAllForUser(realm: RealmId, ownerId: UserId, except: String?) {
            inner.revokeAllForUser(realm, ownerId, except)
            cache.forget(ownerId)
        }

        override suspend fun bumpPermissionVersion(realm: RealmId?, ownerId: UserId) {
            inner.bumpPermissionVersion(realm, ownerId)
            cache.forget(ownerId)
        }

        private fun isExpired(session: Stored<AuthRecord.Session>, nowMs: Long): Boolean {
            // In seconds, so an expiresAt near Long.MAX_VALUE cannot overflow
            return session.value.expiresAt <= nowMs / 1000L
        }

        /** Test helper. */
        internal fun cacheSize(): Int = cache.entries.size
    }

    companion object {
        /** Shorter ids are not looked up. Real ids are about 344 base64 characters (256 random bytes). */
        const val SESSION_ID_MIN_LEN: Int = 16

        /** Longer ids are not looked up, so oversized input wastes no database work or cache memory. */
        const val SESSION_ID_MAX_LEN: Int = 1024

        /** User agent and IP are cut to this length before they are stored: information, not evidence. */
        const val MAX_INFO_LENGTH: Int = 512
    }
}

/**
 * The state behind [SessionStore.Cached], shared by all requests of one instance: a kontainer singleton without
 * dependencies (a singleton that injects a dynamic service is rebuilt per request, and its cache with it).
 */
class SessionCache(
    internal val nowMs: () -> Long = { System.currentTimeMillis() },
) {
    internal data class Entry(val value: Stored<AuthRecord.Session>?, val expiresAtMs: Long)

    /** NUL-delimited: a realm id is `[A-Za-z0-9._-]`, a session id base64; neither contains a NUL. */
    internal fun key(realm: RealmId, sessionId: String) = realm.value + Char(0) + sessionId

    internal val entries = ConcurrentHashMap<String, Entry>()

    /** The last `lastSeenAt` this instance wrote, by row id: the touch debounce. */
    internal val touched = ConcurrentHashMap<String, MpInstant>()

    /** Past this many entries, the ones that no longer count are dropped, so a long-running instance stays small. */
    internal val pruneAt: Int = 10_000

    internal fun pruneEntries(nowMs: Long) {
        if (entries.size > pruneAt) entries.entries.removeIf { it.value.expiresAtMs <= nowMs }
    }

    internal fun pruneTouched(now: MpInstant, interval: Duration) {
        if (touched.size > pruneAt) touched.entries.removeIf { now >= it.value.plus(interval) }
    }

    /** Drops every cached row of [ownerId]: its sessions were revoked or its permission version bumped. */
    internal fun forget(ownerId: UserId) {
        entries.entries.removeIf { it.value.value?.value?.ownerId == ownerId }
    }

    /** Empties the cache. */
    fun clear() {
        entries.clear()
        touched.clear()
    }
}
