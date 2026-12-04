package io.peekandpoke.funktor.auth

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.peekandpoke.funktor.auth.domain.AuthRecord
import io.peekandpoke.funktor.auth.domain.TokenHash
import io.peekandpoke.funktor.auth.model.RealmId
import io.peekandpoke.ultra.datetime.MpInstant
import io.peekandpoke.ultra.security.user.UserId
import io.peekandpoke.ultra.vault.Stored
import io.peekandpoke.ultra.vault.value
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class SessionStoreCachedSpec : StringSpec({

    "getById serves from inner on miss, then from cache until TTL expires" {
        val inner = CountingInnerStore()
        val clock = AtomicLong(1000L)
        val ttlMs = 30_000L

        val cached = SessionStore.Cached(inner = inner, ttlMs = ttlMs, cache = SessionCache(nowMs = { clock.get() }))

        inner.setSessionFor(realm = RealmId("r"), sessionId = "sid-1-session-id-0000", ownerId = UserId("u1"))

        // Miss → inner hit, result cached
        val first = cached.getById(RealmId("r"), "sid-1-session-id-0000")
        first.shouldNotBeNull()
        inner.getByIdCalls.get() shouldBe 1

        // Inside TTL → cache hit, inner not touched
        clock.set(clock.get() + 15_000)
        cached.getById(RealmId("r"), "sid-1-session-id-0000")
        cached.getById(RealmId("r"), "sid-1-session-id-0000")
        inner.getByIdCalls.get() shouldBe 1

        // After TTL → re-fetch from inner
        clock.set(clock.get() + ttlMs + 1)
        cached.getById(RealmId("r"), "sid-1-session-id-0000")
        inner.getByIdCalls.get() shouldBe 2
    }

    "negative lookups are also cached so a missing session doesn't hammer the DB" {
        val inner = CountingInnerStore()
        val cached = SessionStore.Cached(inner = inner, ttlMs = 30_000)

        // No session configured → inner returns null
        cached.getById(RealmId("r"), "ghost-session-id").shouldBeNull()
        cached.getById(RealmId("r"), "ghost-session-id").shouldBeNull()
        cached.getById(RealmId("r"), "ghost-session-id").shouldBeNull()

        inner.getByIdCalls.get() shouldBe 1
    }

    "revoke invalidates the local cache entry and delegates to inner" {
        val inner = CountingInnerStore()
        val cached = SessionStore.Cached(inner = inner, ttlMs = 30_000)

        inner.setSessionFor(realm = RealmId("r"), sessionId = "sid-1-session-id-0000", ownerId = UserId("u1"))

        cached.getById(RealmId("r"), "sid-1-session-id-0000").shouldNotBeNull()
        inner.getByIdCalls.get() shouldBe 1

        // Simulate server-side removal then a client revoke() call
        inner.clearSession(RealmId("r"), "sid-1-session-id-0000")
        cached.revoke(RealmId("r"), "sid-1-session-id-0000")

        // After revoke the cache entry is dropped; next lookup re-queries inner and gets null
        cached.getById(RealmId("r"), "sid-1-session-id-0000").shouldBeNull()
        inner.revokeCalls.get() shouldBe 1
        inner.getByIdCalls.get() shouldBe 2
    }

    "revokeAllForUser drops the user's cached rows and keeps the others" {
        val inner = CountingInnerStore()
        val cached = SessionStore.Cached(inner = inner, ttlMs = 30_000)

        inner.setSessionFor(realm = RealmId("r"), sessionId = "a-session-id-0000", ownerId = UserId("u1"))
        inner.setSessionFor(realm = RealmId("r"), sessionId = "b-session-id-0000", ownerId = UserId("u1"))
        inner.setSessionFor(realm = RealmId("r"), sessionId = "c-session-id-0000", ownerId = UserId("u2"))

        cached.getById(RealmId("r"), "a-session-id-0000").shouldNotBeNull()
        cached.getById(RealmId("r"), "b-session-id-0000").shouldNotBeNull()
        cached.getById(RealmId("r"), "c-session-id-0000").shouldNotBeNull()
        cached.cacheSize() shouldBe 3

        inner.clearSession(RealmId("r"), "a-session-id-0000")
        inner.clearSession(RealmId("r"), "b-session-id-0000")
        cached.revokeAllForUser(RealmId("r"), UserId("u1"))

        cached.cacheSize() shouldBe 1
        inner.revokeAllCalls.get() shouldBe 1
        cached.getById(RealmId("r"), "a-session-id-0000").shouldBeNull()
    }

    "bumpPermissionVersion drops the user's cached rows, so the next lookup reads the new version" {
        val inner = CountingInnerStore()
        val cached = SessionStore.Cached(inner = inner, ttlMs = 30_000)

        inner.setSessionFor(realm = RealmId("r"), sessionId = "a-session-id-0000", ownerId = UserId("u1"))
        cached.getById(RealmId("r"), "a-session-id-0000")?.resolve()?.permissionVersion shouldBe 0L

        cached.bumpPermissionVersion(null, setOf(UserId("u1")))

        cached.getById(RealmId("r"), "a-session-id-0000")?.resolve()?.permissionVersion shouldBe 1L
        inner.getByIdCalls.get() shouldBe 2
    }

    "a cache shared by two Cached views (two requests) serves both" {
        val inner = CountingInnerStore()
        val shared = SessionCache()

        inner.setSessionFor(realm = RealmId("r"), sessionId = "a-session-id-0000", ownerId = UserId("u1"))

        SessionStore.Cached(inner = inner, ttlMs = 30_000, cache = shared).getById(RealmId("r"), "a-session-id-0000").shouldNotBeNull()
        SessionStore.Cached(inner = inner, ttlMs = 30_000, cache = shared).getById(RealmId("r"), "a-session-id-0000").shouldNotBeNull()

        inner.getByIdCalls.get() shouldBe 1
    }

    "touch writes at most once per interval per instance, though the cached row's lastSeenAt is old" {
        val inner = CountingInnerStore()
        val cached = SessionStore.Cached(inner = inner, ttlMs = 30_000)

        inner.setSessionFor(realm = RealmId("r"), sessionId = "a-session-id-0000", ownerId = UserId("u1"))
        val row = cached.getById(RealmId("r"), "a-session-id-0000").shouldNotBeNull()
        val t0 = MpInstant.fromEpochSeconds(1_000_000)

        cached.touch(row, t0, 1.minutes)
        cached.touch(row, t0.plus(30.seconds), 1.minutes)
        inner.touchCalls.get() shouldBe 1

        cached.touch(row, t0.plus(61.seconds), 1.minutes)
        inner.touchCalls.get() shouldBe 2
    }

    "realm is part of the cache key so two realms with the same sessionId don't collide" {
        val inner = CountingInnerStore()
        val cached = SessionStore.Cached(inner = inner, ttlMs = 30_000)

        inner.setSessionFor(realm = RealmId("r1"), sessionId = "same-session-id-0000", ownerId = UserId("u1"))
        inner.setSessionFor(realm = RealmId("r2"), sessionId = "same-session-id-0000", ownerId = UserId("u2"))

        cached.getById(RealmId("r1"), "same-session-id-0000")?.resolve()?.ownerId shouldBe UserId("u1")
        cached.getById(RealmId("r2"), "same-session-id-0000")?.resolve()?.ownerId shouldBe UserId("u2")
    }

    "a session that expires while cached is dropped on the next lookup instead of being served" {
        val inner = CountingInnerStore()
        val clock = AtomicLong(1000L)
        val cached = SessionStore.Cached(inner = inner, ttlMs = 60_000, cache = SessionCache(nowMs = { clock.get() }))

        // Session expires at clock=2 sec, so it's valid while we prime the cache.
        inner.setSessionFor(realm = RealmId("r"), sessionId = "sid-session-id-0000", ownerId = UserId("u1"), expiresAtSec = 2)
        cached.getById(RealmId("r"), "sid-session-id-0000").shouldNotBeNull()

        // Advance past the session's expiresAt but stay within the cache TTL window.
        clock.set(5_000L) // 5 seconds; session expired at 2 sec.

        // The Cached layer must detect the expired row and refetch — not serve a stale session.
        cached.getById(RealmId("r"), "sid-session-id-0000").shouldBeNull()
    }

    "a positive entry past its TTL is replaced: the lookup after the re-read is served from memory again" {
        val inner = CountingInnerStore()
        val clock = AtomicLong(1000L)
        val cached = SessionStore.Cached(inner = inner, ttlMs = 30_000, cache = SessionCache(nowMs = { clock.get() }))

        inner.setSessionFor(realm = RealmId("r"), sessionId = "sid-1-session-id-0000", ownerId = UserId("u1"))

        cached.getById(RealmId("r"), "sid-1-session-id-0000").shouldNotBeNull()
        clock.set(clock.get() + 30_001)
        cached.getById(RealmId("r"), "sid-1-session-id-0000").shouldNotBeNull()
        inner.getByIdCalls.get() shouldBe 2

        clock.set(clock.get() + 1_000)
        cached.getById(RealmId("r"), "sid-1-session-id-0000").shouldNotBeNull()
        inner.getByIdCalls.get() shouldBe 2
    }

    "a negative entry past its TTL is replaced as well" {
        val inner = CountingInnerStore()
        val clock = AtomicLong(1000L)
        val cached = SessionStore.Cached(
            inner = inner, ttlMs = 30_000, negativeTtlMs = 3_000, cache = SessionCache(nowMs = { clock.get() }),
        )

        cached.getById(RealmId("r"), "ghost-session-id").shouldBeNull()
        clock.set(clock.get() + 3_001)
        cached.getById(RealmId("r"), "ghost-session-id").shouldBeNull()
        inner.getByIdCalls.get() shouldBe 2

        clock.set(clock.get() + 1_000)
        cached.getById(RealmId("r"), "ghost-session-id").shouldBeNull()
        inner.getByIdCalls.get() shouldBe 2
    }

    "a read that a bump overtakes does not put the old row back into the cache" {
        val inner = CountingInnerStore()
        val cached = SessionStore.Cached(inner = inner, ttlMs = 30_000)
        inner.setSessionFor(realm = RealmId("r"), sessionId = "sid-1-session-id-0000", ownerId = UserId("u1"))

        // The read has fetched the old row and waits; the bump lands meanwhile
        val gate = CompletableDeferred<Unit>()
        inner.beforeReturn = { gate.await() }

        coroutineScope {
            val read = async { cached.getById(RealmId("r"), "sid-1-session-id-0000") }
            delay(50)
            inner.beforeReturn = null
            cached.bumpPermissionVersion(null, setOf(UserId("u1")))
            gate.complete(Unit)
            read.await()?.resolve()?.permissionVersion shouldBe 0L
        }

        cached.getById(RealmId("r"), "sid-1-session-id-0000")?.resolve()?.permissionVersion shouldBe 1L
    }

    "a read that a revoke overtakes does not put the revoked row back into the cache" {
        val inner = CountingInnerStore()
        val cached = SessionStore.Cached(inner = inner, ttlMs = 30_000)
        inner.setSessionFor(realm = RealmId("r"), sessionId = "sid-1-session-id-0000", ownerId = UserId("u1"))

        val gate = CompletableDeferred<Unit>()
        inner.beforeReturn = { gate.await() }

        coroutineScope {
            val read = async { cached.getById(RealmId("r"), "sid-1-session-id-0000") }
            delay(50)
            inner.beforeReturn = null
            inner.clearSession(RealmId("r"), "sid-1-session-id-0000")
            cached.revoke(RealmId("r"), "sid-1-session-id-0000")
            gate.complete(Unit)
            read.await()
        }

        cached.getById(RealmId("r"), "sid-1-session-id-0000").shouldBeNull()
    }

    "an id of a silly length is neither looked up nor cached" {
        val inner = CountingInnerStore()
        val cached = SessionStore.Cached(inner = inner, ttlMs = 30_000)

        cached.getById(RealmId("r"), "x".repeat(SessionStore.SESSION_ID_MAX_LEN + 1)).shouldBeNull()
        cached.getById(RealmId("r"), "short").shouldBeNull()

        inner.getByIdCalls.get() shouldBe 0
        cached.cacheSize() shouldBe 0
    }

    "a touch that fails is not debounced: the next one writes" {
        val inner = CountingInnerStore()
        val cached = SessionStore.Cached(inner = inner, ttlMs = 30_000)
        inner.setSessionFor(realm = RealmId("r"), sessionId = "sid-1-session-id-0000", ownerId = UserId("u1"))
        val row = cached.getById(RealmId("r"), "sid-1-session-id-0000").shouldNotBeNull()
        val t0 = MpInstant.fromEpochSeconds(1_000_000)

        inner.failTouch = true
        runCatching { cached.touch(row, t0, 1.minutes) }
        inner.failTouch = false

        cached.touch(row, t0.plus(1.seconds), 1.minutes)
        inner.touchCalls.get() shouldBe 2
    }

    "getFresh reads the database and replaces the cached row" {
        val inner = CountingInnerStore()
        val cached = SessionStore.Cached(inner = inner, ttlMs = 30_000)
        inner.setSessionFor(realm = RealmId("r"), sessionId = "sid-1-session-id-0000", ownerId = UserId("u1"))

        cached.getById(RealmId("r"), "sid-1-session-id-0000")?.resolve()?.permissionVersion shouldBe 0L
        // Bumped elsewhere: the database changed, this cache did not hear of it
        inner.bumpPermissionVersion(null, setOf(UserId("u1")))

        cached.getFresh(RealmId("r"), "sid-1-session-id-0000")?.resolve()?.permissionVersion shouldBe 1L
        val calls = inner.getByIdCalls.get()
        cached.getById(RealmId("r"), "sid-1-session-id-0000")?.resolve()?.permissionVersion shouldBe 1L
        inner.getByIdCalls.get() shouldBe calls
    }

    "a user's generation is cached; a revoke or bump through the cache drops it, another instance's step waits for the TTL" {
        val inner = CountingInnerStore()
        val clock = AtomicLong(1000L)
        val cached = SessionStore.Cached(inner = inner, ttlMs = 30_000, cache = SessionCache(nowMs = { clock.get() }))
        val r = RealmId("r")
        val u1 = UserId("u1")

        cached.generationOf(r, u1).shouldBeNull()
        cached.generationOf(r, u1).shouldBeNull()
        inner.generationCalls.get() shouldBe 1

        withClue("A step on another instance is not seen inside the TTL, and is seen after it") {
            inner.step(r, u1)
            cached.generationOf(r, u1).shouldBeNull()
            clock.set(clock.get() + 30_001)
            cached.generationOf(r, u1)?.generation shouldBe 1L
            inner.generationCalls.get() shouldBe 2
        }

        withClue("A revoke below a generation through this cache drops it at once") {
            inner.step(r, u1)
            cached.revokeBelow(r, u1, generation = 2, except = null)
            cached.generationOf(r, u1)?.generation shouldBe 2L
        }

        withClue("So does a bump") {
            inner.step(r, u1)
            cached.bumpPermissionVersion(null, setOf(u1))
            cached.generationOf(r, u1)?.generation shouldBe 3L
        }
    }

    "a generation entry past its TTL is replaced: the lookup after the re-read is served from memory again" {
        val inner = CountingInnerStore()
        val clock = AtomicLong(1000L)
        val cached = SessionStore.Cached(inner = inner, ttlMs = 30_000, cache = SessionCache(nowMs = { clock.get() }))

        cached.generationOf(RealmId("r"), UserId("u1"))
        clock.set(clock.get() + 30_001)
        cached.generationOf(RealmId("r"), UserId("u1"))
        inner.generationCalls.get() shouldBe 2

        clock.set(clock.get() + 1_000)
        cached.generationOf(RealmId("r"), UserId("u1"))
        inner.generationCalls.get() shouldBe 2
    }

    "a generation read overtaken by a forget of the user is answered, but not cached" {
        val inner = CountingInnerStore()
        val cache = SessionCache()
        val cached = SessionStore.Cached(inner = inner, ttlMs = 30_000, cache = cache)
        val r = RealmId("r")
        val u1 = UserId("u1")

        // A step through this instance lands while the read is in flight
        inner.beforeGenerationReturn = {
            inner.beforeGenerationReturn = null
            inner.step(r, u1)
            cache.forget(setOf(u1))
        }

        cached.generationOf(r, u1).shouldBeNull()
        cached.generationOf(r, u1)?.generation shouldBe 1L
        inner.generationCalls.get() shouldBe 2
    }

    "negative lookups use a shorter TTL than positive lookups" {
        val inner = CountingInnerStore()
        val clock = AtomicLong(1000L)
        val ttl = 30_000L
        val negTtl = 3_000L

        val cached = SessionStore.Cached(
            inner = inner, ttlMs = ttl, negativeTtlMs = negTtl, cache = SessionCache(nowMs = { clock.get() }),
        )

        // Negative lookup caches briefly.
        cached.getById(RealmId("r"), "ghost-session-id").shouldBeNull()
        inner.getByIdCalls.get() shouldBe 1

        // Just past negative TTL — should refetch.
        clock.set(clock.get() + negTtl + 1)
        cached.getById(RealmId("r"), "ghost-session-id").shouldBeNull()
        inner.getByIdCalls.get() shouldBe 2

        // Still well before the positive TTL boundary.
        clock.get() shouldBe 4_001L
    }
})

/** Fake [SessionStore] that records call counts and serves in-memory state. */
private class CountingInnerStore : SessionStore {

    val getByIdCalls = AtomicInteger(0)
    val revokeCalls = AtomicInteger(0)
    val revokeAllCalls = AtomicInteger(0)
    val touchCalls = AtomicInteger(0)

    /** Runs before getById returns, after the row was read: lets a spec act while a read is in flight. */
    @Volatile
    var beforeReturn: (suspend () -> Unit)? = null

    @Volatile
    var failTouch = false

    private data class Key(val realm: RealmId, val sessionId: String)

    private val sessions = ConcurrentHashMap<Key, Stored<AuthRecord.Session>>()

    fun setSessionFor(
        realm: RealmId, sessionId: String, ownerId: UserId, expiresAtSec: Long = Long.MAX_VALUE,
    ) {
        sessions[Key(realm, sessionId)] = Stored(
            _id = "sessions/$sessionId",
            _key = sessionId,
            _rev = "",
            value = AuthRecord.Session(
                realm = realm,
                ownerId = ownerId,
                expiresAt = expiresAtSec,
                tokenHash = TokenHash.of(sessionId),
                userAgent = null,
                ipAddress = null,
                lastSeenAt = MpInstant.Epoch,
            ),
        )
    }

    fun clearSession(realm: RealmId, sessionId: String) {
        sessions.remove(Key(realm, sessionId))
    }

    override suspend fun create(
        realm: RealmId, ownerId: UserId, userAgent: String?, ipAddress: String?, ttl: Duration, generation: Long,
    ): SessionStore.Created = error("not used in these tests")

    override suspend fun getById(realm: RealmId, sessionId: String): Stored<AuthRecord.Session>? {
        getByIdCalls.incrementAndGet()
        val row = sessions[Key(realm, sessionId)]
        beforeReturn?.invoke()
        return row
    }

    override suspend fun touch(session: Stored<AuthRecord.Session>, now: MpInstant, interval: Duration) {
        touchCalls.incrementAndGet()
        if (failTouch) error("the database is gone")
    }

    override suspend fun extend(session: Stored<AuthRecord.Session>, expiresAt: Long) = true

    override suspend fun listForUser(realm: RealmId, ownerId: UserId) = emptyList<Stored<AuthRecord.Session>>()

    override suspend fun revoke(realm: RealmId, sessionId: String) {
        revokeCalls.incrementAndGet()
    }

    override suspend fun revokeOwned(realm: RealmId, ownerId: UserId, id: String) = false

    override suspend fun revokeAllForUser(realm: RealmId, ownerId: UserId, except: String?) {
        revokeAllCalls.incrementAndGet()
    }

    override suspend fun revokeBelow(realm: RealmId, ownerId: UserId, generation: Long, except: String?) {
        revokeAllCalls.incrementAndGet()
    }

    override suspend fun restamp(realm: RealmId, ownerId: UserId, sessionId: String, generation: Long): Boolean {
        val key = Key(realm, sessionId)
        val row = sessions[key] ?: return false
        sessions[key] = row.modify { it.copy(generation = generation) }
        return true
    }

    val generationCalls = AtomicInteger(0)
    private val generations = ConcurrentHashMap<UserId, AuthRecord.AuthGeneration>()

    /** Runs before generationOf returns, after the record was read. */
    @Volatile
    var beforeGenerationReturn: (suspend () -> Unit)? = null

    /** A generation step written straight into this store, as by another instance. */
    fun step(realm: RealmId, ownerId: UserId) {
        val next = (generations[ownerId]?.generation ?: 0L) + 1
        generations[ownerId] = AuthRecord.AuthGeneration(realm = realm, ownerId = ownerId, generation = next)
    }

    override suspend fun generationOf(realm: RealmId, ownerId: UserId): AuthRecord.AuthGeneration? {
        generationCalls.incrementAndGet()
        val found = generations[ownerId]
        beforeGenerationReturn?.invoke()
        return found
    }

    override suspend fun bumpPermissionVersion(realm: RealmId?, ownerIds: Set<UserId>) {
        sessions.replaceAll { _, row ->
            if (row.value.ownerId in ownerIds) row.modify { it.copy(permissionVersion = it.permissionVersion + 1) } else row
        }
    }
}
