package io.peekandpoke.funktor

import io.peekandpoke.funktor.auth.AccountRetirement
import io.peekandpoke.funktor.auth.AuthRealm
import io.peekandpoke.funktor.auth.AuthSystem
import io.peekandpoke.funktor.auth.AuthUserAdapter
import io.peekandpoke.funktor.auth.FunktorAuthBuilder
import io.peekandpoke.funktor.auth.OrgPolicy
import io.peekandpoke.funktor.auth.RealmTokenConfig
import io.peekandpoke.funktor.auth.domain.AuthRecord
import io.peekandpoke.funktor.auth.emails.AuthMailQueue
import io.peekandpoke.funktor.auth.model.AuthOrgRef
import io.peekandpoke.funktor.auth.model.AuthProviderModel.Capability
import io.peekandpoke.funktor.auth.model.RealmId
import io.peekandpoke.funktor.auth.provider.EmailAndPasswordAuth
import io.peekandpoke.funktor.core.AppKontainers
import io.peekandpoke.funktor.core.funktorApp
import io.peekandpoke.funktor.core.user
import io.peekandpoke.funktor.rest.ApiFeature
import io.peekandpoke.funktor.rest.ApiRoutes
import io.peekandpoke.funktor.saas.FunktorSaasBuilder
import io.peekandpoke.funktor.saas.sessionMembershipsOf
import io.peekandpoke.funktor.saas.storage.OrgMembersStorage
import io.peekandpoke.funktor.saas.storage.OrgsStorage
import io.peekandpoke.karango.config.ArangoDbConfig
import io.peekandpoke.karango.karango
import io.peekandpoke.monko.MongoDbConfig
import io.peekandpoke.monko.monko
import io.peekandpoke.ultra.datetime.Kronos
import io.peekandpoke.ultra.datetime.jvm
import io.peekandpoke.ultra.kontainer.KontainerBuilder
import io.peekandpoke.ultra.kontainer.kontainer
import io.peekandpoke.ultra.remote.ApiResponse
import io.peekandpoke.ultra.security.jwt.JwtUserData
import io.peekandpoke.ultra.security.user.EmailAddress
import io.peekandpoke.ultra.security.user.OrgId
import io.peekandpoke.ultra.security.user.OrgMembership
import io.peekandpoke.ultra.security.user.SelectedOrg
import io.peekandpoke.ultra.security.user.UserId
import io.peekandpoke.ultra.security.user.UserPermissions
import io.peekandpoke.ultra.vault.Stored
import io.peekandpoke.ultra.vault.value
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

//  Test hooks  /////////////////////////////////////////////////////////////////////////////////////////////////

/** The session cap of both e2e realms; null (the default): no cap. */
object SessionGate {
    @Volatile
    var maxLifetime: Duration? = null

    @Volatile
    var maxSessions: Int? = 50

    /** Runs whenever the org realm reads a user's memberships. */
    @Volatile
    var onMemberships: suspend (UserId) -> Unit = {}

    /** Runs when the realm writes an activated user's display name: after the provider's activation, before the sign-in. */
    @Volatile
    var onActivated: suspend (UserId) -> Unit = {}
}

/**
 * A pause inside a request: [reached] completes when the request gets there, which then waits for [release]. With
 * [fail], the paused write then fails, as a database error would.
 */
class PasswordGate(private val fail: Boolean = false) {
    val reached = CompletableDeferred<Unit>()
    val release = CompletableDeferred<Unit>()

    suspend fun pass() {
        reached.complete(Unit)
        release.await()
        if (fail) error("the database is gone")
    }

    companion object {
        /** Armed: the next read of a user's current password record pauses AFTER it returned (one-shot). */
        @Volatile
        var afterPasswordRead: PasswordGate? = null

        /** Reads of the current password record that pass [afterPasswordRead] before it pauses one. */
        @Volatile
        var passwordReadsToSkip: Int = 0

        /** Armed: the next password record written pauses AFTER the insert returned (one-shot). */
        @Volatile
        var afterPasswordWrite: PasswordGate? = null

        /** Armed: the next generation step pauses BEFORE its conditional write, its expected generation read (one-shot). */
        @Volatile
        var beforeGenerationStep: PasswordGate? = null

        /** Armed: the next generation step that WON pauses after its write (one-shot). */
        @Volatile
        var afterGenerationStep: PasswordGate? = null

        fun reset() {
            afterPasswordRead = null
            passwordReadsToSkip = 0
            afterPasswordWrite = null
            beforeGenerationStep = null
            afterGenerationStep = null
        }
    }

    /** The provider's services with the armed gates in them. */
    class Services(private val inner: EmailAndPasswordAuth.Services) : EmailAndPasswordAuth.Services by inner {
        override suspend fun findLatestPasswordRecord(realm: RealmId, owner: UserId): Stored<AuthRecord.Password>? {
            val found = inner.findLatestPasswordRecord(realm, owner)
            synchronized(Companion) {
                when {
                    afterPasswordRead == null -> null
                    passwordReadsToSkip > 0 -> null.also { passwordReadsToSkip-- }
                    else -> afterPasswordRead.also { afterPasswordRead = null }
                }
            }?.pass()
            return found
        }

        override suspend fun <T : AuthRecord> createAuthRecord(record: () -> T): Stored<T> {
            val value = record()
            val stored = inner.createAuthRecord { value }
            if (value is AuthRecord.Password) {
                synchronized(Companion) { afterPasswordWrite.also { afterPasswordWrite = null } }?.pass()
            }
            return stored
        }
    }
}

//  The realms  /////////////////////////////////////////////////////////////////////////////////////////////////

/**
 * Two realms on one user store: [SessionE2eRealm.PLAIN] without organisations, [SessionE2eRealm.ORGS] with the saas
 * memberships. The session cache is off (TTL 0), so every request reads the row: a revocation written straight
 * into the database is seen by the next request, as on another instance after the cache window.
 */
open class SessionE2eRealm(
    override val id: RealmId,
    deps: Lazy<AuthSystem.Deps>,
    users: Lazy<HardeningUsers>,
    emailAndPassword: Lazy<EmailAndPasswordAuth.Factory>,
    private val orgs: Lazy<OrgsStorage>,
    private val members: Lazy<OrgMembersStorage>,
    private val mailQueue: Lazy<AuthMailQueue>,
) : AuthRealm<TestUser> {
    companion object {
        val PLAIN = RealmId("sessions-e2e")
        val ORGS = RealmId("sessions-e2e-orgs")
    }

    override val deps: AuthSystem.Deps by deps
    private val store: HardeningUsers by users
    private val emailAndPassword: EmailAndPasswordAuth.Factory by emailAndPassword

    override val tokenConfig: RealmTokenConfig
        get() = RealmTokenConfig(
            sessionCacheTtl = Duration.ZERO,
            sessionMaxLifetime = SessionGate.maxLifetime,
            maxSessionsPerUser = SessionGate.maxSessions,
        )

    override val orgPolicy: OrgPolicy get() = if (id == ORGS) OrgPolicy.Required else OrgPolicy.None

    override suspend fun advanceAuthGeneration(userId: UserId, expected: Long, password: String?, keep: String?): Boolean {
        synchronized(PasswordGate) {
            PasswordGate.beforeGenerationStep.also { PasswordGate.beforeGenerationStep = null }
        }?.pass()

        val won = super.advanceAuthGeneration(userId, expected, password, keep)

        if (won) {
            synchronized(PasswordGate) {
                PasswordGate.afterGenerationStep.also { PasswordGate.afterGenerationStep = null }
            }?.pass()
        }

        return won
    }

    override suspend fun getMemberships(user: Stored<TestUser>): Set<OrgMembership> {
        SessionGate.onMemberships(UserId(user._id))

        return if (id == ORGS) members.value.sessionMembershipsOf(UserId(user._id)) else emptySet()
    }

    override suspend fun getAccessibleOrgs(memberships: Set<OrgMembership>): List<AuthOrgRef> =
        memberships.mapNotNull { m ->
            orgs.value.findById(m.orgId.value)?.let { AuthOrgRef(id = m.orgId, slug = it.value.slug, name = it.value.name) }
        }

    override suspend fun resolveSelectedOrg(orgId: OrgId, memberships: Set<OrgMembership>): SelectedOrg? =
        memberships.firstOrNull { it.orgId == orgId }?.let { SelectedOrg(orgId = orgId, membership = it) }

    override val messaging: AuthRealm.Messaging<TestUser> = AuthRealm.DefaultMessaging(
        senderEmail = "test@example.com",
        senderName = "Test",
        applicationName = "Sessions",
        realm = this,
    )

    override val providers by lazy {
        listOf(
            emailAndPassword(
                frontendUrls = EmailAndPasswordAuth.FrontendUrls(baseUrl = "https://example.com/auth"),
                capabilities = setOf(Capability.SignIn, Capability.SignUp),
                services = lazy { PasswordGate.Services(EmailAndPasswordAuth.Services(this.deps, mailQueue.value)) },
            ),
        )
    }

    override val users = object : AuthUserAdapter<TestUser> {
        override suspend fun loadById(id: UserId) = store.byId(id.value)

        override suspend fun loadByEmail(email: EmailAddress) = store.byEmail(email)

        override suspend fun createForSignup(params: AuthUserAdapter.CreateUserForSignupParams) =
            store.create(TestUser(name = params.displayName, email = params.email))

        override suspend fun activate(user: Stored<TestUser>, params: AuthUserAdapter.ActivateUserParams): Stored<TestUser> {
            SessionGate.onActivated(UserId(user._id))

            return store.update(user.modify { it.copy(name = params.displayName) })
        }

        override suspend fun retire(user: Stored<TestUser>, retirement: AccountRetirement): Stored<TestUser> =
            store.update(user.modify { it.copy(email = retirement.rename(it.email), name = "retired") })

        override suspend fun serialize(user: Stored<TestUser>): JsonObject =
            Json.encodeToJsonElement(TestUser.serializer(), user.resolve()).jsonObject
    }

    override suspend fun generateJwt(user: Stored<TestUser>, selectedOrg: SelectedOrg?): String {
        val value = user.resolve()

        return deps.jwtGenerator.createJwt(
            user = JwtUserData(id = UserId(user._id), desc = value.name, type = TestUser.USER_TYPE, email = value.email),
            permissions = UserPermissions(
                org = selectedOrg?.orgId,
                accessibleOrgs = getMemberships(user).map { it.orgId }.toSet(),
                roles = selectedOrg?.membership?.roles.orEmpty(),
            ),
        ) {
            // The SYSTEM clock: the JWT verifier does not know about the specs' advanced clock.
            withExpiresAt(Kronos.systemUtc.instantNow().plus(1.hours).jvm)
        }
    }
}

class SessionE2ePlainRealm(
    deps: Lazy<AuthSystem.Deps>,
    users: Lazy<HardeningUsers>,
    emailAndPassword: Lazy<EmailAndPasswordAuth.Factory>,
    orgs: Lazy<OrgsStorage>,
    members: Lazy<OrgMembersStorage>,
    mailQueue: Lazy<AuthMailQueue>,
) : SessionE2eRealm(SessionE2eRealm.PLAIN, deps, users, emailAndPassword, orgs, members, mailQueue)

class SessionE2eOrgsRealm(
    deps: Lazy<AuthSystem.Deps>,
    users: Lazy<HardeningUsers>,
    emailAndPassword: Lazy<EmailAndPasswordAuth.Factory>,
    orgs: Lazy<OrgsStorage>,
    members: Lazy<OrgMembersStorage>,
    mailQueue: Lazy<AuthMailQueue>,
) : SessionE2eRealm(SessionE2eRealm.ORGS, deps, users, emailAndPassword, orgs, members, mailQueue)

//  A public route that says who the caller is  ////////////////////////////////////////////////////////////////

class SessionProbeApi : ApiRoutes("session-probe", authFloor = { public() }) {
    /** The caller's user id, or "anonymous". */
    val whoAmI = route {
        get<ApiResponse<String>>("/e2e/session-probe/who-am-i").handle {
            ApiResponse.ok(if (user.isAnonymous()) "anonymous" else user.record.userId.value)
        }
    }
}

class SessionProbeFeature : ApiFeature {
    private val api = SessionProbeApi()
    override val name = "session-probe"
    override val description = "Session e2e: who is the caller"
    override fun getRouteGroups() = listOf(api)
}

//  One app per backend  //////////////////////////////////////////////////////////////////////////////////////

private fun createSessionBlueprint(
    config: FunktorAllTestConfig,
    authBackend: FunktorAuthBuilder.() -> Unit,
    saasBackend: FunktorSaasBuilder.() -> Unit,
    users: KontainerBuilder.() -> Unit,
) = kontainer {
    funktor(
        config = config,
        rest = { jwt() },
        logging = { useKarango() },
        cluster = { useKarango() },
        messaging = { useKarango() },
        saas = saasBackend,
        auth = authBackend,
    )

    karango(config = ArangoDbConfig.forUnitTests)
    monko(config = MongoDbConfig.forUnitTests)

    // A clock the specs can move: session lifetimes are days
    instance(Kronos::class, Kronos.systemUtc.mutable())

    dynamic(SessionE2ePlainRealm::class)
    dynamic(SessionE2eOrgsRealm::class)
    singleton(SessionProbeFeature::class)
    users()
}

val sessionKarangoApp = funktorApp<FunktorAllTestConfig>(
    kontainers = { config ->
        AppKontainers(
            createSessionBlueprint(config, authBackend = { useKarango() }, saasBackend = { useKarango() }) {
                dynamic(HardeningKaUsersRepo::class)
            }
        )
    },
)

val sessionMonkoApp = funktorApp<FunktorAllTestConfig>(
    kontainers = { config ->
        AppKontainers(
            createSessionBlueprint(config, authBackend = { useMonko() }, saasBackend = { useMonko() }) {
                dynamic(HardeningMoUsersRepo::class)
            }
        )
    },
)
