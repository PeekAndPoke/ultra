package io.peekandpoke.funktor

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.ranges.shouldBeIn
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.peekandpoke.funktor.auth.AuthError
import io.peekandpoke.funktor.auth.AuthRealm
import io.peekandpoke.funktor.auth.AuthSystem
import io.peekandpoke.funktor.auth.SESSION_ID_CLAIM
import io.peekandpoke.funktor.auth.SESSION_REALM_CLAIM
import io.peekandpoke.funktor.auth.SESSION_VERSION_CLAIM
import io.peekandpoke.funktor.auth.SessionClaims
import io.peekandpoke.funktor.auth.api.AuthApiFeature
import io.peekandpoke.funktor.auth.api.AuthApiFeature.RealmParam
import io.peekandpoke.funktor.auth.domain.AuthRecord
import io.peekandpoke.funktor.auth.domain.TokenHash
import io.peekandpoke.funktor.auth.model.AuthEndSessionRequest
import io.peekandpoke.funktor.auth.model.AuthRecoverAccountRequest
import io.peekandpoke.funktor.auth.model.AuthSelectOrgRequest
import io.peekandpoke.funktor.auth.model.AuthSessionModel
import io.peekandpoke.funktor.auth.model.AuthSetPasswordRequest
import io.peekandpoke.funktor.auth.model.AuthSignInRequest
import io.peekandpoke.funktor.auth.model.AuthSignInResponse
import io.peekandpoke.funktor.auth.model.AuthSignOutResponse
import io.peekandpoke.funktor.auth.model.RealmId
import io.peekandpoke.funktor.auth.model.bearerToken
import io.peekandpoke.funktor.auth.provider.EmailAndPasswordAuth
import io.peekandpoke.funktor.core.App
import io.peekandpoke.funktor.saas.domain.Organisation
import io.peekandpoke.funktor.saas.storage.OrgMembersStorage
import io.peekandpoke.funktor.saas.storage.OrgsStorage
import io.peekandpoke.funktor.testing.AppSpec
import io.peekandpoke.funktor.testing.AppUnderTest
import io.peekandpoke.ultra.datetime.Kronos
import io.peekandpoke.ultra.model.Message
import io.peekandpoke.ultra.security.jwt.JwtGenerator
import io.peekandpoke.ultra.security.jwt.JwtUserData
import io.peekandpoke.ultra.security.user.EmailAddress
import io.peekandpoke.ultra.security.user.OrgId
import io.peekandpoke.ultra.security.user.UserId
import io.peekandpoke.ultra.security.user.UserPermissions
import io.peekandpoke.ultra.vault.Stored
import io.peekandpoke.ultra.vault.value
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days

class SessionRevocationKarangoE2eSpec : SessionRevocationE2eSpec(sessionKarangoApp) {
    override val users: HardeningUsers by service(HardeningKaUsersRepo::class)
}

class SessionRevocationMonkoE2eSpec : SessionRevocationE2eSpec(sessionMonkoApp) {
    override val users: HardeningUsers by service(HardeningMoUsersRepo::class)
}

/**
 * Revocable sessions (ULTRA-00136) through the real API, on both backends: auth records, users and memberships
 * on Karango in one app, on Monko in the other.
 */
abstract class SessionRevocationE2eSpec(app: App.Definition<FunktorAllTestConfig>) :
    AppSpec<FunktorAllTestConfig>(app) {

    abstract val users: HardeningUsers

    private val api by service(AuthApiFeature::class)
    private val authSystem by service(AuthSystem::class)
    private val jwt by service(JwtGenerator::class)
    private val orgs by service(OrgsStorage::class)
    private val members by service(OrgMembersStorage::class)
    private val kronos get() = kontainer.get(Kronos::class) as Kronos.Mutable

    private val records get() = authSystem.deps.storage.authRecords
    private val provider = EmailAndPasswordAuth.ID
    private val password = "Sessions1234!"

    private var counter = 0

    private fun app() = testApp(host = "api.funktor.local")

    /** An active user with a password in [realms]. */
    private suspend fun newUser(
        tag: String,
        realms: List<RealmId> = listOf(SessionE2eRealm.PLAIN),
    ): Stored<TestUser> {
        val email = "$tag-${System.currentTimeMillis()}-${++counter}@sessions.test"
        val user = users.create(TestUser(name = tag, email = EmailAddress.of(email)))

        realms.forEach { realm ->
            records.create(
                AuthRecord.Password(
                    realm = realm, ownerId = UserId(user._id), token = authSystem.deps.passwordHasher.hashAsString(password),
                )
            )
        }

        return user
    }

    private suspend fun newOrg(tag: String): Stored<Organisation> =
        orgs.create(Organisation(slug = "$tag-${System.currentTimeMillis()}-${++counter}", name = tag))

    /** Signs [user] in to [realm]; with several orgs, picks [org] through select-org. */
    private suspend fun signIn(
        user: Stored<TestUser>,
        realm: RealmId = SessionE2eRealm.PLAIN,
        org: Stored<Organisation>? = null,
    ): String {
        var token: String? = null
        var selection: String? = null

        with(app()) {
            anonymous {
                api.authLogin.signIn(
                    RealmParam(realm),
                    body = AuthSignInRequest.EmailAndPassword(
                        provider = provider, email = user.value.email.value, password = password,
                    ),
                ) {
                    status shouldBe HttpStatusCode.OK
                    when (val answer = apiResponseData<AuthSignInResponse>()) {
                        is AuthSignInResponse.Success -> token = answer.bearerToken
                        is AuthSignInResponse.OrgSelectionRequired -> selection = answer.selectionToken
                        null -> error("no sign-in answer")
                    }
                }

                selection?.let { selectionToken ->
                    api.authLogin.selectOrg(
                        RealmParam(realm),
                        body = AuthSelectOrgRequest(selectionToken = selectionToken, orgId = OrgId(org.shouldNotBeNull()._id)),
                    ) {
                        status shouldBe HttpStatusCode.OK
                        token = apiResponseData<AuthSignInResponse>().shouldBeInstanceOf<AuthSignInResponse.Success>()
                            .bearerToken
                    }
                }
            }
        }

        return token.shouldNotBeNull()
    }

    private fun claimsOf(token: String): SessionClaims = SessionClaims.of(jwt.verify(token)).shouldNotBeNull()

    /** The row of [token]'s session as stored, expired or not; null when it is gone. */
    private suspend fun rowOf(token: String): AuthRecord.Session? {
        val claims = claimsOf(token)
        return records.adapter.findByTokenHash(claims.realm, AuthRecord.Session.identifier, TokenHash.of(claims.sessionId))
            ?.value as AuthRecord.Session?
    }

    /** Calls the protected `my-api-access` with [token] and hands back the response. */
    private suspend fun protectedCall(token: String, check: suspend HttpResponse.() -> Unit) {
        with(app()) {
            authenticate(token) {
                request(route = api.authUser.getMyApiAccess) { check() }
            }
        }
    }

    private suspend fun expectLive(token: String) = protectedCall(token) {
        status shouldBe HttpStatusCode.OK
    }

    /** A protected route refuses [token] with 401 and names [code] in the envelope and in WWW-Authenticate. */
    private suspend fun expectRefused(token: String, code: String) = protectedCall(token) {
        status shouldBe HttpStatusCode.Unauthorized
        app().run { apiResponse<Any?>() }.messages.shouldNotBeNull().first().apply {
            type shouldBe Message.Type.error
            text shouldBe code
        }
        headers[HttpHeaders.WWWAuthenticate].shouldNotBeNull().apply {
            this shouldContain "error=\"invalid_token\""
            this shouldContain code
        }
    }

    /** Refreshes [token] in [realm]; the new token, or null with [expectStatus] when it is refused. */
    private suspend fun refresh(
        token: String,
        realm: RealmId = claimsOf(token).realm,
        expectStatus: HttpStatusCode = HttpStatusCode.OK,
    ): AuthSignInResponse.Success? {
        var result: AuthSignInResponse.Success? = null

        with(app()) {
            authenticate(token) {
                api.authUser.refreshToken(RealmParam(realm)) {
                    status shouldBe expectStatus
                    if (expectStatus == HttpStatusCode.OK) {
                        result = apiResponseData<AuthSignInResponse>().shouldBeInstanceOf<AuthSignInResponse.Success>()
                    }
                }
            }
        }

        return result
    }

    private suspend fun whoAmI(token: String): String {
        var who: String? = null

        with(app()) {
            authenticate(token) {
                request(HttpMethod.Get, "/e2e/session-probe/who-am-i") {
                    status shouldBe HttpStatusCode.OK
                    who = apiResponseData<String>()
                }
            }
        }

        return who.shouldNotBeNull()
    }

    private suspend fun listSessions(token: String): List<AuthSessionModel> {
        var list: List<AuthSessionModel>? = null

        with(app()) {
            authenticate(token) {
                api.authUser.listSessions(RealmParam(claimsOf(token).realm)) {
                    status shouldBe HttpStatusCode.OK
                    bodyAsText() shouldNotContain claimsOf(token).sessionId
                    bodyAsText() shouldNotContain TokenHash.of(claimsOf(token).sessionId).value
                    list = apiResponseData<List<AuthSessionModel>>()
                }
            }
        }

        return list.shouldNotBeNull()
    }

    init {
        afterEach {
            SessionGate.maxLifetime = null
            SessionGate.maxSessions = 50
            SessionGate.onMemberships = {}
        }

        "Sign-in issues a session: the token carries its id, version and realm; the row only the hash" {
            val user = newUser("claims")
            val token = signIn(user)

            val payload = jwt.verify(token)
            payload.getClaim(SESSION_ID_CLAIM).asString().shouldNotBeNull()
            payload.getClaim(SESSION_REALM_CLAIM).asString() shouldBe SessionE2eRealm.PLAIN.value
            payload.claims[SESSION_VERSION_CLAIM].toString() shouldBe "0"

            rowOf(token).shouldNotBeNull().apply {
                ownerId shouldBe UserId(user._id)
                this.token.shouldBeNull()
                tokenHash shouldBe TokenHash.of(claimsOf(token).sessionId)
            }

            expectLive(token)
        }

        "A revoked session is refused on the next request, before the JWT expires" {
            val token = signIn(newUser("revoke"))
            expectLive(token)

            // Straight in the database, as another instance or an admin tool would
            val claims = claimsOf(token)
            val row = records.adapter
                .findByTokenHash(claims.realm, AuthRecord.Session.identifier, TokenHash.of(claims.sessionId))
                .shouldNotBeNull()
            records.removeById(row._id)

            withClue("The JWT itself is still valid") {
                jwt.tryVerify(token).shouldNotBeNull()
            }

            expectRefused(token, "session_ended")
        }

        "A public route reached with a refused token does not act as the user" {
            val user = newUser("public")
            val token = signIn(user)

            whoAmI(token) shouldBe user._id

            authSystem.signOut(SessionE2eRealm.PLAIN, UserId(user._id), claimsOf(token).sessionId)

            whoAmI(token) shouldBe "anonymous"
        }

        "A token without a session id is refused with session_ended" {
            val user = newUser("no-sid")
            val bare = jwt.createJwt(
                user = JwtUserData(id = UserId(user._id), desc = "x", type = TestUser.USER_TYPE, email = user.value.email),
                permissions = UserPermissions(isSuperUser = true),
            )

            expectRefused(bare, "session_ended")
            whoAmI(bare) shouldBe "anonymous"
        }

        "A session id of another user, or of an unknown realm, is refused" {
            val alice = newUser("alice")
            val bob = newUser("bob")
            val aliceToken = signIn(alice)

            val forgedForBob = jwt.addClaims(
                jwt.createJwt(
                    user = JwtUserData(id = UserId(bob._id), desc = "x", type = TestUser.USER_TYPE, email = bob.value.email),
                ),
                claimsOf(aliceToken).toClaims(),
            )
            expectRefused(forgedForBob, "session_ended")

            val otherRealm = jwt.addClaims(
                jwt.createJwt(
                    user = JwtUserData(id = UserId(alice._id), desc = "x", type = TestUser.USER_TYPE, email = alice.value.email),
                ),
                claimsOf(aliceToken).copy(realm = RealmId("no-such-realm")).toClaims(),
            )
            expectRefused(otherRealm, "session_ended")
        }

        "Sign out ends the current session only" {
            val user = newUser("sign-out")
            val a = signIn(user)
            val b = signIn(user)

            with(app()) {
                authenticate(a) {
                    api.authUser.signOut(RealmParam(SessionE2eRealm.PLAIN)) {
                        status shouldBe HttpStatusCode.OK
                        apiResponseData<AuthSignOutResponse>()?.success shouldBe true
                    }
                }
            }

            expectRefused(a, "session_ended")
            expectLive(b)
        }

        "Sign out everywhere else keeps the current session" {
            val user = newUser("others")
            val current = signIn(user)
            val other1 = signIn(user)
            val other2 = signIn(user)

            with(app()) {
                authenticate(current) {
                    api.authUser.signOutOthers(RealmParam(SessionE2eRealm.PLAIN)) {
                        status shouldBe HttpStatusCode.OK
                    }
                }
            }

            expectLive(current)
            expectRefused(other1, "session_ended")
            expectRefused(other2, "session_ended")
        }

        "List shows the user's own sessions, the current one marked, never an id or hash" {
            val user = newUser("list")
            val a = signIn(user)
            signIn(user)
            signIn(newUser("someone-else"))

            val list = listSessions(a)

            list shouldHaveSize 2
            list.filter { it.current }.map { it.id } shouldBe listOf(
                records.adapter.findByTokenHash(
                    SessionE2eRealm.PLAIN, AuthRecord.Session.identifier, TokenHash.of(claimsOf(a).sessionId),
                ).shouldNotBeNull()._key
            )
        }

        "End one own session by its id; another user's session id ends nothing" {
            val user = newUser("end-one")
            val a = signIn(user)
            val b = signIn(user)
            val stranger = signIn(newUser("stranger"))

            val bId = listSessions(a).single { !it.current }.id
            val strangerId = listSessions(stranger).single().id

            with(app()) {
                authenticate(a) {
                    api.authUser.endSession(RealmParam(SessionE2eRealm.PLAIN), body = AuthEndSessionRequest(id = strangerId)) {
                        status shouldBe HttpStatusCode.OK
                        apiResponseData<AuthSignOutResponse>()?.success shouldBe false
                    }
                }
            }
            expectLive(stranger)

            with(app()) {
                authenticate(a) {
                    api.authUser.endSession(RealmParam(SessionE2eRealm.PLAIN), body = AuthEndSessionRequest(id = bId)) {
                        status shouldBe HttpStatusCode.OK
                        apiResponseData<AuthSignOutResponse>()?.success shouldBe true
                    }
                }
            }
            expectRefused(b, "session_ended")
            expectLive(a)
        }

        "The self-service endpoints act only in the token's own realm" {
            val user = newUser("realms", listOf(SessionE2eRealm.PLAIN, SessionE2eRealm.ORGS))
            val acme = newOrg("realms-acme")
            members.add(acme, UserId(user._id))

            val plain = signIn(user, SessionE2eRealm.PLAIN)
            val orgs = signIn(user, SessionE2eRealm.ORGS)
            val orgsRowId = listSessions(orgs).single().id

            with(app()) {
                authenticate(plain) {
                    api.authUser.listSessions(RealmParam(SessionE2eRealm.ORGS)) {
                        status shouldBe HttpStatusCode.Forbidden
                    }
                    api.authUser.endSession(RealmParam(SessionE2eRealm.ORGS), body = AuthEndSessionRequest(id = orgsRowId)) {
                        status shouldBe HttpStatusCode.Forbidden
                    }
                    api.authUser.signOutOthers(RealmParam(SessionE2eRealm.ORGS)) {
                        status shouldBe HttpStatusCode.Forbidden
                    }
                }
            }

            expectLive(orgs)
            expectLive(plain)
        }

        "A password change ends the user's other sessions and keeps the one that changed it" {
            val user = newUser("pw-change")
            val changer = signIn(user)
            val other = signIn(user)

            with(app()) {
                authenticate(changer) {
                    api.authUser.setPassword(
                        RealmParam(SessionE2eRealm.PLAIN),
                        body = AuthSetPasswordRequest(
                            provider = provider, userId = UserId(user._id), currentPassword = password,
                            newPassword = "$password-new",
                        ),
                    ) {
                        status shouldBe HttpStatusCode.OK
                    }
                }
            }

            expectLive(changer)
            expectRefused(other, "session_ended")
        }

        "A password reset ends every session of the user" {
            val user = newUser("pw-reset")
            val a = signIn(user)
            val b = signIn(user)
            val raw = "a-reset-token-of-the-e2e-${System.nanoTime()}"

            records.create(
                AuthRecord.PasswordRecoveryToken(
                    realm = SessionE2eRealm.PLAIN, ownerId = UserId(user._id),
                    expiresAt = kronos.instantNow().plus(1.days).toEpochSeconds(), tokenHash = TokenHash.of(raw),
                )
            )

            with(app()) {
                anonymous {
                    api.authLogin.recoverAccountSetPasswordWithToken(
                        RealmParam(SessionE2eRealm.PLAIN),
                        body = AuthRecoverAccountRequest.SetPasswordWithToken(
                            provider = provider, token = raw, password = "$password-reset",
                        ),
                    ) {
                        status shouldBe HttpStatusCode.OK
                    }
                }
            }

            expectRefused(a, "session_ended")
            expectRefused(b, "session_ended")
        }

        "Refresh needs a live session: a revoked one cannot be laundered into a new token" {
            val user = newUser("launder")
            val token = signIn(user)
            val claims = claimsOf(token)

            authSystem.signOut(SessionE2eRealm.PLAIN, UserId(user._id), claims.sessionId)

            withClue("Through the API: refused before the handler") {
                refresh(token, expectStatus = HttpStatusCode.Unauthorized)
            }

            withClue("Through the realm itself") {
                runCatching {
                    authSystem.refreshToken(
                        SessionE2eRealm.PLAIN, UserId(user._id), TestUser.USER_TYPE, null, claims.sessionId,
                    )
                }.exceptionOrNull().shouldBeInstanceOf<AuthError>()

                runCatching {
                    authSystem.refreshToken(SessionE2eRealm.PLAIN, UserId(user._id), TestUser.USER_TYPE, null, null)
                }.exceptionOrNull().shouldBeInstanceOf<AuthError>()
            }
        }

        "Refresh in another realm than the session's is refused" {
            val user = newUser("cross-realm", listOf(SessionE2eRealm.PLAIN, SessionE2eRealm.ORGS))
            val token = signIn(user)

            refresh(token, realm = SessionE2eRealm.ORGS, expectStatus = HttpStatusCode.Forbidden)
        }

        "Refresh slides the session: each one extends the row to now plus the lifetime" {
            val user = newUser("sliding")
            var token = signIn(user)

            repeat(3) {
                kronos.mutate { advanceBy(20.days) }

                // The clock keeps running: the extension lies between before and after the refresh
                val before = kronos.instantNow().plus(30.days).toEpochSeconds()
                token = refresh(token).shouldNotBeNull().bearerToken
                val after = kronos.instantNow().plus(30.days).toEpochSeconds()

                rowOf(token).shouldNotBeNull().expiresAt shouldBeIn before..after
            }

            expectLive(token)

            withClue("31 days without a refresh: the session has ended") {
                kronos.mutate { advanceBy(31.days) }
                expectRefused(token, "session_ended")
                refresh(token, expectStatus = HttpStatusCode.Unauthorized)
            }
        }

        "The cap ends a session however often it is refreshed" {
            SessionGate.maxLifetime = 40.days

            val user = newUser("cap")
            val before = kronos.instantNow().plus(30.days).toEpochSeconds()
            var token = signIn(user)
            val after = kronos.instantNow().plus(30.days).toEpochSeconds()
            val signedInAt = rowOf(token).shouldNotBeNull().createdAt

            rowOf(token).shouldNotBeNull().expiresAt shouldBeIn before..after

            kronos.mutate { advanceBy(20.days) }
            token = refresh(token).shouldNotBeNull().bearerToken

            withClue("Capped at sign-in plus 40 days, not now plus 30") {
                rowOf(token).shouldNotBeNull().expiresAt shouldBe signedInAt.plus(40.days).toEpochSeconds()
            }

            kronos.mutate { advanceBy(Duration.parse("19d23h")) }
            token = refresh(token).shouldNotBeNull().bearerToken

            kronos.mutate { advanceBy(Duration.parse("2h")) }
            expectRefused(token, "session_ended")
            refresh(token, expectStatus = HttpStatusCode.Unauthorized)
        }

        "A membership change makes the member's tokens stale; the refresh carries the new memberships" {
            val user = newUser("member", listOf(SessionE2eRealm.ORGS))
            val acme = newOrg("acme")
            val globex = newOrg("globex")
            members.add(acme, UserId(user._id), roles = setOf("viewer"))
            members.add(globex, UserId(user._id))

            // Two orgs: the sign-in asks which, and select-org issues the session
            val token = signIn(user, SessionE2eRealm.ORGS, org = acme)

            expectLive(token)
            jwt.extractPermissions(jwt.verify(token)).accessibleOrgs shouldBe setOf(OrgId(acme._id), OrgId(globex._id))

            // Role change in the selected org
            val membership = members.findByOrgAndUser(acme.asRef, UserId(user._id)).shouldNotBeNull()
            members.save(membership.modify { it.copy(roles = setOf("admin")) })

            expectRefused(token, "session_stale")

            withClue("Every protected route says stale, the public one sees nobody") {
                whoAmI(token) shouldBe "anonymous"
            }

            val refreshed = refresh(token).shouldNotBeNull()
            refreshed.permissions.roles shouldBe setOf("admin")
            expectLive(refreshed.bearerToken)

            // Removed from the other org: the refreshed token no longer lists it
            members.remove(members.findByOrgAndUser(globex.asRef, UserId(user._id)).shouldNotBeNull())

            expectRefused(refreshed.bearerToken, "session_stale")
            val second = refresh(refreshed.bearerToken).shouldNotBeNull()
            second.permissions.accessibleOrgs shouldContainExactly setOf(OrgId(acme._id))

            // Removed from the selected org: refresh refuses the org access that is gone
            members.remove(members.findByOrgAndUser(acme.asRef, UserId(user._id)).shouldNotBeNull())

            expectRefused(second.bearerToken, "session_stale")
            refresh(second.bearerToken, expectStatus = HttpStatusCode.Forbidden)
        }

        "A change of the org (its plan, its status) makes every member's tokens stale" {
            val user = newUser("org-change", listOf(SessionE2eRealm.ORGS))
            val other = newUser("org-change-other", listOf(SessionE2eRealm.ORGS))
            val acme = newOrg("org-change")
            members.add(acme, UserId(user._id))
            members.add(acme, UserId(other._id))

            val token = signIn(user, SessionE2eRealm.ORGS)
            val otherToken = signIn(other, SessionE2eRealm.ORGS)
            val outsider = signIn(newUser("outsider"))

            orgs.save(acme.modify { it.copy(plan = it.plan.copy(featurePermissions = it.plan.featurePermissions + "reports")) })

            expectRefused(token, "session_stale")
            expectRefused(otherToken, "session_stale")
            expectLive(outsider)
            refresh(token).shouldNotBeNull().bearerToken.let { expectLive(it) }
        }

        "Renaming an org changes nothing a token carries: no member's token goes stale" {
            val user = newUser("org-rename", listOf(SessionE2eRealm.ORGS))
            val acme = newOrg("org-rename")
            members.add(acme, UserId(user._id))

            val token = signIn(user, SessionE2eRealm.ORGS)

            orgs.save(acme.modify { it.copy(name = "Acme Renamed") })

            expectLive(token)
        }

        "A password reset between the sign-in's check and the org selection refuses the selection" {
            val user = newUser("select-race", listOf(SessionE2eRealm.ORGS))
            val acme = newOrg("select-race-a")
            val globex = newOrg("select-race-b")
            members.add(acme, UserId(user._id))
            members.add(globex, UserId(user._id))

            // After the sign-in read the user's generation, before the selection token is written: a reset elsewhere
            var fired = false
            SessionGate.onMemberships = { userId ->
                if (!fired && userId == UserId(user._id)) {
                    fired = true
                    val realm = authSystem.getRealm(SessionE2eRealm.ORGS)
                    val generation = realm.bumpAuthGeneration(userId, password = null)
                    realm.endSessionsOf(userId, keep = null, generation = generation)
                }
            }

            var selection: String? = null
            with(app()) {
                anonymous {
                    api.authLogin.signIn(
                        RealmParam(SessionE2eRealm.ORGS),
                        body = AuthSignInRequest.EmailAndPassword(
                            provider = provider, email = user.value.email.value, password = password,
                        ),
                    ) {
                        status shouldBe HttpStatusCode.OK
                        selection = apiResponseData<AuthSignInResponse>()
                            .shouldBeInstanceOf<AuthSignInResponse.OrgSelectionRequired>().selectionToken
                    }

                    api.authLogin.selectOrg(
                        RealmParam(SessionE2eRealm.ORGS),
                        body = AuthSelectOrgRequest(selectionToken = selection.shouldNotBeNull(), orgId = OrgId(acme._id)),
                    ) {
                        status shouldBe HttpStatusCode.Forbidden
                    }
                }
            }
        }

        "Beyond the cap a sign-in ends the user's least recently used session" {
            SessionGate.maxSessions = 2

            val user = newUser("cap-count")
            val first = signIn(user)
            val second = signIn(user)

            // The first one is used later than the second: lastSeenAt is written past the touch interval
            kronos.mutate { advanceBy(Duration.parse("2m")) }
            expectLive(first)

            val third = signIn(user)

            expectLive(first)
            expectRefused(second, "session_ended")
            expectLive(third)
            listSessions(third) shouldHaveSize 2
        }

        "permissionsChanged makes the user's tokens stale in that realm" {
            val user = newUser("app-change")
            val token = signIn(user)

            authSystem.permissionsChanged(SessionE2eRealm.PLAIN, UserId(user._id))

            expectRefused(token, "session_stale")
            refresh(token).shouldNotBeNull().bearerToken.let { expectLive(it) }
        }

        "A stale token may still sign out" {
            val user = newUser("stale-out")
            val token = signIn(user)

            authSystem.permissionsChanged(null, UserId(user._id))

            with(app()) {
                authenticate(token) {
                    api.authUser.signOut(RealmParam(SessionE2eRealm.PLAIN)) {
                        status shouldBe HttpStatusCode.OK
                    }
                }
            }

            rowOf(token).shouldBeNull()
        }

        "Retiring an account ends its sessions" {
            val email = "retire-${System.currentTimeMillis()}-${++counter}@sessions.test"
            val user = users.create(TestUser(name = "retire", email = EmailAddress.of(email)))
            records.create(AuthRecord.PendingActivation(realm = SessionE2eRealm.PLAIN, ownerId = UserId(user._id)))
            val created = authSystem.deps.sessions.create(
                SessionE2eRealm.PLAIN, UserId(user._id), null, null, 1.days, generation = 0,
            )

            authSystem.getRealm(SessionE2eRealm.PLAIN).retirePendingAccount(UserId(user._id)) shouldBe true

            authSystem.deps.sessions.getById(SessionE2eRealm.PLAIN, created.sessionId).shouldBeNull()
            withClue("The user's generation stepped and stays, so nothing whose credential was checked before can follow") {
                authSystem.deps.sessions.generationOfFresh(SessionE2eRealm.PLAIN, UserId(user._id))
                    .shouldNotBeNull().generation shouldBe 1L
            }
            withClue("A sign-in whose credential check read the generation before the retirement creates no session") {
                shouldThrow<AuthError> {
                    @Suppress("UNCHECKED_CAST")
                    (authSystem.getRealm(SessionE2eRealm.PLAIN) as AuthRealm<TestUser>).issueSignIn(user, generation = 0L)
                }
                authSystem.deps.sessions.listForUser(SessionE2eRealm.PLAIN, UserId(user._id)) shouldHaveSize 0
            }
        }
    }
}
