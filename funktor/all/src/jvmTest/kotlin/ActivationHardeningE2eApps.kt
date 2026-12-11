package io.peekandpoke.funktor

import io.peekandpoke.funktor.auth.AccountRetirement
import io.peekandpoke.funktor.auth.AuthRealm
import io.peekandpoke.funktor.auth.AuthRecordStorage
import io.peekandpoke.funktor.auth.AuthSystem
import io.peekandpoke.funktor.auth.AuthUserAdapter
import io.peekandpoke.funktor.auth.FunktorAuthBuilder
import io.peekandpoke.funktor.auth.OrgPolicy
import io.peekandpoke.funktor.auth.domain.AuthRecord
import io.peekandpoke.funktor.auth.emails.AuthEmailTemplates
import io.peekandpoke.funktor.auth.emails.DefaultPasswordRecoveryEmailTemplate
import io.peekandpoke.funktor.auth.emails.PasswordRecoveryEmailTemplate
import io.peekandpoke.funktor.auth.model.AuthOrgRef
import io.peekandpoke.funktor.auth.model.AuthProviderModel.Capability
import io.peekandpoke.funktor.auth.model.RealmId
import io.peekandpoke.funktor.auth.provider.EmailAndPasswordAuth
import io.peekandpoke.funktor.auth.provider.GithubSsoAuth
import io.peekandpoke.funktor.core.AppKontainers
import io.peekandpoke.funktor.core.funktorApp
import io.peekandpoke.funktor.messaging.Email
import io.peekandpoke.karango.aql.EQ
import io.peekandpoke.karango.aql.FOR
import io.peekandpoke.karango.aql.RETURN
import io.peekandpoke.karango.config.ArangoDbConfig
import io.peekandpoke.karango.karango
import io.peekandpoke.karango.vault.EntityRepository
import io.peekandpoke.karango.vault.KarangoDriver
import io.peekandpoke.karango.vault.KarangoIndexBuilder
import io.peekandpoke.monko.MongoDbConfig
import io.peekandpoke.monko.MonkoDriver
import io.peekandpoke.monko.MonkoIndexBuilder
import io.peekandpoke.monko.MonkoRepository
import io.peekandpoke.monko.lang.dsl.eq
import io.peekandpoke.monko.monko
import io.peekandpoke.ultra.datetime.Kronos
import io.peekandpoke.ultra.datetime.jvm
import io.peekandpoke.ultra.i18n.Locale
import io.peekandpoke.ultra.kontainer.KontainerBuilder
import io.peekandpoke.ultra.kontainer.kontainer
import io.peekandpoke.ultra.reflection.kType
import io.peekandpoke.ultra.security.jwt.JwtUserData
import io.peekandpoke.ultra.security.user.EmailAddress
import io.peekandpoke.ultra.security.user.OrgId
import io.peekandpoke.ultra.security.user.OrgMembership
import io.peekandpoke.ultra.security.user.SelectedOrg
import io.peekandpoke.ultra.security.user.UserId
import io.peekandpoke.ultra.security.user.UserPermissions
import io.peekandpoke.ultra.vault.Stored
import io.peekandpoke.ultra.vault.firstOrNull
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds

//  The user store, once per backend  ////////////////////////////////////////////////////////////////////////
//  Both carry a UNIQUE index on `email`, so every retirement in these specs also proves the renamed key
//  never collides — with a later sign-up of the same address, or with an earlier retirement of it.

/** What [ActivationHardeningRealm] needs from its user repository; implemented once per backend. */
interface HardeningUsers {
    suspend fun byId(id: String): Stored<TestUser>?
    suspend fun byEmail(email: EmailAddress): Stored<TestUser>?
    suspend fun create(user: TestUser): Stored<TestUser>
    suspend fun update(user: Stored<TestUser>): Stored<TestUser>
}

class HardeningKaUsersRepo(driver: KarangoDriver) : HardeningUsers, EntityRepository<TestUser>(
    name = "activation_hardening_e2e_ka_users",
    storedType = kType(),
    driver = driver,
) {
    override fun KarangoIndexBuilder<TestUser>.buildIndexes() {
        persistentIndex {
            field { email }
            options { unique(true) }
        }
    }

    override suspend fun byId(id: String) = findById(id)

    override suspend fun byEmail(email: EmailAddress) = findFirst {
        FOR(repo) { u ->
            FILTER(u.email EQ email)
            LIMIT(1)
            RETURN(u)
        }
    }

    override suspend fun create(user: TestUser) = insert(user)

    override suspend fun update(user: Stored<TestUser>) = save(user)
}

class HardeningMoUsersRepo(driver: MonkoDriver) : HardeningUsers, MonkoRepository<TestUser>(
    name = "activation_hardening_e2e_mo_users",
    storedType = kType(),
    driver = driver,
) {
    override fun MonkoIndexBuilder<TestUser>.buildIndexes() {
        uniqueIndex {
            field { it.email }
        }
    }

    override suspend fun byId(id: String) = findById(id)

    override suspend fun byEmail(email: EmailAddress) = find { u ->
        filter(u.email eq email)
        limit(1)
    }.firstOrNull()

    override suspend fun create(user: TestUser) = insert(user)

    override suspend fun update(user: Stored<TestUser>) = save(user)
}

//  A GitHub that answers from the "code"  /////////////////////////////////////////////////////////////////////

/**
 * Fake GitHub API. The OAuth code IS the answer: `verified:<email>` or `unverified:<email>` — the address
 * GitHub reports, and whether `/user/emails` lists it as the verified primary.
 */
object FakeGithub : GithubSsoAuth.RemoteClient {

    override suspend fun getAccessToken(code: String): JsonObject = buildJsonObject {
        put("token_type", "bearer")
        put("access_token", code)
    }

    /** As GitHub answers for a profile without a name: `"name": null` (ULTRA-00293: it became the name "null"). */
    override suspend fun getUser(access: JsonObject): JsonObject = buildJsonObject {
        put("email", access.code().substringAfter(":"))
        put("name", JsonNull)
    }

    override suspend fun getEmails(access: JsonObject): JsonArray = buildJsonArray {
        add(
            buildJsonObject {
                put("email", access.code().substringAfter(":"))
                put("primary", true)
                put("verified", access.code().startsWith("verified:"))
            }
        )
    }

    private fun JsonObject.code() = getValue("access_token").jsonPrimitive.content

    fun verified(email: String) = "verified:$email"

    fun unverified(email: String) = "unverified:$email"
}

/**
 * Test hook inside [ActivationHardeningRealm]'s `retire()`, AFTER the framework claimed the account and stripped its
 * credentials and BEFORE the rename: a spec runs a concurrent activation there, or makes the retire fail part-way.
 */
object RetireGate {
    @Volatile
    var beforeRename: suspend () -> Unit = {}

    /**
     * Runs right after a retire's CLAIM landed, before anything is stripped — the window in which an activation
     * that already read the (then unclaimed) marker would try to commit.
     */
    @Volatile
    var afterRetireClaim: suspend () -> Unit = {}
}

/**
 * Test hook: turns [ActivationHardeningRealm] into an `OrgPolicy.Required` realm in which every user may sign into
 * [orgs]. Null (the default): an org-less realm.
 */
object OrgGate {
    @Volatile
    var orgs: List<AuthOrgRef>? = null
}

/** Test hook inside [ActivationHardeningRealm]'s `activate()`: a spec makes writing the display name fail. */
object ActivateGate {
    @Volatile
    var fail: Boolean = false

    suspend fun activate(user: Stored<TestUser>, write: suspend () -> Stored<TestUser>): Stored<TestUser> {
        if (fail) error("ActivateGate: writing the display name of ${user._id} fails")

        return write()
    }
}

/**
 * Holds every armed sign-up just before its user is created, until all [arm]ed parties have arrived: each has
 * passed the existence check, so all but one must lose at the unique index (ULTRA-00051 round 1).
 */
object SignUpGate {
    @Volatile
    private var parties: Int = 0

    private val arrived = AtomicInteger(0)

    @Volatile
    private var allIn = CompletableDeferred<Unit>()

    fun arm(parties: Int) {
        arrived.set(0)
        allIn = CompletableDeferred()
        this.parties = parties
    }

    fun disarm() {
        parties = 0
        allIn.complete(Unit)
    }

    suspend fun beforeCreate() {
        if (parties == 0) return
        if (arrived.incrementAndGet() >= parties) allIn.complete(Unit)
        withTimeout(10.seconds) { allIn.await() }
    }
}

/**
 * Test hook: holds every re-send's marker write until [parties] of them arrived. Each request has then read the
 * marker and passed the delay check, so the conditional write ALONE decides which one sends (ULTRA-00130). Off (0)
 * by default; [arm] for one burst, [disarm] after it.
 */
object ResendGate {
    @Volatile
    private var parties: Int = 0

    private val arrived = AtomicInteger(0)

    @Volatile
    private var allIn = CompletableDeferred<Unit>()

    fun arm(parties: Int) {
        arrived.set(0)
        allIn = CompletableDeferred()
        this.parties = parties
    }

    fun disarm() {
        parties = 0
        allIn.complete(Unit)
    }

    suspend fun beforeResendWrite() {
        if (parties == 0) return
        if (arrived.incrementAndGet() >= parties) allIn.complete(Unit)
        withTimeout(10.seconds) { allIn.await() }
    }
}

/**
 * The real adapter, with [ResendGate.beforeResendWrite] before a re-send's marker write and [RetireGate.afterRetireClaim]
 * after a successful retire claim.
 */
class RetireClaimGatedAdapter(private val inner: AuthRecordStorage.Adapter) : AuthRecordStorage.Adapter by inner {
    override suspend fun <T : AuthRecord> replaceRecordIfClaimedBy(
        stored: Stored<T>, expected: String?, expectedResends: Int?,
    ): Stored<T>? {
        val marker = stored.value() as? AuthRecord.PendingActivation
        // A re-send's write: unclaimed, and it stamps when it sent.
        if (marker != null && marker.claimedBy == null && marker.lastSentAt != null) ResendGate.beforeResendWrite()

        return inner.replaceRecordIfClaimedBy(stored, expected, expectedResends).also { replaced ->
            if (replaced != null && marker?.claimedBy == AuthRecord.PendingActivation.CLAIMED_BY_RETIRE) {
                RetireGate.afterRetireClaim()
            }
        }
    }
}

//  The realm  //////////////////////////////////////////////////////////////////////////////////////////////////

/**
 * The framework's recovery mail, except that it throws for an address starting with [PREFIX], and fails an assertion
 * for one starting with [ASSERTS_PREFIX] (ULTRA-00391). Both quote the link, as a careless template might.
 */
object ThrowingRecoveryTemplate : PasswordRecoveryEmailTemplate() {
    /** Recipients whose recovery mail fails to render. */
    const val PREFIX = "template-throws-"

    /** Recipients whose recovery mail fails an assertion. */
    const val ASSERTS_PREFIX = "template-asserts-"

    private val default = DefaultPasswordRecoveryEmailTemplate()

    override val fallbackLocale = default.fallbackLocale

    override val renderers: Map<Locale, (Params, Locale) -> Email> = default.renderers.mapValues { (_, render) ->
        { params: Params, locale: Locale ->
            if (params.recipient.value.startsWith(PREFIX)) error("A broken template, holding ${params.resetUrl}")
            if (params.recipient.value.startsWith(ASSERTS_PREFIX)) throw AssertionError("Expected ${params.resetUrl}")

            render(params, locale)
        }
    }
}

/**
 * Production token config on purpose: the specs drive a clock they can advance instead of shortening the
 * delays and lifetimes, so what they pin is what ships.
 */
class ActivationHardeningRealm(
    deps: Lazy<AuthSystem.Deps>,
    users: Lazy<HardeningUsers>,
    emailAndPassword: Lazy<EmailAndPasswordAuth.Factory>,
) : AuthRealm<TestUser> {
    companion object {
        val REALM = RealmId("activation-hardening")
    }

    override val deps: AuthSystem.Deps by deps
    private val store: HardeningUsers by users

    override val orgPolicy: OrgPolicy get() = if (OrgGate.orgs == null) OrgPolicy.None else OrgPolicy.Required

    override suspend fun getMemberships(user: Stored<TestUser>): Set<OrgMembership> =
        OrgGate.orgs.orEmpty().map { OrgMembership(orgId = it.id) }.toSet()

    override suspend fun getAccessibleOrgs(memberships: Set<OrgMembership>): List<AuthOrgRef> =
        OrgGate.orgs.orEmpty().filter { org -> memberships.any { it.orgId == org.id } }

    override suspend fun resolveSelectedOrg(orgId: OrgId, memberships: Set<OrgMembership>): SelectedOrg? =
        memberships.firstOrNull { it.orgId == orgId }?.let { SelectedOrg(orgId = orgId, membership = it) }

    private val emailAndPassword: EmailAndPasswordAuth.Factory by emailAndPassword

    override val id: RealmId = REALM

    override val messaging: AuthRealm.Messaging<TestUser> = AuthRealm.DefaultMessaging(
        senderEmail = "test@example.com",
        senderName = "Test",
        applicationName = "Activation Hardening",
        realm = this,
        templates = AuthEmailTemplates(passwordRecovery = ThrowingRecoveryTemplate),
    )

    override val providers by lazy {
        listOf(
            emailAndPassword(
                frontendUrls = EmailAndPasswordAuth.FrontendUrls(baseUrl = "https://example.com/auth"),
                capabilities = setOf(Capability.SignIn, Capability.SignUp),
            ),
            GithubSsoAuth(
                capabilities = setOf(Capability.SignIn, Capability.SignUp),
                clientId = "e2e",
                clientSecret = "e2e",
                remoteClient = lazy { FakeGithub },
            ),
        )
    }

    override val users = object : AuthUserAdapter<TestUser> {
        override suspend fun loadById(id: UserId) = store.byId(id.value)

        override suspend fun loadByEmail(email: EmailAddress) = store.byEmail(email)

        override suspend fun createForSignup(params: AuthUserAdapter.CreateUserForSignupParams): Stored<TestUser> {
            SignUpGate.beforeCreate()

            return store.create(TestUser(name = params.displayName, email = params.email))
        }

        override suspend fun activate(user: Stored<TestUser>, params: AuthUserAdapter.ActivateUserParams) =
            ActivateGate.activate(user) { store.update(user.modify { it.copy(name = params.displayName) }) }

        override suspend fun retire(user: Stored<TestUser>, retirement: AccountRetirement): Stored<TestUser> {
            RetireGate.beforeRename()
            // `name` defaults to the address's local part: it goes with the address.
            return store.update(user.modify { it.copy(email = retirement.rename(it.email), name = "retired") })
        }

        override suspend fun serialize(user: Stored<TestUser>): JsonObject =
            Json.encodeToJsonElement(TestUser.serializer(), user.resolve()).jsonObject
    }

    override suspend fun generateJwt(user: Stored<TestUser>, selectedOrg: SelectedOrg?): String {
        val value = user.resolve()

        return deps.jwtGenerator.createJwt(
            user = JwtUserData(id = UserId(user._id), desc = value.name, type = TestUser.USER_TYPE, email = value.email),
            permissions = UserPermissions(),
        ) {
            // The SYSTEM clock: the JWT verifier does not know about the specs' advanced clock.
            withExpiresAt(Kronos.systemUtc.instantNow().plus(1.hours).jvm)
        }
    }
}

//  One app per backend  //////////////////////////////////////////////////////////////////////////////////////

private fun createHardeningBlueprint(
    config: FunktorAllTestConfig,
    authBackend: FunktorAuthBuilder.() -> Unit,
    queue: String,
    users: KontainerBuilder.() -> Unit,
) = kontainer {
    funktor(
        config = config,
        rest = { jwt() },
        logging = { useKarango() },
        // Each app its own queue and archive: the specs drain and count jobs, and another app's must not be in them
        cluster = {
            useKarango(
                backgroundJobsQueueRepoName = "${queue}_jobs_queue",
                backgroundJobsArchiveRepoName = "${queue}_jobs_archive",
            )
        },
        messaging = { useKarango() },
        saas = { useKarango() },
        auth = authBackend,
    )

    karango(config = ArangoDbConfig.forUnitTests)
    monko(config = MongoDbConfig.forUnitTests)

    // A clock the specs can move: seven days of pending lifetime and hours of resend delay, in milliseconds.
    instance(Kronos::class, Kronos.systemUtc.mutable())

    dynamic(ActivationHardeningRealm::class)
    // The real Vault adapter of the configured backend, wrapped so a spec can act right after a retire's claim.
    dynamic(AuthRecordStorage.Adapter::class) { repo: AuthRecordStorage.Adapter.Vault.Repo ->
        RetireClaimGatedAdapter(AuthRecordStorage.Adapter.Vault(repo))
    }
    users()
}

val activationHardeningKarangoApp = funktorApp<FunktorAllTestConfig>(
    kontainers = { config ->
        AppKontainers(
            createHardeningBlueprint(config, authBackend = { useKarango() }, queue = "hardening_ka") {
                dynamic(HardeningKaUsersRepo::class)
            }
        )
    },
)

val activationHardeningMonkoApp = funktorApp<FunktorAllTestConfig>(
    kontainers = { config ->
        AppKontainers(
            createHardeningBlueprint(config, authBackend = { useMonko() }, queue = "hardening_mo") {
                dynamic(HardeningMoUsersRepo::class)
            }
        )
    },
)
