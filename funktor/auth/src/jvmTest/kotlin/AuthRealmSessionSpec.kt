package io.peekandpoke.funktor.auth

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.ranges.shouldBeIn
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.peekandpoke.funktor.auth.domain.AuthRecord
import io.peekandpoke.funktor.auth.domain.TokenHash
import io.peekandpoke.funktor.auth.model.AuthOrgRef
import io.peekandpoke.funktor.auth.model.AuthSignInResponse
import io.peekandpoke.funktor.auth.model.RealmId
import io.peekandpoke.funktor.auth.provider.AuthProvider
import io.peekandpoke.funktor.core.config.AppConfig
import io.peekandpoke.funktor.messaging.MessagingServices
import io.peekandpoke.funktor.rest.auth.JwtSessionCheck
import io.peekandpoke.ultra.datetime.Kronos
import io.peekandpoke.ultra.datetime.MpInstant
import io.peekandpoke.ultra.log.Log
import io.peekandpoke.ultra.log.NullLog
import io.peekandpoke.ultra.security.jwt.JwtGenerator
import io.peekandpoke.ultra.security.jwt.JwtUserData
import io.peekandpoke.ultra.security.password.PasswordHasher
import io.peekandpoke.ultra.security.user.EmailAddress
import io.peekandpoke.ultra.security.user.OrgId
import io.peekandpoke.ultra.security.user.OrgMembership
import io.peekandpoke.ultra.security.user.SelectedOrg
import io.peekandpoke.ultra.security.user.UserId
import io.peekandpoke.ultra.security.user.UserPermissions
import io.peekandpoke.ultra.vault.Stored
import io.peekandpoke.ultra.vault.value
import kotlinx.serialization.json.JsonObject
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * The realm's share of revocable sessions (ULTRA-00136) without a database: issuing a session with a sign-in, the
 * per-request verdict, and refresh (a live row, the row's version, sliding, the cap). The storage half runs against
 * both backends in `SessionStoreVaultBaseSpec`, the whole flow through the API in funktor/all's
 * `SessionRevocationE2eSpec`.
 */
class AuthRealmSessionSpec : StringSpec({

    "sign-in creates a session row and the token carries its id, version and realm" {
        val f = Fixture()

        val success = f.realm.issueSignIn(f.alice).shouldBeInstanceOf<AuthSignInResponse.Success>()
        val claims = f.claimsOf(success)

        claims.realm shouldBe f.realm.id
        claims.version shouldBe 0L

        val row = f.store.rows.values.single()
        row.value.ownerId shouldBe UserId(f.alice._id)
        row.value.tokenHash shouldBe TokenHash.of(claims.sessionId)
    }

    "the verdict: live, stale on a newer version, ended for a missing row or another user's" {
        val f = Fixture()
        val token = f.realm.issueSignIn(f.alice).shouldBeInstanceOf<AuthSignInResponse.Success>()
        val claims = f.claimsOf(token)
        val payload = f.jwt.verify(token.bearerTokenOf())

        f.system.checkSession(payload) shouldBe JwtSessionCheck.Verdict.Live
        withClue("Seen at sign-in: no touch inside the interval") { f.store.touches shouldBe 0 }

        f.kronos.mutate { advanceBy(2.minutes) }
        f.system.checkSession(payload) shouldBe JwtSessionCheck.Verdict.Live
        withClue("A live session is touched once the interval passed") { f.store.touches shouldBe 1 }

        // Through the auth system, which also drops this instance's cached rows of the user
        f.system.permissionsChanged(null, UserId(f.alice._id))
        f.system.checkSession(payload) shouldBe JwtSessionCheck.Verdict.Stale

        val forBob = f.jwt.verify(
            f.jwt.addClaims(f.jwt.createJwt(JwtUserData(id = UserId(f.bob._id), desc = "b", type = "unit")), claims.toClaims())
        )
        f.system.checkSession(forBob) shouldBe JwtSessionCheck.Verdict.Ended

        f.realm.signOut(UserId(f.alice._id), claims.sessionId)
        f.system.checkSession(payload) shouldBe JwtSessionCheck.Verdict.Ended
    }

    "a token without session claims, or of an unknown realm, is ended; with sessions off everything is live" {
        val f = Fixture()
        val bare = f.jwt.verify(f.jwt.createJwt(JwtUserData(id = UserId(f.alice._id), desc = "a", type = "unit")))

        f.system.checkSession(bare) shouldBe JwtSessionCheck.Verdict.Ended

        val claims = f.claimsOf(f.realm.issueSignIn(f.alice).shouldBeInstanceOf())
        val elsewhere = f.jwt.verify(
            f.jwt.addClaims(
                f.jwt.createJwt(JwtUserData(id = UserId(f.alice._id), desc = "a", type = "unit")),
                claims.copy(realm = RealmId("elsewhere")).toClaims(),
            )
        )
        f.system.checkSession(elsewhere) shouldBe JwtSessionCheck.Verdict.Ended

        Fixture(sessions = false).system.checkSession(bare) shouldBe JwtSessionCheck.Verdict.Live
    }

    "with sessions off a sign-in creates no row and the token carries no session claims" {
        val f = Fixture(sessions = false)

        val success = f.realm.issueSignIn(f.alice).shouldBeInstanceOf<AuthSignInResponse.Success>()

        SessionClaims.of(f.jwt.verify(success.bearerTokenOf())).shouldBeNull()
        f.store.rows.size shouldBe 0
    }

    "refresh needs a live row of the caller: revoked, missing, or another user's is refused" {
        val f = Fixture()
        val claims = f.claimsOf(f.realm.issueSignIn(f.alice).shouldBeInstanceOf())

        shouldThrow<AuthError> { f.realm.refreshToken(UserId(f.alice._id), "unit", null, sessionId = null) }
        shouldThrow<AuthError> { f.realm.refreshToken(UserId(f.bob._id), "unit", null, claims.sessionId) }

        f.store.revoke(f.realm.id, claims.sessionId)

        shouldThrow<AuthError> { f.realm.refreshToken(UserId(f.alice._id), "unit", null, claims.sessionId) }
    }

    "refresh mints the row's current version and keeps the session id" {
        val f = Fixture()
        val claims = f.claimsOf(f.realm.issueSignIn(f.alice).shouldBeInstanceOf())

        f.store.bumpPermissionVersion(null, UserId(f.alice._id))
        f.store.bumpPermissionVersion(null, UserId(f.alice._id))

        val refreshed = f.claimsOf(
            f.realm.refreshToken(UserId(f.alice._id), "unit", null, claims.sessionId).shouldBeInstanceOf()
        )

        refreshed.sessionId shouldBe claims.sessionId
        refreshed.version shouldBe 2L
    }

    "refresh slides the row to now plus the lifetime" {
        val f = Fixture()
        val claims = f.claimsOf(f.realm.issueSignIn(f.alice).shouldBeInstanceOf())

        f.kronos.mutate { advanceBy(20.days) }
        // The clock keeps running: the extension lies between before and after the refresh
        val before = f.kronos.instantNow().plus(30.days).toEpochSeconds()
        f.realm.refreshToken(UserId(f.alice._id), "unit", null, claims.sessionId)
        val after = f.kronos.instantNow().plus(30.days).toEpochSeconds()

        f.store.rows.values.single().value.expiresAt shouldBeIn before..after
    }

    "the cap: the first row ends at the cap at most, refresh never extends past it, and past it refresh is refused" {
        val f = Fixture(maxLifetime = 40.days)
        val claims = f.claimsOf(f.realm.issueSignIn(f.alice).shouldBeInstanceOf())
        val signedInAt = f.store.rows.values.single().value.createdAt

        f.store.rows.values.single().value.expiresAt shouldBe signedInAt.plus(30.days).toEpochSeconds()

        f.kronos.mutate { advanceBy(20.days) }
        f.realm.refreshToken(UserId(f.alice._id), "unit", null, claims.sessionId)

        f.store.rows.values.single().value.expiresAt shouldBe signedInAt.plus(40.days).toEpochSeconds()

        // The row lives until the cap; the cap check itself refuses right at it
        f.store.rows.replaceAll { _, row -> row.modify { it.copy(expiresAt = Long.MAX_VALUE) } }
        f.kronos.mutate { advanceBy(20.days) }

        shouldThrow<AuthError> { f.realm.refreshToken(UserId(f.alice._id), "unit", null, claims.sessionId) }
    }

    "a cap shorter than the lifetime bounds the first row too" {
        val f = Fixture(maxLifetime = 10.days)

        f.realm.issueSignIn(f.alice)

        val row = f.store.rows.values.single().value
        row.expiresAt shouldBe row.createdAt.plus(10.days).toEpochSeconds()
    }

    "sign out, sign out others, end one: only the caller's own sessions" {
        val f = Fixture()
        val a = f.claimsOf(f.realm.issueSignIn(f.alice).shouldBeInstanceOf())
        val b = f.claimsOf(f.realm.issueSignIn(f.alice).shouldBeInstanceOf())
        val c = f.claimsOf(f.realm.issueSignIn(f.alice).shouldBeInstanceOf())
        val bob = f.claimsOf(f.realm.issueSignIn(f.bob).shouldBeInstanceOf())

        withClue("Bob cannot sign Alice out by her session id") {
            f.realm.signOut(UserId(f.bob._id), a.sessionId)
            f.store.getById(f.realm.id, a.sessionId).shouldNotBeNull()
        }

        f.realm.listSessions(UserId(f.alice._id), a.sessionId).let { list ->
            list.size shouldBe 3
            list.count { it.current } shouldBe 1
        }

        val bobRowId = f.realm.listSessions(UserId(f.bob._id), bob.sessionId).single().id
        f.realm.endSession(UserId(f.alice._id), bobRowId) shouldBe false
        f.store.getById(f.realm.id, bob.sessionId).shouldNotBeNull()

        f.realm.signOutOthers(UserId(f.alice._id), a.sessionId)
        f.store.getById(f.realm.id, a.sessionId).shouldNotBeNull()
        f.store.getById(f.realm.id, b.sessionId).shouldBeNull()
        f.store.getById(f.realm.id, c.sessionId).shouldBeNull()

        f.realm.signOut(UserId(f.alice._id), a.sessionId)
        f.store.getById(f.realm.id, a.sessionId).shouldBeNull()
    }

    "a token refreshed on another instance is live here, though this instance cached the row before the bump" {
        val a = Fixture()
        val b = Fixture(shared = a)
        val token = a.signIn(a.alice)

        // Instance A caches the row (version 0)
        a.system.checkSession(a.payloadOf(token)) shouldBe JwtSessionCheck.Verdict.Live

        // The bump and the refresh happen on instance B; A's cache still holds version 0
        b.system.permissionsChanged(null, UserId(b.alice._id))
        val refreshed = b.realm.refreshToken(UserId(b.alice._id), "unit", null, a.claimsOf(token).sessionId)
            .shouldBeInstanceOf<AuthSignInResponse.Success>()
        b.claimsOf(refreshed).version shouldBe 1L

        a.system.checkSession(a.payloadOf(refreshed)) shouldBe JwtSessionCheck.Verdict.Live
        withClue("The old token is stale, judged by the row A now holds") {
            a.system.checkSession(a.payloadOf(token)) shouldBe JwtSessionCheck.Verdict.Stale
        }
    }

    "a token newer than the row in the database is ended" {
        val f = Fixture()
        val token = f.signIn(f.alice)
        val claims = f.claimsOf(token)

        val forged = f.jwt.verify(
            f.jwt.addClaims(
                f.jwt.createJwt(JwtUserData(id = UserId(f.alice._id), desc = "a", type = "unit")),
                claims.copy(version = 7).toClaims(),
            )
        )

        f.system.checkSession(forged) shouldBe JwtSessionCheck.Verdict.Ended
    }

    "sign-in: a permission change while the memberships are read makes the minted token stale" {
        val f = Fixture(withOrg = true)
        // Once, at the first read of the memberships: the row must exist by then
        var fired = false
        f.onMemberships = { if (!fired) { fired = true; f.system.permissionsChanged(null, UserId(it._id)) } }

        val token = f.signIn(f.alice)

        f.system.checkSession(f.payloadOf(token)) shouldBe JwtSessionCheck.Verdict.Stale
    }

    "refresh: a permission change while the memberships are re-derived makes the minted token stale" {
        val f = Fixture(withOrg = true)
        val token = f.signIn(f.alice)
        f.onMemberships = { f.system.permissionsChanged(null, UserId(it._id)) }

        val refreshed = f.realm.refreshToken(UserId(f.alice._id), "unit", OrgId("orgs/acme"), f.claimsOf(token).sessionId)
            .shouldBeInstanceOf<AuthSignInResponse.Success>()

        f.system.checkSession(f.payloadOf(refreshed)) shouldBe JwtSessionCheck.Verdict.Stale
    }

    "the cut-off ends sessions created before it, but the one it keeps" {
        val f = Fixture()
        val kept = f.signIn(f.alice)
        val other = f.signIn(f.alice)
        val bobs = f.signIn(f.bob)

        f.kronos.mutate { advanceBy(1.seconds) }
        f.realm.endSessionsOf(UserId(f.alice._id), keep = f.claimsOf(kept).sessionId)

        f.system.checkSession(f.payloadOf(kept)) shouldBe JwtSessionCheck.Verdict.Live
        f.system.checkSession(f.payloadOf(other)) shouldBe JwtSessionCheck.Verdict.Ended
        f.system.checkSession(f.payloadOf(bobs)) shouldBe JwtSessionCheck.Verdict.Live
    }

    "a row older than the cut-off is ended even when the revocation missed it, and cannot refresh" {
        val f = Fixture()
        val token = f.signIn(f.alice)
        val claims = f.claimsOf(token)

        f.kronos.mutate { advanceBy(1.seconds) }
        // The stamp only, as when the revocation missed the row
        f.store.cutOff(f.realm.id, UserId(f.alice._id), f.kronos.instantNow(), keep = null, lifetime = 30.days)

        // Judged by an instance that has not cached the user's stamp yet (this one has: the sign-in read it)
        val other = Fixture(shared = f)
        other.system.checkSession(other.payloadOf(token)) shouldBe JwtSessionCheck.Verdict.Ended
        shouldThrow<AuthError> { f.realm.refreshToken(UserId(f.alice._id), "unit", null, claims.sessionId) }
    }

    "a sign-in whose credential was checked before the cut-off creates no session" {
        val f = Fixture()
        val checkedAt = f.kronos.instantNow()

        f.kronos.mutate { advanceBy(1.seconds) }
        f.realm.endSessionsOf(UserId(f.alice._id), keep = null)

        shouldThrow<AuthError> { f.signIn(f.alice, checkedAt = checkedAt) }
        f.store.rows.size shouldBe 0

        withClue("A sign-in checked after the cut-off is fine") {
            f.kronos.mutate { advanceBy(1.seconds) }
            f.signIn(f.alice)
            f.store.rows.size shouldBe 1
        }
    }

    "the cap ends the least recently used sessions of the user, never the new one" {
        val f = Fixture(maxSessions = 2)
        val first = f.signIn(f.alice)
        f.kronos.mutate { advanceBy(1.seconds) }
        val second = f.signIn(f.alice)
        f.kronos.mutate { advanceBy(1.seconds) }

        // The first one was used more recently than the second
        f.store.rows.replaceAll { _, row ->
            if (row.value.tokenHash == TokenHash.of(f.claimsOf(first).sessionId)) {
                row.modify { it.copy(lastSeenAt = f.kronos.instantNow()) }
            } else {
                row
            }
        }
        f.kronos.mutate { advanceBy(1.seconds) }

        val third = f.signIn(f.alice)
        f.signIn(f.bob)

        f.store.getById(f.realm.id, f.claimsOf(first).sessionId).shouldNotBeNull()
        f.store.getById(f.realm.id, f.claimsOf(second).sessionId).shouldBeNull()
        f.store.getById(f.realm.id, f.claimsOf(third).sessionId).shouldNotBeNull()
        f.store.rows.values.count { it.value.ownerId == UserId(f.bob._id) } shouldBe 1
    }

    "an app with realms and no session store chosen does not start; an explicit opt-out does" {
        val unconfigured = object : AuthSystem.Deps {
            override val config: AppConfig get() = testAppConfig
            override val kronos: Kronos get() = Kronos.systemUtc
            override val messaging: MessagingServices get() = error("Not needed")
            override val jwtGenerator: JwtGenerator get() = error("Not needed")
            override val storage: AuthSystem.Storage get() = error("Not needed")
            override val passwordHasher: PasswordHasher get() = error("Not needed")
            override val log: Log = NullLog
            override val random: AuthRandom = AuthRandom.default
        }

        val realm = Fixture().realm

        shouldThrow<IllegalStateException> {
            AuthSystem(realms = lazy { listOf(realm) }, deps = lazy { unconfigured }).requireSessionsConfigured()
        }

        val optedOut = object : AuthSystem.Deps by unconfigured {
            override val sessions: SessionStore = SessionStore.Null
        }
        AuthSystem(realms = lazy { listOf(realm) }, deps = lazy { optedOut }).requireSessionsConfigured()

        withClue("An app without realms issues no sessions and is not asked") {
            AuthSystem(realms = lazy { emptyList() }, deps = lazy { unconfigured }).requireSessionsConfigured()
        }
    }
})

private fun AuthSignInResponse.Success.bearerTokenOf(): String = when (val s = session) {
    is AuthSignInResponse.Session.Bearer -> s.token
}

/**
 * A realm on an in-memory session store, a mutable clock and a real JWT generator. [shared] makes this a second
 * instance of the same app: same store, users and clock, its own session cache.
 */
private class Fixture(
    sessions: Boolean = true,
    maxLifetime: Duration? = null,
    maxSessions: Int? = 50,
    /** An org realm with one org; [onMemberships] runs whenever the realm reads the memberships. */
    withOrg: Boolean = false,
    shared: Fixture? = null,
) {
    val kronos: Kronos.Mutable = shared?.kronos ?: Kronos.systemUtc.mutable()
    val jwt: JwtGenerator = shared?.jwt ?: JwtGenerator(testAppConfig.funktor.auth.jwt!!)
    val store: InMemorySessions = shared?.store ?: InMemorySessions(kronos)

    var onMemberships: suspend (Stored<MinimalTestUser>) -> Unit = {}

    private val users: MutableMap<String, Stored<MinimalTestUser>> = shared?.users ?: mutableMapOf()

    private fun user(key: String) = users.getOrPut("users/$key") {
        Stored(
            _id = "users/$key", _key = key, _rev = "",
            value = MinimalTestUser(email = EmailAddress("$key@example.com"), name = key),
        )
    }

    val alice = user("alice")
    val bob = user("bob")

    private val deps = object : AuthSystem.Deps {
        override val config: AppConfig get() = testAppConfig
        override val kronos: Kronos get() = this@Fixture.kronos
        override val messaging: MessagingServices get() = error("Not needed")
        override val jwtGenerator: JwtGenerator get() = jwt
        override val storage: AuthSystem.Storage = AuthSystem.Storage(
            authRecords = lazy {
                AuthRecordStorage(adapter = lazy { AuthRecordStorage.Adapter.Null }, kronos = lazy { this@Fixture.kronos })
            },
        )
        override val passwordHasher: PasswordHasher get() = error("Not needed")
        override val log: Log = NullLog
        override val random: AuthRandom = AuthRandom.default
        override val sessions: SessionStore = if (sessions) store else SessionStore.Null
        override val sessionCache: SessionCache = SessionCache()
    }

    private val org = AuthOrgRef(id = OrgId("orgs/acme"), slug = "acme", name = "Acme")

    val realm = object : AuthRealm<MinimalTestUser> {
        override val id = RealmId("unit")
        override val deps: AuthSystem.Deps get() = this@Fixture.deps
        override val providers: List<AuthProvider> = emptyList()
        override val messaging: AuthRealm.Messaging<MinimalTestUser> = TestMessaging()
        override val tokenConfig = RealmTokenConfig(sessionMaxLifetime = maxLifetime, maxSessionsPerUser = maxSessions)
        override val orgPolicy: OrgPolicy = if (withOrg) OrgPolicy.Required else OrgPolicy.None

        override suspend fun getMemberships(user: Stored<MinimalTestUser>): Set<OrgMembership> {
            onMemberships(user)
            return if (withOrg) setOf(OrgMembership(orgId = org.id)) else emptySet()
        }

        override suspend fun getAccessibleOrgs(memberships: Set<OrgMembership>): List<AuthOrgRef> =
            if (memberships.isEmpty()) emptyList() else listOf(org)

        override suspend fun resolveSelectedOrg(orgId: OrgId, memberships: Set<OrgMembership>): SelectedOrg? =
            memberships.firstOrNull { it.orgId == orgId }?.let { SelectedOrg(orgId = orgId, membership = it) }

        override val users = object : AuthUserAdapter<MinimalTestUser> {
            override suspend fun loadById(id: UserId) = this@Fixture.users[id.value]
            override suspend fun loadByEmail(email: EmailAddress) = error("Not needed")
            override suspend fun createForSignup(params: AuthUserAdapter.CreateUserForSignupParams) = error("Not needed")
            override suspend fun activate(user: Stored<MinimalTestUser>, params: AuthUserAdapter.ActivateUserParams) =
                error("Not needed")

            override suspend fun retire(user: Stored<MinimalTestUser>, retirement: AccountRetirement) = error("Not needed")
            override suspend fun serialize(user: Stored<MinimalTestUser>) = JsonObject(emptyMap())
        }

        override suspend fun generateJwt(user: Stored<MinimalTestUser>, selectedOrg: SelectedOrg?): String =
            jwt.createJwt(
                JwtUserData(id = UserId(user._id), desc = user.value.name, type = "unit"),
                UserPermissions(org = selectedOrg?.orgId),
            )
    }

    val system = AuthSystem(realms = lazy { listOf(realm) }, deps = lazy { deps })

    fun claimsOf(success: AuthSignInResponse.Success): SessionClaims =
        SessionClaims.of(jwt.verify(success.bearerTokenOf())).shouldNotBeNull()

    fun payloadOf(success: AuthSignInResponse.Success) = jwt.verify(success.bearerTokenOf())

    /** Signs [user] in, its credential checked [checkedAt] (default: now). */
    suspend fun signIn(user: Stored<MinimalTestUser>, checkedAt: MpInstant? = null): AuthSignInResponse.Success =
        realm.issueSignIn(user, credentialCheckedAt = checkedAt).shouldBeInstanceOf()
}

/** The session store in memory, with the expiry the database applies. */
private class InMemorySessions(private val kronos: Kronos) : SessionStore {
    val rows = mutableMapOf<String, Stored<AuthRecord.Session>>()
    var touches = 0
    private var counter = 0

    private fun live(row: Stored<AuthRecord.Session>) = row.value.expiresAt > kronos.secondsNow()

    override suspend fun create(
        realm: RealmId, ownerId: UserId, userAgent: String?, ipAddress: String?, ttl: Duration,
    ): SessionStore.Created {
        val now = kronos.instantNow()
        val sessionId = AuthRandom.default.getTokenAsBase64(64)
        val key = "s${++counter}"
        val row = Stored(
            _id = "sessions/$key", _key = key, _rev = "",
            value = AuthRecord.Session(
                realm = realm, ownerId = ownerId, expiresAt = now.plus(ttl).toEpochSeconds(), createdAt = now,
                tokenHash = TokenHash.of(sessionId), userAgent = userAgent, ipAddress = ipAddress, lastSeenAt = now,
            ),
        )
        rows[row._id] = row

        return SessionStore.Created(sessionId, row)
    }

    override suspend fun getById(realm: RealmId, sessionId: String): Stored<AuthRecord.Session>? =
        rows.values.firstOrNull { it.value.realm == realm && it.value.tokenHash == TokenHash.of(sessionId) }
            ?.takeIf { live(it) }

    override suspend fun touch(session: Stored<AuthRecord.Session>, now: MpInstant, interval: Duration) {
        touches++
    }

    override suspend fun extend(session: Stored<AuthRecord.Session>, expiresAt: Long): Boolean {
        val row = rows[session._id] ?: return false
        rows[session._id] = row.modify { it.copy(expiresAt = expiresAt) }
        return true
    }

    override suspend fun listForUser(realm: RealmId, ownerId: UserId) =
        rows.values.filter { it.value.realm == realm && it.value.ownerId == ownerId && live(it) }

    override suspend fun revoke(realm: RealmId, sessionId: String) {
        getById(realm, sessionId)?.let { rows.remove(it._id) }
    }

    override suspend fun revokeOwned(realm: RealmId, ownerId: UserId, id: String): Boolean {
        val found = listForUser(realm, ownerId).firstOrNull { it._id == id || it._key == id } ?: return false
        return rows.remove(found._id) != null
    }

    override suspend fun revokeAllForUser(realm: RealmId, ownerId: UserId, except: String?) {
        val keep = except?.let { getById(realm, it)?._id }
        rows.values.removeIf { it.value.realm == realm && it.value.ownerId == ownerId && it._id != keep }
    }

    val cutoffs = mutableListOf<AuthRecord.SessionCutoff>()

    override suspend fun cutoffOf(realm: RealmId, ownerId: UserId): AuthRecord.SessionCutoff? =
        cutoffs.filter { it.realm == realm && it.ownerId == ownerId }.maxByOrNull { it.at }

    override suspend fun cutOff(realm: RealmId, ownerId: UserId, at: MpInstant, keep: String?, lifetime: Duration) {
        cutoffs += AuthRecord.SessionCutoff(
            realm = realm, ownerId = ownerId, expiresAt = at.plus(lifetime).toEpochSeconds(), at = at,
            keep = keep?.let { TokenHash.of(it) },
        )
    }

    override suspend fun bumpPermissionVersion(realm: RealmId?, ownerId: UserId) {
        rows.replaceAll { _, row ->
            if (row.value.ownerId == ownerId && (realm == null || row.value.realm == realm)) {
                row.modify { it.copy(permissionVersion = it.permissionVersion + 1) }
            } else {
                row
            }
        }
    }
}
