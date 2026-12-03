package io.peekandpoke.funktor.auth

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.peekandpoke.funktor.auth.domain.AuthRecord
import io.peekandpoke.funktor.auth.domain.TokenHash
import io.peekandpoke.funktor.auth.model.RealmId
import io.peekandpoke.ultra.datetime.Kronos
import io.peekandpoke.ultra.datetime.MpInstant
import io.peekandpoke.ultra.kontainer.Kontainer
import io.peekandpoke.ultra.kontainer.KontainerBuilder
import io.peekandpoke.ultra.security.user.UserId
import io.peekandpoke.ultra.vault.EntityCache
import io.peekandpoke.ultra.vault.Stored
import io.peekandpoke.ultra.vault.value
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

abstract class SessionStoreVaultBaseSpec : FreeSpec() {

    abstract fun KontainerBuilder.configureKontainer()

    abstract fun FunktorAuthBuilder.configureAuth()

    /** Inserts [doc] into the auth records collection as it is, past the codec: an old row's shape. */
    abstract suspend fun Kontainer.insertRaw(doc: Map<String, Any?>)

    /** Checks what the backend's TTL index covers for row [id] after an extend to [expiresAt]; nothing by default. */
    open suspend fun Kontainer.checkTtlCopy(id: String, expiresAt: Long) {}

    suspend fun createKontainer(): Kontainer {
        return createAuthTestContainer(
            configureKontainer = { configureKontainer() },
            configureAuth = { configureAuth() },
        )
    }

    private val kronos = Kronos.systemUtc.mutable()

    private class Fixture(val kontainer: Kontainer, val store: SessionStore.Vault, val storage: AuthRecordStorage)

    private suspend fun fixture(): Fixture {
        val kontainer = createKontainer()
        val storage = kontainer.funktorAuth.deps.storage.authRecords
        storage.adapter.removeAll()

        return Fixture(kontainer, SessionStore.Vault(storage = storage, random = AuthRandom.default, kronos = kronos), storage)
    }

    private suspend fun SessionStore.new(realm: String = "r", owner: String = "u1") =
        create(realm = RealmId(realm), ownerId = UserId(owner), userAgent = "ua", ipAddress = "127.0.0.1", ttl = 30.days)

    /** The row as stored now, expired or not. */
    private suspend fun Fixture.raw(row: Stored<AuthRecord.Session>): AuthRecord.Session =
        storage.adapter.findByTokenHash(row.value.realm, AuthRecord.Session.identifier, row.value.tokenHash)
            .shouldNotBeNull().value as AuthRecord.Session

    init {
        "create stores the hash of the session id, never the id itself" {
            val f = fixture()
            val created = f.store.new()

            created.session.value.tokenHash shouldBe TokenHash.of(created.sessionId)
            created.session.value.token.shouldBeNull()

            withClue("The raw id finds nothing as a stored token") {
                f.storage.adapter.findByToken(RealmId("r"), AuthRecord.Session.identifier, created.sessionId).shouldBeNull()
            }

            f.store.getById(RealmId("r"), created.sessionId).shouldNotBeNull().resolve().apply {
                ownerId shouldBe UserId("u1")
                userAgent shouldBe "ua"
                ipAddress shouldBe "127.0.0.1"
                permissionVersion shouldBe 0L
            }
        }

        "getById respects realm scoping and refuses ids of a silly length" {
            val f = fixture()
            val created = f.store.new(realm = "r1")

            f.store.getById(RealmId("r1"), created.sessionId).shouldNotBeNull()
            f.store.getById(RealmId("r2"), created.sessionId).shouldBeNull()
            f.store.getById(RealmId("r1"), "short").shouldBeNull()
        }

        "an expired row is not found" {
            val f = fixture()
            // Expired at birth: the storage's clock is the kontainer's, so the row is made old instead of the clock
            val expired = f.store.create(RealmId("r"), UserId("u1"), null, null, ttl = (-1).seconds)
            val live = f.store.create(RealmId("r"), UserId("u1"), null, null, ttl = 10.seconds)

            f.store.getById(RealmId("r"), expired.sessionId).shouldBeNull()
            f.store.getById(RealmId("r"), live.sessionId).shouldNotBeNull()
            f.store.listForUser(RealmId("r"), UserId("u1")).map { it._id } shouldBe listOf(live.session._id)
        }

        "listForUser returns every session owned by the user" {
            val f = fixture()
            f.store.new(owner = "u1")
            f.store.new(owner = "u1")
            f.store.new(owner = "u2")

            f.store.listForUser(RealmId("r"), UserId("u1")) shouldHaveSize 2
            f.store.listForUser(RealmId("r"), UserId("u2")) shouldHaveSize 1
        }

        "revoke removes the session" {
            val f = fixture()
            val created = f.store.new()

            f.store.revoke(RealmId("r"), created.sessionId)

            f.store.getById(RealmId("r"), created.sessionId).shouldBeNull()
        }

        "revokeAllForUser removes every session of the user, except the given one" {
            val f = fixture()
            val keep = f.store.new(owner = "u1")
            f.store.new(owner = "u1")
            f.store.new(owner = "u1")
            f.store.new(owner = "u2")

            f.store.revokeAllForUser(RealmId("r"), UserId("u1"), except = keep.sessionId)

            f.store.listForUser(RealmId("r"), UserId("u1")).map { it._id } shouldBe listOf(keep.session._id)
            f.store.listForUser(RealmId("r"), UserId("u2")) shouldHaveSize 1

            f.store.revokeAllForUser(RealmId("r"), UserId("u1"))

            f.store.listForUser(RealmId("r"), UserId("u1")) shouldHaveSize 0
        }

        "revokeOwned ends an own session by its public id, and nobody else's" {
            val f = fixture()
            val mine = f.store.new(owner = "u1")
            val theirs = f.store.new(owner = "u2")

            withClue("Another user's session id ends nothing") {
                f.store.revokeOwned(RealmId("r"), UserId("u1"), theirs.session._key) shouldBe false
                f.store.revokeOwned(RealmId("r"), UserId("u1"), theirs.session._id) shouldBe false
                f.store.getById(RealmId("r"), theirs.sessionId).shouldNotBeNull()
            }

            f.store.revokeOwned(RealmId("r"), UserId("u1"), mine.session._key) shouldBe true
            f.store.getById(RealmId("r"), mine.sessionId).shouldBeNull()
        }

        "bumpPermissionVersion bumps every session of the owner and nobody else's" {
            val f = fixture()
            val a = f.store.new(realm = "r1", owner = "u1")
            val b = f.store.new(realm = "r2", owner = "u1")
            val other = f.store.new(realm = "r1", owner = "u2")

            f.store.bumpPermissionVersion(realm = null, ownerIds = setOf(UserId("u1")))

            f.raw(a.session).permissionVersion shouldBe 1L
            f.raw(b.session).permissionVersion shouldBe 1L
            f.raw(other.session).permissionVersion shouldBe 0L

            f.store.bumpPermissionVersion(realm = RealmId("r1"), ownerIds = setOf(UserId("u1")))

            f.raw(a.session).permissionVersion shouldBe 2L
            withClue("A realm-scoped bump leaves the other realm alone") {
                f.raw(b.session).permissionVersion shouldBe 1L
            }
        }

        "touch writes lastSeenAt only once per interval, and never undoes a bump" {
            val f = fixture()
            val created = f.store.new()
            val read = f.store.getById(RealmId("r"), created.sessionId).shouldNotBeNull()

            // A bump lands after the row was read (as a cached row is)
            f.store.bumpPermissionVersion(null, setOf(UserId("u1")))

            val early = read.value.lastSeenAt.plus(30.seconds)
            f.store.touch(read, early, interval = 1.minutes)
            withClue("Inside the interval nothing is written") {
                f.raw(read).lastSeenAt shouldBe read.value.lastSeenAt
            }

            val later = read.value.lastSeenAt.plus(2.minutes)
            f.store.touch(read, later, interval = 1.minutes)

            f.raw(read).apply {
                lastSeenAt.toEpochMillis() shouldBe later.toEpochMillis()
                withClue("The write sets lastSeenAt only: the bump survives") {
                    permissionVersion shouldBe 1L
                }
            }
        }

        "extend sets expiresAt only, and never undoes a bump" {
            val f = fixture()
            val created = f.store.new()

            f.store.bumpPermissionVersion(null, setOf(UserId("u1")))

            val next = kronos.instantNow().plus(60.days).toEpochSeconds()
            f.store.extend(created.session, next) shouldBe true

            f.raw(created.session).apply {
                expiresAt shouldBe next
                permissionVersion shouldBe 1L
            }

            f.kontainer.checkTtlCopy(created.session._id, next)
        }

        "the newest cut-off of a user counts, and it is the user's and the realm's own" {
            val f = fixture()
            val t1 = kronos.instantNow()
            val t2 = t1.plus(1.minutes)

            f.store.cutoffOf(RealmId("r"), UserId("u1")).shouldBeNull()

            f.store.cutOff(RealmId("r"), UserId("u1"), at = t2, keep = "a-kept-session-id-0000", lifetime = 30.days)
            f.store.cutOff(RealmId("r"), UserId("u1"), at = t1, keep = null, lifetime = 30.days)
            f.store.cutOff(RealmId("r2"), UserId("u1"), at = t2.plus(1.minutes), keep = null, lifetime = 30.days)

            f.store.cutoffOf(RealmId("r"), UserId("u1")).shouldNotBeNull().apply {
                at.toEpochMillis() shouldBe t2.toEpochMillis()
                keep shouldBe TokenHash.of("a-kept-session-id-0000")
            }
            f.store.cutoffOf(RealmId("r"), UserId("u2")).shouldBeNull()
        }

        "an expired cut-off no longer counts" {
            val f = fixture()

            f.store.cutOff(RealmId("r"), UserId("u1"), at = kronos.instantNow(), keep = null, lifetime = (-1).seconds)

            f.store.cutoffOf(RealmId("r"), UserId("u1")).shouldBeNull()
        }

        "a bump of more owners than one statement takes bumps all of them and counts them" {
            val f = fixture()
            val owners = (1..450).map { UserId("many-$it") }
            owners.forEach { f.store.create(RealmId("r"), it, null, null, 30.days) }
            f.store.new(owner = "not-in-it")

            f.storage.bumpSessionVersions(owners) shouldBe 450L

            f.store.listForUser(RealmId("r"), UserId("many-1")).single().value.permissionVersion shouldBe 1L
            f.store.listForUser(RealmId("r"), UserId("many-450")).single().value.permissionVersion shouldBe 1L
            f.store.listForUser(RealmId("r"), UserId("not-in-it")).single().value.permissionVersion shouldBe 0L
        }

        "one bump for several owners bumps all of them" {
            val f = fixture()
            val a = f.store.new(owner = "u1")
            val b = f.store.new(owner = "u2")
            val c = f.store.new(owner = "u3")

            f.store.bumpPermissionVersion(null, setOf(UserId("u1"), UserId("u2")))

            f.raw(a.session).permissionVersion shouldBe 1L
            f.raw(b.session).permissionVersion shouldBe 1L
            f.raw(c.session).permissionVersion shouldBe 0L
        }

        "after the hand-written writes, every session read in the same kontainer sees them, entity cache or not" {
            val f = fixture()
            val created = f.store.new()
            val cache = f.kontainer.get(EntityCache::class)

            // A find puts the row into this kontainer's entity cache
            val read = f.store.getById(RealmId("r"), created.sessionId).shouldNotBeNull()
            cache.getOrPut<Stored<AuthRecord>>(read._id) { null }.shouldNotBeNull()

            // Statements past the repository's save: the cache is not told
            f.store.bumpPermissionVersion(null, setOf(UserId("u1")))
            f.store.touch(read, read.value.lastSeenAt.plus(5.minutes), interval = 1.minutes)
            f.store.extend(read, kronos.instantNow().plus(60.days).toEpochSeconds())
            f.store.cutOff(RealmId("r"), UserId("u1"), kronos.instantNow(), keep = null, lifetime = 30.days)

            withClue("Every session read goes to the database") {
                f.store.getFresh(RealmId("r"), created.sessionId).shouldNotBeNull().value.permissionVersion shouldBe 1L
                f.store.getById(RealmId("r"), created.sessionId).shouldNotBeNull().value.permissionVersion shouldBe 1L
                f.raw(read).permissionVersion shouldBe 1L
                f.store.cutoffOf(RealmId("r"), UserId("u1")).shouldNotBeNull()
                f.store.listForUser(RealmId("r"), UserId("u1")).single().value.permissionVersion shouldBe 1L
            }
        }

        "an old row that still carries deviceFingerprint loads" {
            val f = fixture()
            val sessionId = "an-old-session-id-of-sufficient-length"

            f.kontainer.insertRaw(
                mapOf(
                    "_type" to AuthRecord.Session.identifier,
                    "realm" to "r",
                    "ownerId" to "u1",
                    "expiresAt" to kronos.instantNow().plus(1.days).toEpochSeconds(),
                    "tokenHash" to TokenHash.of(sessionId).value,
                    "deviceFingerprint" to "0123abcd",
                    "userAgent" to "old",
                    "ipAddress" to null,
                )
            )

            f.store.getById(RealmId("r"), sessionId).shouldNotBeNull().resolve().apply {
                userAgent shouldBe "old"
                permissionVersion shouldBe 0L
                lastSeenAt shouldBe MpInstant.Epoch
            }
        }
    }
}
