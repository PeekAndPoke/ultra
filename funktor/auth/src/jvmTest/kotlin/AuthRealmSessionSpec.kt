package io.peekandpoke.funktor.auth

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.ranges.shouldBeIn
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import io.peekandpoke.funktor.auth.domain.AuthRecord
import io.peekandpoke.funktor.auth.domain.TokenHash
import io.peekandpoke.funktor.auth.model.AuthActivateAccountRequest
import io.peekandpoke.funktor.auth.model.AuthOrgRef
import io.peekandpoke.funktor.auth.model.AuthProviderModel
import io.peekandpoke.funktor.auth.model.AuthProviderModel.Capability
import io.peekandpoke.funktor.auth.model.AuthSignInRequest
import io.peekandpoke.funktor.auth.model.AuthSignInResponse
import io.peekandpoke.funktor.auth.model.AuthSignUpRequest
import io.peekandpoke.funktor.auth.model.AuthUser
import io.peekandpoke.funktor.auth.model.PasswordPolicy
import io.peekandpoke.funktor.auth.model.RealmId
import io.peekandpoke.funktor.auth.provider.AuthProvider
import io.peekandpoke.funktor.core.config.AppConfig
import io.peekandpoke.funktor.core.lifecycle.AppStartFindings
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
import io.peekandpoke.ultra.vault.RemoveResult
import io.peekandpoke.ultra.vault.Stored
import io.peekandpoke.ultra.vault.value
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import org.slf4j.helpers.NOPLogger

/**
 * The realm's share of revocable sessions (ULTRA-00136) without a database: issuing a session with a sign-in, the
 * per-request verdict, and refresh (a live row, the row's version, sliding, the cap). The storage half runs against
 * both backends in `SessionStoreVaultBaseSpec`, the whole flow through the API in funktor/all's
 * `SessionRevocationE2eSpec`.
 */
class AuthRealmSessionSpec : StringSpec({

    "sign-in creates a session row and the token carries its id, version and realm" {
        val f = Fixture()

        val success = f.realm.issueSignIn(f.alice, 0L).shouldBeInstanceOf<AuthSignInResponse.Success>()
        val claims = f.claimsOf(success)

        claims.realm shouldBe f.realm.id
        claims.version shouldBe 0L

        val row = f.store.rows.values.single()
        row.value.ownerId shouldBe UserId(f.alice._id)
        row.value.tokenHash shouldBe TokenHash.of(claims.sessionId)
    }

    "the verdict: live, stale on a newer version, ended for a missing row or another user's" {
        val f = Fixture()
        val token = f.realm.issueSignIn(f.alice, 0L).shouldBeInstanceOf<AuthSignInResponse.Success>()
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

        val claims = f.claimsOf(f.realm.issueSignIn(f.alice, 0L).shouldBeInstanceOf())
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

        val success = f.realm.issueSignIn(f.alice, 0L).shouldBeInstanceOf<AuthSignInResponse.Success>()

        SessionClaims.of(f.jwt.verify(success.bearerTokenOf())).shouldBeNull()
        f.store.rows.size shouldBe 0
    }

    "refresh needs a live row of the caller: revoked, missing, or another user's is refused" {
        val f = Fixture()
        val claims = f.claimsOf(f.realm.issueSignIn(f.alice, 0L).shouldBeInstanceOf())

        shouldThrow<AuthError> { f.realm.refreshToken(UserId(f.alice._id), "unit", null, sessionId = null) }
        shouldThrow<AuthError> { f.realm.refreshToken(UserId(f.bob._id), "unit", null, claims.sessionId) }

        f.store.revoke(f.realm.id, claims.sessionId)

        shouldThrow<AuthError> { f.realm.refreshToken(UserId(f.alice._id), "unit", null, claims.sessionId) }
    }

    "refresh mints the row's current version and keeps the session id" {
        val f = Fixture()
        val claims = f.claimsOf(f.realm.issueSignIn(f.alice, 0L).shouldBeInstanceOf())

        f.store.bumpPermissionVersion(null, setOf(UserId(f.alice._id)))
        f.store.bumpPermissionVersion(null, setOf(UserId(f.alice._id)))

        val refreshed = f.claimsOf(
            f.realm.refreshToken(UserId(f.alice._id), "unit", null, claims.sessionId).shouldBeInstanceOf()
        )

        refreshed.sessionId shouldBe claims.sessionId
        refreshed.version shouldBe 2L
    }

    "refresh slides the row to now plus the lifetime" {
        val f = Fixture()
        val claims = f.claimsOf(f.realm.issueSignIn(f.alice, 0L).shouldBeInstanceOf())

        f.kronos.mutate { advanceBy(20.days) }
        // The clock keeps running: the extension lies between before and after the refresh
        val before = f.kronos.instantNow().plus(30.days).toEpochSeconds()
        f.realm.refreshToken(UserId(f.alice._id), "unit", null, claims.sessionId)
        val after = f.kronos.instantNow().plus(30.days).toEpochSeconds()

        f.store.rows.values.single().value.expiresAt shouldBeIn before..after
    }

    "the cap: the first row ends at the cap at most, refresh never extends past it, and past it refresh is refused" {
        val f = Fixture(maxLifetime = 40.days)
        val claims = f.claimsOf(f.realm.issueSignIn(f.alice, 0L).shouldBeInstanceOf())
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

        f.realm.issueSignIn(f.alice, 0L)

        val row = f.store.rows.values.single().value
        row.expiresAt shouldBe row.createdAt.plus(10.days).toEpochSeconds()
    }

    "sign out, sign out others, end one: only the caller's own sessions" {
        val f = Fixture()
        val a = f.claimsOf(f.realm.issueSignIn(f.alice, 0L).shouldBeInstanceOf())
        val b = f.claimsOf(f.realm.issueSignIn(f.alice, 0L).shouldBeInstanceOf())
        val c = f.claimsOf(f.realm.issueSignIn(f.alice, 0L).shouldBeInstanceOf())
        val bob = f.claimsOf(f.realm.issueSignIn(f.bob, 0L).shouldBeInstanceOf())

        withClue("Bob cannot sign Alice out by her session id") {
            f.realm.signOut(UserId(f.bob._id), a.sessionId)
            f.store.getById(f.realm.id, a.sessionId).shouldNotBeNull()
        }

        f.realm.listSessions(UserId(f.alice._id), a.sessionId).let { list ->
            list.size shouldBe 3
            list.count { it.current } shouldBe 1
        }

        val bobRowId = f.realm.listSessions(UserId(f.bob._id), bob.sessionId).single().id
        f.realm.endSession(UserId(f.alice._id), bobRowId, callerSessionId = a.sessionId) shouldBe false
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

    "a generation step ends the user's sessions behind it, but the one it keeps, which is re-stamped" {
        val f = Fixture()
        val kept = f.signIn(f.alice)
        val other = f.signIn(f.alice)
        val bobs = f.signIn(f.bob)
        val alice = UserId(f.alice._id)

        f.realm.advanceAuthGeneration(alice, expected = 0, password = null, keep = f.claimsOf(kept).sessionId) shouldBe true
        f.realm.endSessionsOf(alice, keep = f.claimsOf(kept).sessionId, generation = 1)

        f.system.checkSession(f.payloadOf(kept)) shouldBe JwtSessionCheck.Verdict.Live
        f.system.checkSession(f.payloadOf(other)) shouldBe JwtSessionCheck.Verdict.Ended
        f.system.checkSession(f.payloadOf(bobs)) shouldBe JwtSessionCheck.Verdict.Live
        f.store.getById(f.realm.id, f.claimsOf(kept).sessionId).shouldNotBeNull().value.generation shouldBe 1L
    }

    "a row behind the generation is ended even when the revocation missed it, and cannot refresh" {
        val f = Fixture()
        val token = f.signIn(f.alice)
        val claims = f.claimsOf(token)

        // The step only, as when the revocation missed the row
        f.realm.advanceAuthGeneration(UserId(f.alice._id), expected = 0, password = null, keep = null) shouldBe true

        // Judged by an instance that has not cached the user's generation yet
        val other = Fixture(shared = f)
        other.system.checkSession(other.payloadOf(token)) shouldBe JwtSessionCheck.Verdict.Ended
        f.system.checkSession(f.payloadOf(token)) shouldBe JwtSessionCheck.Verdict.Ended
        shouldThrow<AuthError> { f.realm.refreshToken(UserId(f.alice._id), "unit", null, claims.sessionId) }
    }

    "the kept session is live one step behind (before its re-stamp), not two" {
        val f = Fixture()
        val kept = f.signIn(f.alice)
        val alice = UserId(f.alice._id)
        val sid = f.claimsOf(kept).sessionId

        f.realm.advanceAuthGeneration(alice, expected = 0, password = null, keep = sid) shouldBe true
        f.system.checkSession(f.payloadOf(kept)) shouldBe JwtSessionCheck.Verdict.Live

        f.realm.advanceAuthGeneration(alice, expected = 1, password = null, keep = sid) shouldBe true
        f.system.checkSession(f.payloadOf(kept)) shouldBe JwtSessionCheck.Verdict.Ended
    }

    "a session changing the password twice survives both: the re-stamp carries it" {
        val f = Fixture()
        val kept = f.signIn(f.alice)
        val alice = UserId(f.alice._id)
        val sid = f.claimsOf(kept).sessionId

        listOf(0L, 1L).forEach { generation ->
            f.realm.advanceAuthGeneration(alice, expected = generation, password = null, keep = sid) shouldBe true
            f.realm.endSessionsOf(alice, keep = sid, generation = generation + 1)
        }

        f.system.checkSession(f.payloadOf(kept)) shouldBe JwtSessionCheck.Verdict.Live
    }

    "a kept session that changed the password twice is live on an instance that cached its row before" {
        val a = Fixture()
        val token = a.signIn(a.alice)
        val sid = a.claimsOf(token).sessionId
        val alice = UserId(a.alice._id)

        // Instance B holds the row at generation 0 in its cache
        val b = Fixture(shared = a)
        b.realm.sessions.getById(b.realm.id, sid).shouldNotBeNull().value.generation shouldBe 0L

        listOf(0L, 1L).forEach { generation ->
            a.realm.advanceAuthGeneration(alice, expected = generation, password = null, keep = sid) shouldBe true
            a.realm.endSessionsOf(alice, keep = sid, generation = generation + 1)
        }

        withClue("B re-reads the row before ending it: it was re-stamped to 2") {
            b.system.checkSession(b.payloadOf(token)) shouldBe JwtSessionCheck.Verdict.Live
        }

        withClue("A row really behind stays ended after the re-read") {
            a.realm.advanceAuthGeneration(alice, expected = 2, password = null, keep = null) shouldBe true
            Fixture(shared = a).system.checkSession(a.payloadOf(token)) shouldBe JwtSessionCheck.Verdict.Ended
        }
    }

    "the re-stamp and the keep exemption are the user's own, and only ever move a row up" {
        val f = Fixture()
        val alice = UserId(f.alice._id)
        val bobs = f.claimsOf(f.signIn(f.bob)).sessionId
        val ahead = f.claimsOf(f.signIn(f.alice, generation = 3)).sessionId

        withClue("Alice's step keeping Bob's session re-stamps nothing of Bob's") {
            f.realm.endSessionsOf(alice, keep = bobs, generation = 1)
            f.store.getById(f.realm.id, bobs).shouldNotBeNull().value.generation shouldBe 0L
        }

        withClue("A row ahead of the generation is never stamped down") {
            f.realm.endSessionsOf(alice, keep = ahead, generation = 1)
            f.store.getById(f.realm.id, ahead).shouldNotBeNull().value.generation shouldBe 3L
        }

        withClue("A generation keeping another user's session does not keep it") {
            val bobsRow = f.store.getById(f.realm.id, bobs).shouldNotBeNull().value
            AuthRecord.AuthGeneration(
                realm = f.realm.id, ownerId = alice, generation = 1, keep = TokenHash.of(bobs),
            ).ends(bobsRow) shouldBe true
        }
    }

    "of two steps from the same generation exactly one wins" {
        val f = Fixture()
        val alice = UserId(f.alice._id)

        f.realm.advanceAuthGeneration(alice, expected = 0, password = "a", keep = null) shouldBe true
        f.realm.advanceAuthGeneration(alice, expected = 0, password = "b", keep = null) shouldBe false
        f.realm.authGenerationOf(alice) shouldBe 1L

        withClue("a bump re-reads and always lands") {
            f.realm.bumpAuthGeneration(alice, password = "c") shouldBe 2L
        }
    }

    "a bump overtaken between its read and its write re-reads and lands; one overtaken every time gives up" {
        val f = Fixture()
        val alice = UserId(f.alice._id)

        /** Another node's step: lands before the compare of the conditional write. */
        fun stepElsewhere(realm: RealmId, owner: UserId) {
            val key = AuthRecord.AuthGeneration.keyOf(realm, owner)
            f.generations[key] = AuthRecord.AuthGeneration(
                realm = realm, ownerId = owner, generation = (f.generations[key]?.generation ?: 0L) + 1,
            )
        }

        var overtaken = 0
        f.beforeAdvance = { realm, owner -> if (overtaken++ < 3) stepElsewhere(realm, owner) }

        f.realm.bumpAuthGeneration(alice, password = "reset") shouldBe 4L
        f.realm.authGenerationOf(alice) shouldBe 4L
        f.generations.values.single().password shouldBe "reset"

        f.beforeAdvance = { realm, owner -> stepElsewhere(realm, owner) }
        shouldThrow<IllegalStateException> { f.realm.bumpAuthGeneration(alice, password = "reset") }
            .message.shouldNotBeNull() shouldContain "attempts lost"
    }

    "a sign-in whose credential was checked before a generation step creates no session" {
        val f = Fixture()
        val before = f.realm.authGenerationOf(UserId(f.alice._id))

        f.realm.bumpAuthGeneration(UserId(f.alice._id), password = null)

        shouldThrow<AuthError> { f.signIn(f.alice, generation = before) }
        f.store.rows.size shouldBe 0

        withClue("A sign-in that read the generation after the step is fine") {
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

    "a sign-in whose credential check races a password change creates no session" {
        val f = Fixture()

        shouldThrow<AuthError> {
            f.realm.signIn(AuthSignInRequest.EmailAndPassword(provider = "stepping", email = "a@x.y", password = "x"))
        }

        f.store.rows.size shouldBe 0
    }

    "sign-up reads the generation after the provider, activation carries the one it reached: both sign in" {
        val f = Fixture()

        f.realm.signUp(AuthSignUpRequest.EmailAndPassword(provider = "stepping", email = "a@x.y"))
            .signIn.shouldNotBeNull()

        f.realm.activate(
            AuthActivateAccountRequest(provider = "stepping", token = "t", password = "Abcdef12!x", displayName = "A"),
        ).signIn.shouldNotBeNull()
    }

    "select-org: a password change after the sign-in's generation read refuses the selection" {
        val f = Fixture(withOrg = true, twoOrgs = true)
        var fired = false
        // After the sign-in read the generation, before the selection token is written: a reset on another node
        f.onMemberships = {
            if (!fired) {
                fired = true
                val generation = f.realm.bumpAuthGeneration(UserId(it._id), password = null)
                f.realm.endSessionsOf(UserId(it._id), keep = null, generation = generation)
            }
        }

        val pending = f.realm.issueSignIn(f.alice, 0L)
            .shouldBeInstanceOf<AuthSignInResponse.OrgSelectionRequired>()

        shouldThrow<AuthError> { f.realm.selectOrg(pending.selectionToken, OrgId("orgs/acme")) }
        f.store.rows.size shouldBe 0
    }

    "select-org with no password change in between signs in" {
        val f = Fixture(withOrg = true, twoOrgs = true)

        val pending = f.realm.issueSignIn(f.alice, 0L)
            .shouldBeInstanceOf<AuthSignInResponse.OrgSelectionRequired>()

        f.realm.selectOrg(pending.selectionToken, OrgId("orgs/acme")).shouldBeInstanceOf<AuthSignInResponse.Success>()
    }

    "the self-service endpoints refuse a caller behind the generation and list no row behind it" {
        val f = Fixture()
        val alice = UserId(f.alice._id)
        val a = f.claimsOf(f.signIn(f.alice)).sessionId
        f.signIn(f.alice)
        val rowB = f.store.rows.values.last()._key

        // A step whose session end has not run (yet): the rows are still there, behind it
        f.realm.bumpAuthGeneration(alice, password = null)

        shouldThrow<AuthError> { f.realm.signOutOthers(alice, a) }
        shouldThrow<AuthError> { f.realm.listSessions(alice, a) }
        shouldThrow<AuthError> { f.realm.endSession(alice, rowB, callerSessionId = a) }
        f.store.rows.size shouldBe 2

        val c = f.claimsOf(f.signIn(f.alice)).sessionId
        f.realm.listSessions(alice, c).map { it.current } shouldBe listOf(true)
    }

    "a failed password switch ends the sessions on this instance at once, past its session cache" {
        val f = Fixture()
        val alice = UserId(f.alice._id)
        val token = f.signIn(f.alice)
        val payload = f.payloadOf(token)

        withClue("This instance caches the row") { f.system.checkSession(payload) shouldBe JwtSessionCheck.Verdict.Live }

        f.realm.endSessionsAfterFailedSwitch(alice, keep = null, from = 0)

        f.system.checkSession(payload) shouldBe JwtSessionCheck.Verdict.Ended
    }

    "sign out others ends only the generation it checked: a step and a sign-in meanwhile survive" {
        val f = Fixture()
        val alice = UserId(f.alice._id)
        val a = f.claimsOf(f.signIn(f.alice)).sessionId
        val b = f.claimsOf(f.signIn(f.alice)).sessionId
        var c: String? = null

        // After the check read generation 0: a reset elsewhere steps to 1, and the user signs in at 1
        f.store.afterGenerationRead = {
            f.generations[AuthRecord.AuthGeneration.keyOf(f.realm.id, alice)] =
                AuthRecord.AuthGeneration(realm = f.realm.id, ownerId = alice, generation = 1)
            c = f.store.create(f.realm.id, alice, null, null, 1.days, generation = 1).sessionId
        }

        f.realm.signOutOthers(alice, a)

        f.store.getById(f.realm.id, a).shouldNotBeNull()
        f.store.getById(f.realm.id, b).shouldBeNull()
        withClue("the session signed in after the step is not the caller's to end") {
            f.store.getById(f.realm.id, c.shouldNotBeNull()).shouldNotBeNull()
        }
    }

    "sign out others ends up to the caller's own row's generation, though the generation read answers none" {
        val f = Fixture()
        val alice = UserId(f.alice._id)
        // Rows at 2 while the generation read answers null (a store that answers none): the caller's row bounds it
        val a = f.store.create(f.realm.id, alice, null, null, 1.days, generation = 2).sessionId
        val b = f.store.create(f.realm.id, alice, null, null, 1.days, generation = 2).sessionId

        f.realm.signOutOthers(alice, a)

        f.store.getById(f.realm.id, a).shouldNotBeNull()
        f.store.getById(f.realm.id, b).shouldBeNull()
    }

    "setPasswordOf refuses a blank or an over-long password before hashing it" {
        val f = Fixture()
        val alice = UserId(f.alice._id)

        // The fixture's hasher fails with an IllegalStateException: reaching it is a failure
        listOf("", "   ", "a".repeat(PasswordPolicy.MAX_LENGTH + 1)).forEach { password ->
            shouldThrow<IllegalArgumentException> { f.realm.setPasswordOf(alice, password) }
        }

        f.generations shouldBe emptyMap()
    }

    "a re-stamp that fails does not stop ending the other sessions" {
        val f = Fixture()
        val kept = f.signIn(f.alice)
        val other = f.signIn(f.alice)
        f.store.failRestamp = true

        f.realm.endSessionsOf(UserId(f.alice._id), keep = f.claimsOf(kept).sessionId, generation = 1)

        f.store.getById(f.realm.id, f.claimsOf(kept).sessionId).shouldNotBeNull()
        f.store.getById(f.realm.id, f.claimsOf(other).sessionId).shouldBeNull()
    }

    "without a generation every session but the kept one ends" {
        val f = Fixture()
        val kept = f.signIn(f.alice)
        f.signIn(f.alice)

        f.realm.endSessionsOf(UserId(f.alice._id), keep = f.claimsOf(kept).sessionId, generation = null)

        f.store.rows.values.single().value.tokenHash shouldBe TokenHash.of(f.claimsOf(kept).sessionId)
    }

    "a hung database cannot hold ending the sessions forever: the bound fires" {
        val f = Fixture(sessionWriteTimeout = 200.milliseconds)
        f.signIn(f.alice)
        f.store.hangRevoke = true

        val started = System.currentTimeMillis()
        shouldThrow<IllegalStateException> { f.realm.endSessionsOf(UserId(f.alice._id), keep = null, generation = 1) }

        (System.currentTimeMillis() - started < 10_000) shouldBe true
    }

    "a bump that fails part-way still drops this instance's cached rows" {
        val f = Fixture()
        val token = f.signIn(f.alice)
        f.system.checkSession(f.payloadOf(token)) shouldBe JwtSessionCheck.Verdict.Live

        f.store.failBumpAfterWrite = true
        shouldThrow<IllegalStateException> { f.system.permissionsChanged(null, UserId(f.alice._id)) }

        f.system.checkSession(f.payloadOf(token)) shouldBe JwtSessionCheck.Verdict.Stale
    }

    "the session start check and the duplicate realm check both report, neither hides the other" {
        val f = Fixture()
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
        val system = AuthSystem(realms = lazy { listOf(f.realm, f.realm) }, deps = lazy { unconfigured })

        val findings = AppStartFindings()
        AuthSystemAppHooks(lazy { system }, findings).check(NOPLogger.NOP_LOGGER)

        findings.errors shouldBe listOf(
            AppStartFindings.Finding(AuthSystemAppHooks.SOURCE, SessionStore.Unconfigured.MESSAGE),
            AppStartFindings.Finding(AuthSystemAppHooks.SOURCE, "Found duplicated authentication realms: [${f.realm.id}]"),
        )
    }

    "a realm check that cannot run is ONE error (fail closed)" {
        val f = Fixture()
        val system = AuthSystem(realms = lazy { error("x") }, deps = lazy { f.system.deps })

        val findings = AppStartFindings()
        AuthSystemAppHooks(lazy { system }, findings).check(NOPLogger.NOP_LOGGER)

        findings.errors shouldBe listOf(
            AppStartFindings.Finding(
                AuthSystemAppHooks.SOURCE,
                "The realm check could not run (IllegalStateException), see the log",
            ),
        )
    }

    "a session store check that cannot run is ONE error (fail closed)" {
        val f = Fixture()
        val system = AuthSystem(realms = lazy { listOf(f.realm) }, deps = lazy { error("x") })

        val findings = AppStartFindings()
        AuthSystemAppHooks(lazy { system }, findings).check(NOPLogger.NOP_LOGGER)

        findings.errors shouldBe listOf(
            AppStartFindings.Finding(
                AuthSystemAppHooks.SOURCE,
                "The session store check could not run (IllegalStateException), see the log",
            ),
        )
    }

    "the session write bound must be positive" {
        shouldThrow<IllegalArgumentException> { RealmTokenConfig(sessionWriteTimeout = Duration.ZERO) }
        shouldThrow<IllegalArgumentException> { RealmTokenConfig(sessionWriteTimeout = (-1).seconds) }
    }

    "a failed read of the generation leaves no session row behind" {
        val f = Fixture()
        f.store.failGenerationRead = true

        shouldThrow<IllegalStateException> { f.signIn(f.alice) }
        f.store.rows.size shouldBe 0
    }

    "a failing eviction does not fail the sign-in" {
        val f = Fixture(maxSessions = 1)
        f.signIn(f.alice)
        f.store.failList = true

        f.signIn(f.alice)
        f.store.rows.size shouldBe 2
    }

    "a refresh whose row is gone by the time it is extended hands out no token" {
        val f = Fixture()
        val claims = f.claimsOf(f.signIn(f.alice))
        f.store.failExtend = true

        shouldThrow<AuthError> { f.realm.refreshToken(UserId(f.alice._id), "unit", null, claims.sessionId) }
    }

    "with no session store chosen a sign-in fails with the start-up message and every token is ended" {
        val f = Fixture(storeOverride = SessionStore.Unconfigured)

        shouldThrow<IllegalStateException> { f.signIn(f.alice) }.message shouldBe SessionStore.Unconfigured.MESSAGE

        val token = Fixture().let { it.signIn(it.alice) }
        val payload = f.jwt.verify(token.bearerTokenOf())
        f.system.checkSession(payload) shouldBe JwtSessionCheck.Verdict.Ended
    }

    "session ids are never rendered" {
        val f = Fixture()
        val created = f.store.create(f.realm.id, UserId(f.alice._id), null, null, 1.days, 0L)
        val claims = SessionClaims(sessionId = created.sessionId, version = 0, realm = f.realm.id)

        created.toString().contains(created.sessionId) shouldBe false
        claims.toString().contains(created.sessionId) shouldBe false
    }

    "an app with no session store chosen does not start; an explicit opt-out does" {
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

        /** The errors the start hook reports for [realms] on [deps]. */
        fun errorsOf(realms: List<AuthRealm<*>>, deps: AuthSystem.Deps): List<AppStartFindings.Finding> {
            val findings = AppStartFindings()
            val system = AuthSystem(realms = lazy { realms }, deps = lazy { deps })
            AuthSystemAppHooks(lazy { system }, findings).check(NOPLogger.NOP_LOGGER)
            return findings.errors
        }

        val refused = listOf(AppStartFindings.Finding(AuthSystemAppHooks.SOURCE, SessionStore.Unconfigured.MESSAGE))

        errorsOf(listOf(realm), unconfigured) shouldBe refused

        val optedOut = object : AuthSystem.Deps by unconfigured {
            override val sessions: SessionStore = SessionStore.Null
        }
        errorsOf(listOf(realm), optedOut) shouldBe emptyList()

        withClue("Realms or not: an app without realms is refused as well") {
            errorsOf(emptyList(), unconfigured) shouldBe refused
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
    /** With [withOrg]: two orgs, so a sign-in answers OrgSelectionRequired. */
    twoOrgs: Boolean = false,
    shared: Fixture? = null,
    /** The store the deps hand out; default: [store] (sessions on) or [SessionStore.Null]. */
    storeOverride: SessionStore? = null,
    sessionWriteTimeout: Duration = 30.seconds,
) {
    val kronos: Kronos.Mutable = shared?.kronos ?: Kronos.systemUtc.mutable()
    val jwt: JwtGenerator = shared?.jwt ?: JwtGenerator(testAppConfig.funktor.auth.jwt!!)
    val store: InMemorySessions = shared?.store ?: InMemorySessions(kronos) { realm, owner ->
        generations[AuthRecord.AuthGeneration.keyOf(realm, owner)]
    }

    /** The auth records other than sessions: selection tokens, in memory. */
    val records: MutableMap<String, Stored<AuthRecord>> = shared?.records ?: linkedMapOf()

    /** Runs inside each conditional generation write, before its compare: lets a spec land a step in between. */
    var beforeAdvance: ((RealmId, UserId) -> Unit)? = null

    /** The users' auth generations, by `AuthGeneration.keyOf`. */
    val generations: MutableMap<String, AuthRecord.AuthGeneration> = shared?.generations ?: mutableMapOf()

    private val adapter = object : AuthRecordStorage.Adapter by AuthRecordStorage.Adapter.Null {
        override suspend fun <T : AuthRecord> createRecord(new: T): Stored<T> {
            @Suppress("UNCHECKED_CAST")
            val stamped = new.withCreatedAt(kronos.instantNow()) as T
            val key = "r${records.size + 1}"
            return Stored(_id = "records/$key", _key = key, _rev = "", value = stamped).also { records[it._id] = it }
        }

        override suspend fun findByTokenHash(realm: RealmId, type: String, hash: TokenHash): Stored<AuthRecord>? =
            records.values.firstOrNull { it.value.tokenHash == hash }

        override suspend fun removeById(id: String) =
            RemoveResult(count = if (records.remove(id) != null) 1 else 0, query = null)

        override suspend fun findLatest(realm: RealmId, type: String, owner: UserId): Stored<AuthRecord>? =
            if (type != AuthRecord.AuthGeneration.identifier) {
                null
            } else {
                generations[AuthRecord.AuthGeneration.keyOf(realm, owner)]?.let {
                    Stored(_id = "records/${it.realm}-${it.ownerId}", _key = "g", _rev = "", value = it)
                }
            }

        override suspend fun advanceGeneration(
            realm: RealmId, owner: UserId, expected: Long, password: String?, keep: TokenHash?,
        ): Boolean {
            beforeAdvance?.invoke(realm, owner)
            val key = AuthRecord.AuthGeneration.keyOf(realm, owner)
            if ((generations[key]?.generation ?: 0L) != expected) return false
            generations[key] = AuthRecord.AuthGeneration(
                realm = realm, ownerId = owner, generation = expected + 1,
                password = password ?: generations[key]?.password, keep = keep,
            )
            return true
        }
    }

    /** Steps the user's generation while it "checks the credential", as a concurrent reset would. */
    val steppingProvider: AuthProvider = object : AuthProvider {
        override val id = "stepping"
        override val capabilities = setOf(Capability.SignIn, Capability.SignUp)

        override fun asApiModel() = AuthProviderModel(id = id, type = id, capabilities = capabilities, config = JsonObject(emptyMap()))

        private suspend fun step(user: Stored<MinimalTestUser>): Stored<MinimalTestUser> {
            val generation = realm.bumpAuthGeneration(UserId(user._id), password = null)
            realm.endSessionsOf(UserId(user._id), keep = null, generation = generation)
            return user
        }

        @Suppress("UNCHECKED_CAST")
        override suspend fun <USER : AuthUser> signInChecked(realm: AuthRealm<USER>, request: AuthSignInRequest) =
            AuthProvider.CheckedSignIn(
                generation = realm.authGenerationOf(UserId(alice._id)),
                // read BEFORE the "check", which a reset overtakes
                user = step(alice) as Stored<USER>,
            )

        @Suppress("UNCHECKED_CAST")
        override suspend fun <USER : AuthUser> signUp(realm: AuthRealm<USER>, request: AuthSignUpRequest) =
            AuthProvider.SignUpResult(user = step(alice) as Stored<USER>, requiresActivation = false)

        @Suppress("UNCHECKED_CAST")
        override suspend fun <USER : AuthUser> activateAccount(
            realm: AuthRealm<USER>, request: AuthActivateAccountRequest,
        ) = step(alice) as Stored<USER>
    }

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
            authRecords = lazy { AuthRecordStorage(adapter = lazy { adapter }, kronos = lazy { this@Fixture.kronos }) },
        )
        override val passwordHasher: PasswordHasher get() = error("Not needed")
        override val log: Log = NullLog
        override val random: AuthRandom = AuthRandom.default
        override val sessions: SessionStore = storeOverride ?: if (sessions) store else SessionStore.Null
        override val sessionCache: SessionCache = SessionCache()
    }

    private val orgRefs = listOfNotNull(
        AuthOrgRef(id = OrgId("orgs/acme"), slug = "acme", name = "Acme"),
        if (twoOrgs) AuthOrgRef(id = OrgId("orgs/globex"), slug = "globex", name = "Globex") else null,
    )

    val realm = object : AuthRealm<MinimalTestUser> {
        override val id = RealmId("unit")
        override val deps: AuthSystem.Deps get() = this@Fixture.deps
        override val providers: List<AuthProvider> get() = listOf(steppingProvider)
        override val messaging: AuthRealm.Messaging<MinimalTestUser> = TestMessaging()
        override val tokenConfig = RealmTokenConfig(
            sessionMaxLifetime = maxLifetime,
            maxSessionsPerUser = maxSessions,
            sessionWriteTimeout = sessionWriteTimeout,
        )
        override val orgPolicy: OrgPolicy = if (withOrg) OrgPolicy.Required else OrgPolicy.None

        override suspend fun getMemberships(user: Stored<MinimalTestUser>): Set<OrgMembership> {
            onMemberships(user)
            return if (withOrg) orgRefs.map { OrgMembership(orgId = it.id) }.toSet() else emptySet()
        }

        override suspend fun getAccessibleOrgs(memberships: Set<OrgMembership>): List<AuthOrgRef> =
            orgRefs.filter { org -> memberships.any { it.orgId == org.id } }

        override suspend fun resolveSelectedOrg(orgId: OrgId, memberships: Set<OrgMembership>): SelectedOrg? =
            memberships.firstOrNull { it.orgId == orgId }?.let { SelectedOrg(orgId = orgId, membership = it) }

        override val users = object : AuthUserAdapter<MinimalTestUser> {
            override suspend fun loadById(id: UserId) = this@Fixture.users[id.value]
            override suspend fun loadByEmail(email: EmailAddress) = error("Not needed")
            override suspend fun createForSignup(params: AuthUserAdapter.CreateUserForSignupParams) = error("Not needed")
            override suspend fun activate(user: Stored<MinimalTestUser>, params: AuthUserAdapter.ActivateUserParams) =
                user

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

    /** Signs [user] in, at the [generation] read before the credential check (default: the current one). */
    suspend fun signIn(user: Stored<MinimalTestUser>, generation: Long? = null): AuthSignInResponse.Success =
        realm.issueSignIn(user, generation = generation ?: realm.authGenerationOf(UserId(user._id))).shouldBeInstanceOf()
}

/** The session store in memory, with the expiry the database applies. */
private class InMemorySessions(
    private val kronos: Kronos,
    private val generations: (RealmId, UserId) -> AuthRecord.AuthGeneration?,
) : SessionStore {
    val rows = mutableMapOf<String, Stored<AuthRecord.Session>>()
    var touches = 0
    var failGenerationRead = false
    var failList = false
    var failExtend = false
    var failRestamp = false
    var hangRevoke = false

    /** Runs once, right after the next generation read returned: lets a spec land a step and a sign-in in between. */
    var afterGenerationRead: (suspend () -> Unit)? = null
    var failBumpAfterWrite = false
    private var counter = 0

    private fun live(row: Stored<AuthRecord.Session>) = row.value.expiresAt > kronos.secondsNow()

    override suspend fun create(
        realm: RealmId, ownerId: UserId, userAgent: String?, ipAddress: String?, ttl: Duration, generation: Long,
    ): SessionStore.Created {
        val now = kronos.instantNow()
        val sessionId = AuthRandom.default.getTokenAsBase64(64)
        val key = "s${++counter}"
        val row = Stored(
            _id = "sessions/$key", _key = key, _rev = "",
            value = AuthRecord.Session(
                realm = realm, ownerId = ownerId, expiresAt = now.plus(ttl).toEpochSeconds(), createdAt = now,
                tokenHash = TokenHash.of(sessionId), userAgent = userAgent, ipAddress = ipAddress, lastSeenAt = now,
                generation = generation,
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
        if (failExtend) return false
        val row = rows[session._id] ?: return false
        rows[session._id] = row.modify { it.copy(expiresAt = expiresAt) }
        return true
    }

    override suspend fun listForUser(realm: RealmId, ownerId: UserId) =
        if (failList) error("the database is gone") else rows.values.filter { it.value.realm == realm && it.value.ownerId == ownerId && live(it) }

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

    override suspend fun revokeBelow(realm: RealmId, ownerId: UserId, generation: Long, except: String?) {
        if (hangRevoke) delay(60_000)
        val keep = except?.let { getById(realm, it)?._id }
        rows.values.removeIf {
            it.value.realm == realm && it.value.ownerId == ownerId && it._id != keep && it.value.generation < generation
        }
    }

    override suspend fun restamp(realm: RealmId, ownerId: UserId, sessionId: String, generation: Long): Boolean {
        if (failRestamp) error("the database is gone")
        val row = getById(realm, sessionId) ?: return false
        if (row.value.ownerId != ownerId || row.value.generation >= generation) return false
        rows[row._id] = row.modify { it.copy(generation = generation) }
        return true
    }

    override suspend fun generationOf(realm: RealmId, ownerId: UserId): AuthRecord.AuthGeneration? {
        if (failGenerationRead) error("the database is gone")
        val read = generations(realm, ownerId)
        afterGenerationRead?.also { afterGenerationRead = null }?.invoke()
        return read
    }

    override suspend fun bumpPermissionVersion(realm: RealmId?, ownerIds: Set<UserId>) {
        rows.replaceAll { _, row ->
            if (row.value.ownerId in ownerIds && (realm == null || row.value.realm == realm)) {
                row.modify { it.copy(permissionVersion = it.permissionVersion + 1) }
            } else {
                row
            }
        }
        // As a later chunk failing after an earlier one landed
        if (failBumpAfterWrite) error("a later chunk failed")
    }
}
