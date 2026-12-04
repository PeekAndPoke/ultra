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
import java.util.concurrent.atomic.AtomicLong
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
 * - [Unconfigured]: no store chosen: an app with it does not start, and on its own it fails closed.
 */
interface SessionStore {

    /** A new session: [sessionId] is the raw id for the JWT, [session] the stored row, which holds only its hash. */
    data class Created(val sessionId: String, val session: Stored<AuthRecord.Session>) {
        /** Never renders the session id. */
        override fun toString(): String = "Created(session=${session._id})"
    }

    /** False for [Null]: sessions are off. */
    val isEnabled: Boolean get() = true

    /** Creates the row of a new sign-in that expires in [ttl], at the auth [generation] read before its credential check. */
    suspend fun create(
        realm: RealmId,
        ownerId: UserId,
        userAgent: String?,
        ipAddress: String?,
        ttl: Duration,
        generation: Long,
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

    /**
     * Ends the sessions of [ownerId] in [realm] whose generation is below [generation], except the one with the raw id
     * [except]: sessions of a newer generation (signed in after a later password change) are left alone.
     */
    suspend fun revokeBelow(realm: RealmId, ownerId: UserId, generation: Long, except: String?)

    /**
     * Raises the generation of the session [sessionId] (the raw id) to [generation], only when [ownerId] owns it and it
     * is below [generation]; true when it did.
     */
    suspend fun restamp(realm: RealmId, ownerId: UserId, sessionId: String, generation: Long): Boolean

    /** Bumps the permission version of every session of the [ownerIds] (in [realm], or in all realms when null). */
    suspend fun bumpPermissionVersion(realm: RealmId?, ownerIds: Set<UserId>)

    /** The auth generation record of [ownerId] in [realm], or null (generation 0). [Cached] may serve it from memory. */
    suspend fun generationOf(realm: RealmId, ownerId: UserId): AuthRecord.AuthGeneration?

    /** As [generationOf], but always read from the database. */
    suspend fun generationOfFresh(realm: RealmId, ownerId: UserId): AuthRecord.AuthGeneration? =
        generationOf(realm, ownerId)

    /**
     * No store chosen: `AuthSystemAppHooks` refuses to start an app with realms on it, and on its own it fails closed:
     * creating a session throws, and every token's session is unknown (Ended). Sessions are on by default
     * (`useKarango()` / `useMonko()`); off only through `withoutSessions()`.
     */
    object Unconfigured : SessionStore by Null {
        /** What the start check and [create] say. */
        const val MESSAGE: String =
            "funktor auth has no session store, so sessions could not be revoked. Select a backend in " +
                    "funktorAuth { useKarango() } or { useMonko() }, register a SessionStore, or switch revocable " +
                    "sessions off explicitly with funktorAuth { withoutSessions() }."

        override val isEnabled: Boolean = true

        override suspend fun create(
            realm: RealmId, ownerId: UserId, userAgent: String?, ipAddress: String?, ttl: Duration, generation: Long,
        ): Created = error(MESSAGE)
    }

    object Null : SessionStore {
        override val isEnabled: Boolean = false

        override suspend fun create(
            realm: RealmId, ownerId: UserId, userAgent: String?, ipAddress: String?, ttl: Duration, generation: Long,
        ): Created = error("Sessions are off (SessionStore.Null)")

        override suspend fun getById(realm: RealmId, sessionId: String): Stored<AuthRecord.Session>? = null
        override suspend fun touch(session: Stored<AuthRecord.Session>, now: MpInstant, interval: Duration) = Unit
        override suspend fun extend(session: Stored<AuthRecord.Session>, expiresAt: Long): Boolean = false
        override suspend fun listForUser(realm: RealmId, ownerId: UserId): List<Stored<AuthRecord.Session>> =
            emptyList()

        override suspend fun revoke(realm: RealmId, sessionId: String) = Unit
        override suspend fun revokeOwned(realm: RealmId, ownerId: UserId, id: String): Boolean = false
        override suspend fun revokeAllForUser(realm: RealmId, ownerId: UserId, except: String?) = Unit
        override suspend fun revokeBelow(realm: RealmId, ownerId: UserId, generation: Long, except: String?) = Unit
        override suspend fun restamp(realm: RealmId, ownerId: UserId, sessionId: String, generation: Long): Boolean =
            false
        override suspend fun bumpPermissionVersion(realm: RealmId?, ownerIds: Set<UserId>) = Unit
        override suspend fun generationOf(realm: RealmId, ownerId: UserId): AuthRecord.AuthGeneration? = null
    }

    /** Vault-backed: sessions are [AuthRecord] rows in the auth records repo; revoking is deleting the row. */
    class Vault(
        private val storage: AuthRecordStorage,
        private val random: AuthRandom,
        private val kronos: Kronos,
        private val tokenByteLength: Int = 256,
    ) : SessionStore {

        override suspend fun create(
            realm: RealmId, ownerId: UserId, userAgent: String?, ipAddress: String?, ttl: Duration, generation: Long,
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
                    generation = generation,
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

            // At least one: on Monko a remove also takes the row's legacy copies (ULTRA-00376)
            return storage.removeById(found._id).count >= 1L
        }

        override suspend fun revokeAllForUser(realm: RealmId, ownerId: UserId, except: String?) {
            val exceptRowId = except?.let { getById(realm, it)?._id }

            storage.removeAllByOwner(type = AuthRecord.Session, realm = realm, owner = ownerId, exceptId = exceptRowId)
        }

        override suspend fun revokeBelow(realm: RealmId, ownerId: UserId, generation: Long, except: String?) {
            val exceptRowId = except?.let { getById(realm, it)?._id }

            storage.removeSessionsBelow(realm = realm, owner = ownerId, below = generation, exceptId = exceptRowId)
        }

        override suspend fun restamp(realm: RealmId, ownerId: UserId, sessionId: String, generation: Long): Boolean {
            val found = getById(realm, sessionId) ?: return false

            // Another user's session is never stamped, and a row is never moved down
            if (found.value.ownerId != ownerId || found.value.generation >= generation) return false

            return storage.restampSession(id = found._id, generation = generation)
        }

        override suspend fun bumpPermissionVersion(realm: RealmId?, ownerIds: Set<UserId>) {
            storage.bumpSessionVersions(owners = ownerIds, realm = realm)
        }

        override suspend fun generationOf(realm: RealmId, ownerId: UserId): AuthRecord.AuthGeneration? {
            return storage.generationOf(realm = realm, owner = ownerId)
        }
    }

    /**
     * [inner] with the per-instance [cache] in front of [getById] and [generationOf]: the per-request check reads the
     * database at most once per [ttlMs] per session and per user. Through any [Cached] of this instance, a revoke drops
     * that session's cached row, a revoke of a user's sessions or a bump drops all the user's cached rows and
     * generation (and so does `AuthRealm.advanceAuthGeneration`); other instances see it within [ttlMs]. Negative
     * lookups are cached for [negativeTtlMs].
     */
    class Cached(
        private val inner: SessionStore,
        private val ttlMs: Long,
        private val negativeTtlMs: Long = (ttlMs / 10).coerceAtLeast(1_000L),
        private val cache: SessionCache = SessionCache(),
    ) : SessionStore by inner {

        override suspend fun getById(realm: RealmId, sessionId: String): Stored<AuthRecord.Session>? {
            // Neither looked up nor cached: a silly id costs no database work and no memory
            if (sessionId.length !in SESSION_ID_MIN_LEN..SESSION_ID_MAX_LEN) return null

            val key = cache.key(realm, sessionId)
            val now = cache.nowMs()
            val cached = cache.entries[key]

            if (cached != null) {
                val value = cached.value
                // Live, and the row itself not expired meanwhile: served from memory
                if (cached.expiresAtMs > now && (value == null || !isExpired(value, now))) return value
                // Dead: dropped, so the read below replaces it
                cache.entries.remove(key, cached)
            }

            return read(realm, sessionId, key, now) { inner.getById(realm, sessionId) }
        }

        /** Reads the database and replaces this instance's cached row, so a newer version is seen at once. */
        override suspend fun getFresh(realm: RealmId, sessionId: String): Stored<AuthRecord.Session>? {
            if (sessionId.length !in SESSION_ID_MIN_LEN..SESSION_ID_MAX_LEN) return null

            val key = cache.key(realm, sessionId)
            cache.entries.remove(key)

            return read(realm, sessionId, key, cache.nowMs()) { inner.getFresh(realm, sessionId) }
        }

        /**
         * Reads through [fetch] and caches the result, unless a revoke or bump for that row or owner landed while
         * the read was in flight: then the read is answered, but not cached, so it cannot bring back what was ended.
         */
        private suspend fun read(
            realm: RealmId,
            sessionId: String,
            key: String,
            now: Long,
            fetch: suspend () -> Stored<AuthRecord.Session>?,
        ): Stored<AuthRecord.Session>? {
            val since = cache.epoch()
            val fresh = fetch()?.takeUnless { isExpired(it, now) }

            cache.pruneEntries(now)

            val owner = fresh?.value?.ownerId

            if (cache.mayCache(key = key, owner = owner, since = since)) {
                val entryTtl = if (fresh != null) ttlMs else negativeTtlMs
                val entry = SessionCache.Entry(value = fresh, expiresAtMs = now + entryTtl)
                // The first writer wins, so concurrent misses do not overwrite each other
                cache.entries.putIfAbsent(key, entry)
                // A forget between the check and the put: taken back
                if (!cache.mayCache(key = key, owner = owner, since = since)) cache.entries.remove(key, entry)
            }

            return fresh
        }

        override suspend fun touch(session: Stored<AuthRecord.Session>, now: MpInstant, interval: Duration) {
            // The cached row's lastSeenAt is old after a write, so the last write of this instance counts too
            val stored = session.value.lastSeenAt
            val last = cache.touched[session._id]?.takeIf { it > stored } ?: stored

            if (now < last.plus(interval)) return

            inner.touch(session.modify { it.copy(lastSeenAt = last) }, now, interval)

            // Only once written: a failed write is tried again by the next request
            cache.pruneTouched(now, interval)
            cache.touched[session._id] = now
        }

        override suspend fun revoke(realm: RealmId, sessionId: String) {
            inner.revoke(realm, sessionId)
            cache.forgetKey(cache.key(realm, sessionId))
        }

        /**
         * Served from memory for at most [ttlMs] after it was read, so a generation step on another instance ends the
         * user's older sessions here within [ttlMs] of it: the window rows have too.
         */
        override suspend fun generationOf(realm: RealmId, ownerId: UserId): AuthRecord.AuthGeneration? {
            val key = cache.ownerKey(realm, ownerId)
            val now = cache.nowMs()

            cache.generations[key]?.let { cached ->
                if (cached.expiresAtMs > now) return cached.value
                cache.generations.remove(key, cached)
            }

            return readGeneration(realm, ownerId, key, now)
        }

        override suspend fun generationOfFresh(realm: RealmId, ownerId: UserId): AuthRecord.AuthGeneration? {
            val key = cache.ownerKey(realm, ownerId)
            cache.generations.remove(key)

            return readGeneration(realm, ownerId, key, cache.nowMs())
        }

        private suspend fun readGeneration(
            realm: RealmId,
            ownerId: UserId,
            key: String,
            now: Long,
        ): AuthRecord.AuthGeneration? {
            val since = cache.epoch()
            val fresh = inner.generationOfFresh(realm, ownerId)

            if (cache.mayCache(key = key, owner = ownerId, since = since)) {
                val entry = SessionCache.GenerationEntry(owner = ownerId, value = fresh, expiresAtMs = now + ttlMs)
                cache.generations.putIfAbsent(key, entry)
                // A forget between the check and the put: taken back
                if (!cache.mayCache(key = key, owner = ownerId, since = since)) cache.generations.remove(key, entry)
            }

            return fresh
        }

        override suspend fun revokeBelow(realm: RealmId, ownerId: UserId, generation: Long, except: String?) {
            inner.revokeBelow(realm, ownerId, generation, except)
            cache.forget(setOf(ownerId))
        }

        override suspend fun restamp(realm: RealmId, ownerId: UserId, sessionId: String, generation: Long): Boolean {
            return inner.restamp(realm, ownerId, sessionId, generation)
                .also { cache.forgetKey(cache.key(realm, sessionId)) }
        }

        override suspend fun revokeOwned(realm: RealmId, ownerId: UserId, id: String): Boolean {
            return inner.revokeOwned(realm, ownerId, id).also { cache.forget(setOf(ownerId)) }
        }

        override suspend fun revokeAllForUser(realm: RealmId, ownerId: UserId, except: String?) {
            inner.revokeAllForUser(realm, ownerId, except)
            cache.forget(setOf(ownerId))
        }

        override suspend fun bumpPermissionVersion(realm: RealmId?, ownerIds: Set<UserId>) {
            inner.bumpPermissionVersion(realm, ownerIds)
            cache.forget(ownerIds)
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
    companion object {
        /**
         * The cache of a custom `AuthSystem.Deps` that brings no cache of its own: one per process, instead of a new
         * (and therefore useless) one per access.
         */
        val fallback: SessionCache = SessionCache()
    }

    internal data class Entry(val value: Stored<AuthRecord.Session>?, val expiresAtMs: Long)

    internal data class GenerationEntry(val owner: UserId, val value: AuthRecord.AuthGeneration?, val expiresAtMs: Long)

    /** NUL-delimited: a realm id is `[A-Za-z0-9._-]`, a session id base64; neither contains a NUL. */
    internal fun key(realm: RealmId, sessionId: String) = realm.value + Char(0) + sessionId

    /** The key of a user's generation: a user id never contains a NUL either. */
    internal fun ownerKey(realm: RealmId, ownerId: UserId) = realm.value + Char(0) + Char(0) + ownerId.value

    internal val entries = ConcurrentHashMap<String, Entry>()

    internal val generations = ConcurrentHashMap<String, GenerationEntry>()

    /** The last `lastSeenAt` this instance wrote, by row id: the touch debounce. */
    internal val touched = ConcurrentHashMap<String, MpInstant>()

    /** Counts the forgets: a read that started before one may not cache what it read. */
    private val epoch = AtomicLong(0)

    /** The epoch of the newest forget, by owner and by key. */
    private val forgottenOwners = ConcurrentHashMap<UserId, Long>()
    private val forgottenKeys = ConcurrentHashMap<String, Long>()

    internal fun epoch(): Long = epoch.get()

    /** True when nothing about [key] or [owner] was forgotten since the read that began at [since]. */
    internal fun mayCache(key: String, owner: UserId?, since: Long): Boolean =
        (forgottenKeys[key] ?: 0L) <= since && (owner == null || (forgottenOwners[owner] ?: 0L) <= since)

    /** Past this many entries, the ones that no longer count are dropped, so a long-running instance stays small. */
    internal val pruneAt: Int = 10_000

    internal fun pruneEntries(nowMs: Long) {
        if (entries.size > pruneAt) entries.entries.removeIf { it.value.expiresAtMs <= nowMs }
        if (generations.size > pruneAt) generations.entries.removeIf { it.value.expiresAtMs <= nowMs }
    }

    internal fun pruneTouched(now: MpInstant, interval: Duration) {
        if (touched.size > pruneAt) touched.entries.removeIf { now >= it.value.plus(interval) }
    }

    /** Forget marks older than this many forgets protect no read still in flight. */
    private fun pruneForgotten(current: Long) {
        val horizon = current - pruneAt
        if (forgottenOwners.size > pruneAt) forgottenOwners.entries.removeIf { it.value < horizon }
        if (forgottenKeys.size > pruneAt) forgottenKeys.entries.removeIf { it.value < horizon }
    }

    /** Drops every cached row and generation of the [owners], in one pass: their sessions were revoked, stepped or bumped. */
    internal fun forget(owners: Set<UserId>) {
        if (owners.isEmpty()) return

        val current = epoch.incrementAndGet()
        owners.forEach { forgottenOwners[it] = current }
        pruneForgotten(current)

        entries.entries.removeIf { it.value.value?.value?.ownerId in owners }
        generations.entries.removeIf { it.value.owner in owners }
    }

    /** Drops the cached row under [key]: that session was revoked. */
    internal fun forgetKey(key: String) {
        val current = epoch.incrementAndGet()
        forgottenKeys[key] = current
        pruneForgotten(current)

        entries.remove(key)
    }

    /** Empties the cache. */
    internal fun clear() {
        entries.clear()
        generations.clear()
        touched.clear()
    }
}
