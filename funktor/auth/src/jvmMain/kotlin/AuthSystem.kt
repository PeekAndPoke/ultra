package io.peekandpoke.funktor.auth

import io.peekandpoke.funktor.auth.model.AuthActivateAccountRequest
import io.peekandpoke.funktor.auth.model.AuthActivateAccountResponse
import io.peekandpoke.funktor.auth.model.AuthCancelSignUpRequest
import io.peekandpoke.funktor.auth.model.AuthCancelSignUpResponse
import io.peekandpoke.funktor.auth.model.AuthRecoverAccountRequest
import io.peekandpoke.funktor.auth.model.AuthRecoverAccountResponse
import io.peekandpoke.funktor.auth.model.AuthSessionModel
import io.peekandpoke.funktor.auth.model.AuthSetPasswordRequest
import io.peekandpoke.funktor.auth.model.AuthSetPasswordResponse
import io.peekandpoke.funktor.auth.model.AuthSignInRequest
import io.peekandpoke.funktor.auth.model.AuthSignInResponse
import io.peekandpoke.funktor.auth.model.AuthSignUpRequest
import io.peekandpoke.funktor.auth.model.AuthSignUpResponse
import io.peekandpoke.funktor.auth.model.RealmId
import io.peekandpoke.funktor.core.config.AppConfig
import io.peekandpoke.funktor.messaging.MessagingServices
import io.peekandpoke.funktor.rest.auth.JwtSessionCheck
import io.peekandpoke.ultra.datetime.Kronos
import io.peekandpoke.ultra.log.Log
import io.peekandpoke.ultra.security.jwt.JwtGenerator
import io.peekandpoke.ultra.security.jwt.JwtPayload
import io.peekandpoke.ultra.security.password.PasswordHasher
import io.peekandpoke.ultra.security.user.OrgId
import io.peekandpoke.ultra.security.user.UserId
import kotlin.coroutines.cancellation.CancellationException

/**
 * AuthSystem manages and provides access to multiple authentication realms.
 *
 * @property realms A list of authentication realms that this system handles.
 *                  Realms must have unique identifiers to avoid duplication.
 */
class AuthSystem(
    realms: Lazy<List<AuthRealm<*>>>,
    deps: Lazy<Deps>,
) {
    interface Deps {
        val config: AppConfig
        val kronos: Kronos
        val messaging: MessagingServices
        val jwtGenerator: JwtGenerator
        val storage: Storage
        val passwordHasher: PasswordHasher
        val log: Log
        val random: AuthRandom

        /**
         * The session rows; [SessionStore.Null] when sessions are off. The default, [SessionStore.Unconfigured], stops
         * the app at start: a custom [Deps] chooses a store or opts out explicitly.
         */
        val sessions: SessionStore get() = SessionStore.Unconfigured

        /** The per-instance session cache, see [SessionStore.Cached]. Default: one per process. */
        val sessionCache: SessionCache get() = SessionCache.fallback
    }

    class DefaultDeps(
        override val config: AppConfig,
        kronos: Lazy<Kronos>,
        messaging: Lazy<MessagingServices>,
        jwtGenerator: Lazy<JwtGenerator>,
        storage: Lazy<Storage>,
        passwordHasher: Lazy<PasswordHasher>,
        log: Lazy<Log>,
        random: Lazy<AuthRandom>,
        sessions: Lazy<SessionStore>,
        sessionCache: Lazy<SessionCache>,
    ) : Deps {
        override val kronos by kronos
        override val messaging by messaging
        override val jwtGenerator by jwtGenerator
        override val storage by storage
        override val passwordHasher by passwordHasher
        override val log by log
        override val random by random
        override val sessions by sessions
        override val sessionCache by sessionCache
    }

    class Storage(
        authRecords: Lazy<AuthRecordStorage>,
    ) {
        val authRecords by authRecords
    }

    val realms by realms
    val deps by deps

    /**
     * Refuses to run with no session store chosen ([SessionStore.Unconfigured]), realms or not: revocation is on by
     * default, and a silently disabled security control is what this check exists to prevent.
     */
    @Deprecated(
        "No session store chosen is reported at start by AuthSystemAppHooks into AppStartFindings, which stops the " +
                "start; an exception thrown from a start hook below the checks is only logged."
    )
    fun requireSessionsConfigured() {
        if (sessionsUnconfigured()) error(SessionStore.Unconfigured.MESSAGE)
    }

    /** True when no session store was chosen ([SessionStore.Unconfigured]). */
    internal fun sessionsUnconfigured(): Boolean = deps.sessions === SessionStore.Unconfigured

    /** The realm ids used by more than one realm; empty when every id is unique. */
    internal fun findDuplicatedRealmIds(): List<RealmId> = realms.groupBy { it.id }
        .filter { (_, realms) -> realms.size > 1 }
        .map { (id, _) -> id }

    /** Throws an [AuthError] when realm ids are not unique (see [findDuplicatedRealmIds]). */
    @Deprecated(
        "Duplicate realm ids are reported at start by AuthSystemAppHooks into AppStartFindings, which stops the " +
                "start; an AuthError thrown from a start hook is only logged."
    )
    fun validateRealms() {
        val duplicatedRealms = findDuplicatedRealmIds()

        if (duplicatedRealms.isNotEmpty()) {
            throw AuthError(duplicatedRealmsMessage(duplicatedRealms))
        }
    }

    /** The message naming the [duplicated] realm ids. */
    internal fun duplicatedRealmsMessage(duplicated: List<RealmId>) =
        "Found duplicated authentication realms: $duplicated"

    /** Get realm by [realm] or null if not present */
    fun getRealmOrNull(realm: RealmId): AuthRealm<*>? {
        return realms.firstOrNull { it.id == realm }
    }

    /** Get realm by [realm] or throw [AuthError] if not present */
    fun getRealm(realm: RealmId): AuthRealm<*> {
        return getRealmOrNull(realm) ?: throw AuthError("Realm not found: $realm")
    }

    /** Sign up a new user by [realm] and [request] */
    suspend fun signUp(realm: RealmId, request: AuthSignUpRequest): AuthSignUpResponse {
        return getRealm(realm).signUp(request)
    }

    /** Activate a user account by [realm] and [request] */
    suspend fun activate(realm: RealmId, request: AuthActivateAccountRequest): AuthActivateAccountResponse {
        return getRealm(realm).activate(request)
    }

    /** Retire a never-activated account by [realm] and [request] ("I did not sign up") */
    suspend fun cancelSignUp(realm: RealmId, request: AuthCancelSignUpRequest): AuthCancelSignUpResponse {
        return getRealm(realm).cancelSignUp(request)
    }

    /**
     * Retires the pending accounts of every realm that outlived `RealmTokenConfig.pendingAccountLifetime`;
     * returns how many. Run periodically by `funktor/all`'s `PendingAccountsExpiryWorker`. Expiry is also
     * enforced where an expired account is used: sign-up, SSO, activation and reset retire it. So this frees what
     * nobody touches again.
     */
    suspend fun retireExpiredPendingAccounts(): Int {
        return realms.sumOf { realm ->
            try {
                realm.retireExpiredPendingAccounts()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                deps.log.error("Retiring expired pending accounts failed in realm ${realm.id}", e)
                0
            }
        }
    }

    /** Sign in a user by [realm] and [request] */
    suspend fun signIn(realm: RealmId, request: AuthSignInRequest): AuthSignInResponse {
        return getRealm(realm).signIn(request)
    }

    /** Completes an org-selection sign-in for [realm] using the selection token and chosen org. */
    suspend fun selectOrg(realm: RealmId, selectionToken: String, orgId: OrgId): AuthSignInResponse {
        return getRealm(realm).selectOrg(selectionToken, orgId)
    }

    /**
     * Refresh the token for the user with the given [userId] in the given [realm]. With sessions on, [sessionId] (the
     * token's `funktor:sid`) must name a live session of the user in [realm].
     */
    suspend fun refreshToken(
        realm: RealmId, userId: UserId, expectedUserType: String?, currentOrgId: OrgId?, sessionId: String? = null,
    ): AuthSignInResponse {
        return getRealm(realm).refreshToken(userId, expectedUserType, currentOrgId, sessionId)
    }

    /**
     * The verdict on the session of the verified token [payload]; [JwtSessionCheck.Verdict.Live] when sessions are
     * off. A token without session claims, of an unknown realm, or whose session is gone, revoked, expired or
     * another user's is [JwtSessionCheck.Verdict.Ended]; one minted before a permission change is
     * [JwtSessionCheck.Verdict.Stale].
     */
    suspend fun checkSession(payload: JwtPayload): JwtSessionCheck.Verdict {
        if (!deps.sessions.isEnabled) return JwtSessionCheck.Verdict.Live

        val claims = SessionClaims.of(payload) ?: return JwtSessionCheck.Verdict.Ended
        val realm = getRealmOrNull(claims.realm) ?: return JwtSessionCheck.Verdict.Ended

        return realm.checkSession(payload, claims)
    }

    /**
     * Tell the auth system that the permissions of [userId] changed: their live tokens become stale (401
     * `session_stale`), so the clients refresh and get tokens with the permissions re-derived. [realm] null: the
     * user's sessions in every realm. Reaches other instances within `RealmTokenConfig.sessionCacheTtl`.
     */
    suspend fun permissionsChanged(realm: RealmId?, userId: UserId) {
        permissionsChanged(realm, setOf(userId))
    }

    /** As [permissionsChanged] for one user, for many in one statement (e.g. every member of an org). */
    suspend fun permissionsChanged(realm: RealmId?, userIds: Set<UserId>) {
        if (userIds.isEmpty()) return

        try {
            deps.sessions.bumpPermissionVersion(realm, userIds)
        } finally {
            // A partly failed bump (one chunk of many) still drops this instance's cached rows
            deps.sessionCache.forget(userIds)
        }
    }

    /** Ends the caller's own session [sessionId] in [realm] ("sign out"). */
    suspend fun signOut(realm: RealmId, userId: UserId, sessionId: String) {
        getRealm(realm).signOut(userId, sessionId)
    }

    /**
     * Ends every session of [userId] in [realm] except [sessionId] and sessions of a newer auth generation (a step
     * meanwhile): "sign out everywhere else".
     */
    suspend fun signOutOthers(realm: RealmId, userId: UserId, sessionId: String) {
        getRealm(realm).signOutOthers(userId, sessionId)
    }

    /** The live sessions of [userId] in [realm]; [sessionId] marks the current one. */
    suspend fun listSessions(realm: RealmId, userId: UserId, sessionId: String?): List<AuthSessionModel> {
        return getRealm(realm).listSessions(userId, sessionId)
    }

    /** Ends the session with the public id [id] when [userId] owns it; false otherwise. [callerSessionId] must be live. */
    suspend fun endSession(realm: RealmId, userId: UserId, id: String, callerSessionId: String): Boolean {
        return getRealm(realm).endSession(userId, id, callerSessionId)
    }

    /** Set the password of a user by [realm] and [request] */
    suspend fun setPassword(realm: RealmId, request: AuthSetPasswordRequest): AuthSetPasswordResponse {
        return getRealm(realm).setPassword(request)
    }

    /** Initialise password recovery by [realm] and [request] */
    suspend fun recoverAccountInitPasswordReset(
        realm: RealmId, request: AuthRecoverAccountRequest.InitPasswordReset,
    ): AuthRecoverAccountResponse.InitPasswordReset {
        return getRealm(realm).recoverAccountInitPasswordReset(request)
    }

    /** Validate password reset token by [realm] and [request] */
    suspend fun recoverAccountValidatePasswordResetToken(
        realm: RealmId, request: AuthRecoverAccountRequest.ValidatePasswordResetToken,
    ): AuthRecoverAccountResponse.ValidatePasswordResetToken {
        return getRealm(realm).recoverAccountValidatePasswordResetToken(request)
    }

    /** Reset password with token by [realm] and [request] */
    suspend fun recoverAccountSetPasswordWithToken(
        realm: RealmId, request: AuthRecoverAccountRequest.SetPasswordWithToken,
    ): AuthRecoverAccountResponse.SetPasswordWithToken {
        return getRealm(realm).recoverAccountSetPasswordWithToken(request)
    }
}
