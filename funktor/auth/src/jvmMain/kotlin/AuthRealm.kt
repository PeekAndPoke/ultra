package io.peekandpoke.funktor.auth

import io.peekandpoke.funktor.auth.domain.AuthRecord
import io.peekandpoke.funktor.auth.domain.TokenHash
import io.peekandpoke.funktor.auth.emails.AccountActivationEmailTemplate
import io.peekandpoke.funktor.auth.emails.AuthEmailTemplates
import io.peekandpoke.funktor.auth.emails.PasswordChangedEmailTemplate
import io.peekandpoke.funktor.auth.emails.PasswordRecoveryEmailTemplate
import io.peekandpoke.funktor.auth.emails.SignUpAttemptEmailTemplate
import io.peekandpoke.funktor.auth.emails.authEmailLocales
import io.peekandpoke.funktor.auth.emails.requireAuthEmailEnvelope
import io.peekandpoke.funktor.auth.model.AuthActivateAccountRequest
import io.peekandpoke.funktor.auth.model.AuthActivateAccountResponse
import io.peekandpoke.funktor.auth.model.AuthActivateAccountResponse.Failure
import io.peekandpoke.funktor.auth.model.AuthCancelSignUpRequest
import io.peekandpoke.funktor.auth.model.AuthCancelSignUpResponse
import io.peekandpoke.funktor.auth.model.AuthOrgRef
import io.peekandpoke.funktor.auth.model.AuthProviderModel.Capability
import io.peekandpoke.funktor.auth.model.AuthRealmModel
import io.peekandpoke.funktor.auth.model.AuthRecoverAccountRequest
import io.peekandpoke.funktor.auth.model.AuthRecoverAccountResponse
import io.peekandpoke.funktor.auth.model.AuthSessionModel
import io.peekandpoke.funktor.auth.model.AuthSetPasswordRequest
import io.peekandpoke.funktor.auth.model.AuthSetPasswordResponse
import io.peekandpoke.funktor.auth.model.AuthSignInRequest
import io.peekandpoke.funktor.auth.model.AuthSignInResponse
import io.peekandpoke.funktor.auth.model.AuthSignUpRequest
import io.peekandpoke.funktor.auth.model.AuthSignUpResponse
import io.peekandpoke.funktor.auth.model.AuthUser
import io.peekandpoke.funktor.auth.model.LanguageSettings
import io.peekandpoke.funktor.auth.model.PasswordPolicy
import io.peekandpoke.funktor.auth.model.RealmId
import io.peekandpoke.funktor.auth.provider.AuthProvider
import io.peekandpoke.funktor.auth.provider.EmailAndPasswordAuth
import io.peekandpoke.funktor.auth.provider.hasCapability
import io.peekandpoke.funktor.auth.provider.supportsSignIn
import io.peekandpoke.funktor.messaging.Email
import io.peekandpoke.funktor.messaging.api.EmailDestination
import io.peekandpoke.funktor.messaging.api.EmailResult
import io.peekandpoke.funktor.messaging.storage.EmailStoring
import io.peekandpoke.funktor.messaging.storage.EmailStoring.Companion.store
import io.peekandpoke.funktor.messaging.storage.storeFailedBeforeSend
import io.peekandpoke.funktor.rest.auth.JwtSessionCheck
import io.peekandpoke.ultra.datetime.MpInstant
import io.peekandpoke.ultra.i18n.Locale
import io.peekandpoke.ultra.security.jwt.JwtPayload
import io.peekandpoke.ultra.security.jwt.JwtVerificationException
import io.peekandpoke.ultra.security.user.EmailAddress
import io.peekandpoke.ultra.security.user.KnownRole
import io.peekandpoke.ultra.security.user.OrgId
import io.peekandpoke.ultra.security.user.OrgMembership
import io.peekandpoke.ultra.security.user.SelectedOrg
import io.peekandpoke.ultra.security.user.UserId
import io.peekandpoke.ultra.security.user.UserRecord
import io.peekandpoke.ultra.vault.Stored
import io.peekandpoke.ultra.vault.value
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration

/**
 * Defines an auth realm
 */
interface AuthRealm<USER : AuthUser> {

    companion object {
        /** How often [bumpAuthGeneration] re-reads and tries again when other steps keep landing first. */
        const val GENERATION_ATTEMPTS: Int = 8
    }

    /**
     * Messaging interface for sending emails.
     */
    interface Messaging<USER : AuthUser> {
        suspend fun sendPasswordChangedEmail(user: Stored<USER>): EmailResult

        suspend fun sendPasswordRecoveryEmil(user: Stored<USER>, resetUrl: String): EmailResult

        /**
         * Sent at sign-up, and again when the address signs up again. [activationUrl] opens "Choose your
         * password", which activates the account; [cancelUrl] lets someone who did not sign up retire it instead.
         */
        suspend fun sendAccountActivationEmail(user: Stored<USER>, activationUrl: String, cancelUrl: String): EmailResult

        /** To the owner of the ACTIVE account [user] when someone signs up with its address; carries no link. */
        suspend fun sendSignUpAttemptEmail(user: Stored<USER>): EmailResult
    }

    /**
     * Default implementation of the messaging interface.
     */
    class DefaultMessaging<USER : AuthUser>(
        val senderEmail: String,
        val senderName: String,
        val applicationName: String,
        val realm: AuthRealm<USER>,
        /**
         * The renderings behind the four auth mails. An app overrides one by supplying its own
         * subclass of that template; see [AuthEmailTemplates].
         */
        val templates: AuthEmailTemplates = AuthEmailTemplates(),
    ) : Messaging<USER> {

        /**
         * The locale preference for a mail to [user] — see [authEmailLocales] for the rule.
         *
         * `internal` rather than private, and taking the user VALUE rather than a `Stored`, so a test
         * can assert the one thing the free function cannot: that this reads [AuthRealm.defaultLanguage]
         * instead of a hardcoded `en`.
         */
        internal fun preferredLocales(user: USER): List<Locale> =
            authEmailLocales(user = user, realmDefault = realm.defaultLanguage)

        /**
         * Renders through [build], pins the envelope, applies the storing policy, and sends.
         *
         * **The `try` is the point.** Everything below `mailing.send` reports failure by RETURNING a
         * failed `EmailResult` (the senders catch `Throwable` themselves), and the mail job is written
         * against that: a failed result is retried, then archived as failed (ULTRA-00391). Rendering is
         * app-overridable code running OUTSIDE that protocol, so a throwing template degrades to a failed
         * result here too, with a stored failed record, instead of escaping the worker.
         */
        private suspend fun sendAuthEmail(
            user: Stored<USER>,
            tag: String,
            build: suspend (recipient: EmailAddress) -> Email,
        ): EmailResult {
            val userEmail = user.value().email
            val refs = setOf(user._id, userEmail.value)

            // A retired account's address is undeliverable by construction; refusing here keeps every
            // auth mail from even trying, whichever flow reached this account.
            if (AccountRetirement.isRetired(userEmail)) {
                recordFailedBeforeSend(user, userEmail, refs, tag, reason = "The account is retired")

                return EmailResult.ofError(IllegalStateException("Account ${user._id} is retired"))
            }

            val email = try {
                // The realm's display name goes into the From header, unless the template set one of its own
                val built = build(userEmail).let { it.copy(sourceName = it.sourceName ?: senderName) }

                // Inside the try on purpose, so a violation degrades to a failed EmailResult
                // rather than a 500. See requireAuthEmailEnvelope for why it is re-asserted at all.
                requireAuthEmailEnvelope(built, userEmail)

                built
            } catch (e: Throwable) {
                if (e.escapesAuthMail()) throw e

                // The class only: a template's message may hold the link
                realm.deps.log.error("Rendering the '$tag' email failed for user ${user._id}: ${e::class.simpleName}")
                recordFailedBeforeSend(user, userEmail, refs, tag, reason = "Rendering the email failed")

                return EmailResult.ofError(e)
            }

            return try {
                realm.deps.messaging.mailing.send(
                    email.store(
                        EmailStoring.withAnonymizedContent(
                            refs = refs,
                            tags = setOf(tag),
                        )
                    )
                )
            } catch (e: Throwable) {
                if (e.escapesAuthMail()) throw e

                // A sender that throws skips the storing hook: record it like a failed result
                realm.deps.log.warning("Sending the '$tag' email failed for user ${user._id}: ${e::class.simpleName}")
                recordFailedBeforeSend(user, userEmail, refs, tag, reason = "Sending the email failed")

                EmailResult.ofError(e)
            }
        }

        /**
         * A mail that never reached a provider still leaves a failed sent-message record, as a failed send does
         * (ULTRA-00391). Best effort: a failing store is logged.
         */
        private suspend fun recordFailedBeforeSend(
            user: Stored<USER>, address: EmailAddress, refs: Set<String>, tag: String, reason: String,
        ) {
            try {
                realm.deps.messaging.sentMessages.storeFailedBeforeSend(
                    destination = EmailDestination.to(address.value),
                    source = senderEmail,
                    refs = refs,
                    tags = setOf(tag),
                    reason = reason,
                )
            } catch (e: Throwable) {
                // A store failure need not be an Exception (KarangoException is a Throwable)
                if (e.escapesAuthMail()) throw e

                realm.deps.log.warning("Storing the failed '$tag' email of user ${user._id} failed: ${e::class.simpleName}")
            }
        }

        override suspend fun sendPasswordChangedEmail(user: Stored<USER>): EmailResult =
            sendAuthEmail(user, tag = "password-changed") { recipient ->
                templates.passwordChanged.render(
                    params = PasswordChangedEmailTemplate.Params(
                        recipient = recipient,
                        senderEmail = senderEmail,
                        senderName = senderName,
                        applicationName = applicationName,
                    ),
                    preferred = preferredLocales(user.value()),
                )
            }

        override suspend fun sendSignUpAttemptEmail(user: Stored<USER>): EmailResult =
            sendAuthEmail(user, tag = "sign-up-attempt") { recipient ->
                templates.signUpAttempt.render(
                    params = SignUpAttemptEmailTemplate.Params(
                        recipient = recipient,
                        senderEmail = senderEmail,
                        senderName = senderName,
                        applicationName = applicationName,
                    ),
                    preferred = preferredLocales(user.value()),
                )
            }

        override suspend fun sendAccountActivationEmail(
            user: Stored<USER>,
            activationUrl: String,
            cancelUrl: String,
        ): EmailResult =
            sendAuthEmail(user, tag = "account-activation") { recipient ->
                templates.accountActivation.render(
                    params = AccountActivationEmailTemplate.Params(
                        recipient = recipient,
                        senderEmail = senderEmail,
                        senderName = senderName,
                        applicationName = applicationName,
                        activationUrl = activationUrl,
                        cancelUrl = cancelUrl,
                    ),
                    preferred = preferredLocales(user.value()),
                )
            }

        override suspend fun sendPasswordRecoveryEmil(user: Stored<USER>, resetUrl: String): EmailResult =
            sendAuthEmail(user, tag = "password-reset") { recipient ->
                templates.passwordRecovery.render(
                    params = PasswordRecoveryEmailTemplate.Params(
                        recipient = recipient,
                        senderEmail = senderEmail,
                        senderName = senderName,
                        applicationName = applicationName,
                        resetUrl = resetUrl,
                    ),
                    preferred = preferredLocales(user.value()),
                )
            }
    }

    /** Unique id of the realm */
    val id: RealmId

    /** Auth providers for this realm */
    val providers: List<AuthProvider>

    /** AuthSystem dependencies */
    val deps: AuthSystem.Deps

    /** User messaging */
    val messaging: Messaging<USER>

    /**
     * The language mails are rendered in for a user who has expressed no preference of their own
     * ([LanguageSettings.messaging] is `null`).
     *
     * Sits BETWEEN the user's setting and the hardcoded `en` fallback, so a German-only deployment can
     * mail German to accounts that predate any language picker, without every realm having to
     * translate every template the framework might add later.
     */
    val defaultLanguage: Locale get() = Locale("en")

    /** Operations on this realm's users (loading, creating, serializing), see [AuthUserAdapter]. */
    val users: AuthUserAdapter<USER>

    /** The password policy for this realm */
    val passwordPolicy: PasswordPolicy get() = PasswordPolicy.default

    /** Per-realm token/session lifetimes. */
    val tokenConfig: RealmTokenConfig get() = RealmTokenConfig()

    /** How this realm relates to organisations. Default: [OrgPolicy.None] (org-less realm). */
    val orgPolicy: OrgPolicy get() = OrgPolicy.None

    /**
     * Returns the user's organisation memberships — the session-level [OrgMembership] value objects
     * fed into the JWT.
     *
     * Default: none. An org-less realm (e.g. operators) needs no override; org realms override this
     * to source memberships, e.g. from the saas `OrgMember` collection via
     * `OrgMembersStorage.sessionMembershipsOf(user._id)`.
     */
    suspend fun getMemberships(user: Stored<USER>): Set<OrgMembership> = emptySet()

    /**
     * Resolves the organisations a user may sign into (active only), for the login org-picker.
     *
     * Default: none. Org realms override this (typically backed by the `saas` OrgsStorage) to map
     * the user's [memberships] into [AuthOrgRef]s.
     */
    suspend fun getAccessibleOrgs(memberships: Set<OrgMembership>): List<AuthOrgRef> = emptyList()

    /**
     * Resolves a chosen [orgId] into the permission inputs for the session, or `null` if the user
     * may not select it. Default: none. Org realms override this to load the org's plan permissions.
     */
    suspend fun resolveSelectedOrg(orgId: OrgId, memberships: Set<OrgMembership>): SelectedOrg? = null

    /**
     * Generates a JWT for the given user and the org selected for this session (null for org-less realms).
     *
     * Returns the token only. Permissions and expiry are NOT returned alongside it: [successFor] reads
     * them back out of this token, so what the response says and what the token carries cannot drift.
     */
    suspend fun generateJwt(user: Stored<USER>, selectedOrg: SelectedOrg?): String

    /**
     * The application-specific roles this realm declares, for the API access matrix in funktor:inspect.
     *
     * EMPTY by default, and deliberately so: SuperUser and Anonymous exist in every application and are
     * appended once by the tooling ([KnownRole.universal]). A realm that restated them would put a
     * duplicate in the matrix for every realm registered.
     */
    fun getKnownRoles(): List<KnownRole> = emptyList()

    /**
     * This realm's session rows, through the per-instance cache ([SessionStore.Cached] with
     * [RealmTokenConfig.sessionCacheTtl]); [SessionStore.Null] when sessions are off.
     */
    val sessions: SessionStore
        get() = deps.sessions.takeIf { it.isEnabled }
            ?.let {
                SessionStore.Cached(
                    inner = it,
                    ttlMs = tokenConfig.sessionCacheTtl.inWholeMilliseconds,
                    cache = deps.sessionCache,
                )
            }
            ?: SessionStore.Null

    /**
     * The verdict on a token of this realm carrying the session [claims]: the row must be live, the token's user's, and
     * not behind the user's auth generation; the token must carry the row's permission version. A live session is
     * touched (debounced).
     *
     * A token NEWER than the cached row (refreshed on another instance after a bump) re-reads the row instead of being
     * judged stale by an old copy; a token newer than the database's row names no version that was ever issued: Ended.
     */
    suspend fun checkSession(payload: JwtPayload, claims: SessionClaims): JwtSessionCheck.Verdict {
        var session = sessions.getById(id, claims.sessionId) ?: return JwtSessionCheck.Verdict.Ended

        if (session.value.ownerId != deps.jwtGenerator.extractUserData(payload).id) {
            return JwtSessionCheck.Verdict.Ended
        }

        if (claims.version > session.value.permissionVersion) {
            session = sessions.getFresh(id, claims.sessionId) ?: return JwtSessionCheck.Verdict.Ended
        }

        when {
            session.value.permissionVersion > claims.version -> return JwtSessionCheck.Verdict.Stale
            session.value.permissionVersion < claims.version -> return JwtSessionCheck.Verdict.Ended
        }

        // Cached like the row: a step on another instance is seen here within sessionCacheTtl
        val generation = sessions.generationOf(id, session.value.ownerId)

        if (generation?.ends(session.value) == true) {
            // The row may be the stale one (re-stamped on another instance since): judged again on a fresh read
            val fresh = sessions.getFresh(id, claims.sessionId) ?: return JwtSessionCheck.Verdict.Ended

            if (fresh.value.ownerId != session.value.ownerId || generation.ends(fresh.value)) {
                return JwtSessionCheck.Verdict.Ended
            }

            // The fresh row judges the token's permission version too
            when {
                fresh.value.permissionVersion > claims.version -> return JwtSessionCheck.Verdict.Stale
                fresh.value.permissionVersion < claims.version -> return JwtSessionCheck.Verdict.Ended
            }

            session = fresh
        }

        try {
            sessions.touch(session, deps.kronos.instantNow(), tokenConfig.sessionTouchInterval)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // lastSeenAt is information; failing to write it must not fail the request
            deps.log.warning("Writing lastSeenAt of a session in realm $id failed: ${e::class.simpleName}")
        }

        return JwtSessionCheck.Verdict.Live
    }

    /**
     * The auth generation of [userId] in this realm, read from the database (0 when the user has none yet). Read it
     * BEFORE checking a credential: a session stores it, and a password change after the read ends that session.
     */
    suspend fun authGenerationOf(userId: UserId): Long =
        deps.storage.authRecords.generationOf(realm = id, owner = userId)?.generation ?: 0L

    /**
     * Steps the auth generation of [userId] from [expected] to [expected] + 1, making [password] (a password record's
     * `_key`) the current one and keeping the session with the raw id [keep] one step behind; one atomic conditional
     * write, so of two callers that read the same generation exactly one wins. True when THIS call did; then this
     * instance forgets the user's cached sessions and generation at once.
     */
    suspend fun advanceAuthGeneration(userId: UserId, expected: Long, password: String?, keep: String?): Boolean {
        val won = deps.storage.authRecords.advanceGeneration(
            realm = id, owner = userId, expected = expected, password = password, keep = keep,
        )

        if (won) deps.sessionCache.forget(setOf(userId))

        return won
    }

    /**
     * Steps the auth generation of [userId] whatever it is now: re-reads it and tries [advanceAuthGeneration] again
     * when another step landed in between, at most [GENERATION_ATTEMPTS] times; answers the generation it reached. For
     * the steps that must win (a reset, a retirement); a password change uses [advanceAuthGeneration] on the generation
     * it read before its check instead.
     */
    suspend fun bumpAuthGeneration(userId: UserId, password: String?): Long {
        repeat(GENERATION_ATTEMPTS) {
            val current = authGenerationOf(userId)

            if (advanceAuthGeneration(userId, expected = current, password = password, keep = null)) return current + 1
        }

        error("The auth generation of $userId in realm $id kept moving: $GENERATION_ATTEMPTS attempts lost")
    }

    /**
     * Ends the sessions of [userId] behind [generation] (every one, when null), except the one with the raw id [keep],
     * which is re-stamped to [generation] first. Sessions of a NEWER generation (signed in after a later password
     * change) are left alone, so a late caller never ends them.
     *
     * [generation] must be one the caller's own step reached: [keep] is re-stamped to it, and a generation nobody
     * reached would carry that session past the next step.
     */
    suspend fun endSessionsOf(userId: UserId, keep: String?, generation: Long?): Unit = withContext(NonCancellable) {
        if (!sessions.isEnabled) return@withContext

        // Not cancellable, but bounded: a hung database fails this instead of holding it for ever
        withTimeoutOrNull(tokenConfig.sessionWriteTimeout) {
            if (generation == null) {
                sessions.revokeAllForUser(id, userId, except = keep)
                return@withTimeoutOrNull
            }

            if (keep != null) {
                try {
                    sessions.restamp(id, userId, keep, generation)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    // The generation itself keeps that session for one step; ending the others matters more
                    deps.log.warning("Re-stamping the session of $userId in realm $id failed: ${e::class.simpleName}")
                }
            }

            sessions.revokeBelow(id, userId, generation, except = keep)
        } ?: error("Ending the sessions of $userId in realm $id took longer than ${tokenConfig.sessionWriteTimeout}")
    }

    /**
     * Sets [password] (plain, hashed here) as the current password of [userId] in this realm, and ends every session of
     * the user, as a password reset does. The way to set a password from code (fixtures, admin tools): once the user
     * has a generation record naming a password, a directly created `AuthRecord.Password` stays inert.
     *
     * The realm's password policy is not checked; a blank password or one longer than [PasswordPolicy.MAX_LENGTH] is
     * refused (IllegalArgumentException) before hashing. The record is written inert, then made current by a generation
     * step that always lands ([bumpAuthGeneration]); answers the generation reached. Not cancellable from the write on,
     * each write bounded by [RealmTokenConfig.sessionWriteTimeout]: a write or step that fails or takes longer may
     * still have landed, so the user's sessions behind the generation then read end anyway, and it rethrows.
     */
    suspend fun setPasswordOf(userId: UserId, password: String): Long {
        require(password.isNotBlank() && !PasswordPolicy.isTooLong(password)) {
            "A password set by code must not be blank nor longer than ${PasswordPolicy.MAX_LENGTH} characters"
        }

        val storage = deps.storage.authRecords
        val hash = deps.passwordHasher.hashAsString(password)
        val timeout = tokenConfig.sessionWriteTimeout

        suspend fun <T> bounded(what: String, write: suspend () -> T): T {
            val done = withinTimeout(timeout, write)
                ?: error("Setting the password of $userId in realm $id: $what took longer than $timeout")

            return done.value
        }

        // A user stored before generations: the newest password is named first, so the new record stays inert until
        // the step. A pending account is not adopted, as in a reset. Nothing written yet: a failure ends nothing.
        val from = withContext(NonCancellable) {
            bounded("adopting the generation") {
                if (storage.findLatestRecordBy(type = AuthRecord.PendingActivation, realm = id, owner = userId) == null) {
                    storage.adoptGeneration(realm = id, owner = userId)
                }
                authGenerationOf(userId)
            }
        }

        // From the write on, not cancellable: a switched password never leaves the old sessions alive
        return withContext(NonCancellable) {
            val generation = try {
                val written = bounded("writing the record") {
                    storage.create(AuthRecord.Password(realm = id, ownerId = userId, token = hash))
                }

                bounded("the generation step") { bumpAuthGeneration(userId, password = written._key) }
            } catch (e: Throwable) {
                // The write or step may still land: the sessions it would end, end anyway
                val ended = try {
                    endSessionsAfterFailedSwitch(userId, keep = null, from = from)
                    true
                } catch (_: Throwable) {
                    false
                }

                deps.log.error(
                    "SECURITY: Setting the password of $userId in realm $id failed; the password may be written, and " +
                            "the user's sessions " +
                            if (ended) "were ended" else "may NOT have been ended (operator action: end them)",
                    e,
                )
                throw e
            }

            try {
                endSessionsOf(userId, keep = null, generation = generation)
            } catch (e: Throwable) {
                deps.log.error(
                    "SECURITY: Setting the password of $userId in realm $id: the password was written, and the " +
                            "user's sessions may NOT have been ended (operator action: end them)",
                    e,
                )
                throw e
            }

            generation
        }
    }

    /** Ends the caller's own session [sessionId]. */
    suspend fun signOut(userId: UserId, sessionId: String) {
        val session = sessions.getFresh(id, sessionId)?.takeIf { it.value.ownerId == userId } ?: return

        sessions.revokeOwned(id, userId, session._id)
    }

    /**
     * Checks that the caller's own row of [sessionId] (read fresh) is not behind the user's auth generation (read fresh
     * too, as refresh does); else [AuthError.sessionEnded]. Answers the row and the generation read (0 when none).
     */
    private suspend fun liveOwnSession(userId: UserId, sessionId: String): Pair<Stored<AuthRecord.Session>, Long> {
        val row = ownSession(userId, sessionId)
        val generation = sessions.generationOfFresh(id, userId)

        if (generation?.ends(row.value) == true) throw AuthError.sessionEnded()

        return row to (generation?.generation ?: 0L)
    }

    /** The caller's own row of [sessionId], read fresh; else [AuthError.sessionEnded]. */
    private suspend fun ownSession(userId: UserId, sessionId: String): Stored<AuthRecord.Session> =
        sessions.getFresh(id, sessionId)?.takeIf { it.value.ownerId == userId } ?: throw AuthError.sessionEnded()

    /**
     * Ends every session of [userId] except [sessionId], which must be the user's own live one, and sessions of a newer
     * auth generation (a step meanwhile).
     */
    suspend fun signOutOthers(userId: UserId, sessionId: String) {
        val (row, generation) = liveOwnSession(userId, sessionId)

        // Only up to the generation checked, or the caller's own row's (one its caller reached), whichever is higher: a
        // step meanwhile (a reset) and its new sessions are not ours. Known limit: another change's kept session can be
        // ended here before its re-stamp; that fails safe (it signs in again), as the earlier revoke-all did.
        sessions.revokeBelow(id, userId, maxOf(generation, row.value.generation) + 1, except = sessionId)
    }

    /**
     * The live sessions of [userId], the one of [currentSessionId] marked; that one must be the user's own live one.
     * Rows behind the user's auth generation are not listed.
     */
    suspend fun listSessions(userId: UserId, currentSessionId: String?): List<AuthSessionModel> {
        // The caller's row first, then the generation (read once): a step in between is seen
        val current = currentSessionId?.let { ownSession(userId, it) }
        val generation = sessions.generationOfFresh(id, userId)

        if (current != null && generation?.ends(current.value) == true) throw AuthError.sessionEnded()
        val currentRowId = current?._id

        return sessions.listForUser(id, userId).filter { generation?.ends(it.value) != true }.map { row ->
            val value = row.value

            AuthSessionModel(
                id = row._key,
                userAgent = value.userAgent,
                ipAddress = value.ipAddress,
                createdAt = value.createdAt,
                lastSeenAt = value.lastSeenAt,
                expiresAt = MpInstant.fromEpochSeconds(value.expiresAt),
                current = row._id == currentRowId,
            )
        }
    }

    /**
     * Ends the session with the public [sessionRowId] when [userId] owns it; false otherwise. The caller's own
     * [callerSessionId] must be live and not behind the user's auth generation, else [AuthError.sessionEnded].
     */
    suspend fun endSession(userId: UserId, sessionRowId: String, callerSessionId: String): Boolean {
        liveOwnSession(userId, callerSessionId)

        return sessions.revokeOwned(id, userId, sessionRowId)
    }

    /**
     * Creates the session row of a sign-in of [user]: null when sessions are off. BEFORE the memberships are read, so a
     * permission change that lands after this makes the token stale instead of being lost.
     *
     * [generation]: the user's auth generation read before the credential was checked. A newer one (a password change
     * or reset meanwhile) refuses the sign-in; read after the row exists, so a step written in between is seen.
     */
    private suspend fun createSession(user: Stored<USER>, generation: Long): SessionClaims? {
        if (!sessions.isEnabled) return null

        val owner = UserId(user._id)
        val context = AuthCallContext.current()
        val lifetime = tokenConfig.sessionMaxLifetime?.let { minOf(it, tokenConfig.sessionLifetime) }
            ?: tokenConfig.sessionLifetime

        val created = sessions.create(
            realm = id,
            ownerId = owner,
            userAgent = context?.userAgent,
            ipAddress = context?.ipAddress,
            ttl = lifetime,
            generation = generation,
        )

        val current = try {
            sessions.generationOfFresh(id, owner)
        } catch (e: Throwable) {
            // No session without the check: the row goes again
            withContext(NonCancellable) { sessions.revoke(id, created.sessionId) }
            throw e
        }

        if (current?.ends(created.session.value) == true) {
            withContext(NonCancellable) { sessions.revoke(id, created.sessionId) }
            deps.log.info("SECURITY: a sign-in of $owner in realm $id checked its credential before a password change")
            throw AuthError.sessionEnded()
        }

        return SessionClaims(
            sessionId = created.sessionId,
            version = created.session.value.permissionVersion,
            realm = id,
        )
    }

    /**
     * Ends the least recently used sessions (by `lastSeenAt`) of [owner] beyond [RealmTokenConfig.maxSessionsPerUser],
     * never the new [session].
     */
    private suspend fun evictBeyondCap(owner: UserId, session: SessionClaims) {
        val max = tokenConfig.maxSessionsPerUser ?: return

        try {
            val keep = sessions.getFresh(id, session.sessionId)?._id ?: return

            val others = sessions.listForUser(id, owner)
                .filter { it._id != keep }
                .sortedByDescending { it.value.lastSeenAt }

            others.drop((max - 1).coerceAtLeast(0)).forEach { sessions.revokeOwned(id, owner, it._id) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // The sign-in stands; the cap is enforced again by the next one
            deps.log.warning("Ending sessions of $owner beyond the cap in realm $id failed: ${e::class.simpleName}")
        }
    }

    /**
     * Runs [block] for a sign-in of [user] with the new [session]; the row goes again when [block] ends without a
     * session, and a sign-in that issued one ends the user's sessions beyond the cap.
     */
    private suspend fun withSession(
        user: Stored<USER>,
        session: SessionClaims?,
        block: suspend () -> AuthSignInResponse,
    ): AuthSignInResponse {
        val response = try {
            block()
        } catch (e: Throwable) {
            session?.let { withContext(NonCancellable) { sessions.revoke(id, it.sessionId) } }
            throw e
        }

        when {
            session == null -> Unit
            response is AuthSignInResponse.Success -> evictBeyondCap(UserId(user._id), session)
            else -> withContext(NonCancellable) { sessions.revoke(id, session.sessionId) }
        }

        return response
    }

    /**
     * Signs in a user. Providers should check their SignIn capability internally.
     */
    suspend fun signIn(request: AuthSignInRequest): AuthSignInResponse {
        val provider = getProvider(request.provider).supporting(Capability.SignIn)

        if (provider.supportsSignIn().not()) {
            throw AuthError.providerDoesNotSupportAction(
                provider = request.provider,
                action = Capability.SignIn.name,
            )
        }

        // The generation is read before the credential check: a password change after it refuses the sign-in
        val checked = provider.signInChecked<USER>(realm = this, request = request)

        return issueSignIn(checked.user, generation = checked.generation)
    }

    /**
     * Signs up a new user. Providers should check their SignUp capability internally.
     *
     * Through the email-and-password provider, a sign-up refused as `notSupported` (a user adapter that creates no
     * users) answers like any sign-up, with no session: an existing address answers so, and a 400 for a fresh one
     * would tell them apart (ULTRA-00051). Logged as an error: the realm is misconfigured. SSO keeps the refusal: its
     * caller proves the address, so the answer tells them nothing new.
     */
    suspend fun signUp(request: AuthSignUpRequest): AuthSignUpResponse {
        val provider = getProvider(request.provider).supporting(Capability.SignUp)

        val result = try {
            provider.signUp(realm = this, request = request)
        } catch (e: AuthError) {
            if (e.code != AuthError.Code.NOT_SUPPORTED || provider !is EmailAndPasswordAuth) throw e

            deps.log.error("Sign-up through '${provider.id}' in realm '${id.value}' is not supported below the provider", e)

            return AuthSignUpResponse(signIn = null, requiresActivation = true)
        }

        // An account that has not proved it owns its address gets NO session. The provider has already
        // issued the activation token and mailed the link — the realm's whole share of activation is
        // withholding the sign-in, because the deep-link URLs are provider configuration.
        if (result.requiresActivation) {
            return AuthSignUpResponse(signIn = null, requiresActivation = true)
        }

        // Best-effort auto sign-in. For org realms the new user may have no org yet (e.g. invite-only),
        // in which case issueSignIn throws noOrganisationAccess — the account exists but can't sign in yet.
        val signInResponse = try {
            // A new account: read after the provider created it
            issueSignIn(result.user, generation = authGenerationOf(UserId(result.user._id)))
        } catch (e: AuthError) {
            deps.log.error("Failed to auto-sign-in after sign-up", e)
            null
        }

        return AuthSignUpResponse(
            signIn = signInResponse,
            requiresActivation = result.requiresActivation,
        )
    }

    /**
     * Activates an account with the token from the activation mail.
     *
     * Deliberately NOT gated on [Capability.SignUp]. Redeeming a token that was already issued is not
     * signing up, and gating it would mean that closing public registration retroactively voids every
     * outstanding activation link — locking out accounts that were created legitimately. A provider
     * that does not issue these tokens refuses on its own: [AuthProvider.activateAccount] defaults to
     * `notSupported()`.
     *
     * The input is checked FIRST, before the provider touches the token, so a refused password or name leaves the
     * link usable and its [AuthActivateAccountResponse.failure] tells nothing about the token. The display name is
     * written only after the activation has won; if [AuthUserAdapter.activate] throws, the account is active and
     * keeps its default name.
     *
     * The page has just chosen the account's first password, so a successful activation signs the user in —
     * best-effort, as after [signUp], and only through a provider that may sign in at all.
     */
    suspend fun activate(request: AuthActivateAccountRequest): AuthActivateAccountResponse {
        val provider = getProvider(request.provider)

        if (!passwordPolicy.matches(request.password)) {
            return AuthActivateAccountResponse(success = false, failure = Failure.WeakPassword)
        }

        val params = AuthUserAdapter.ActivateUserParams.of(request.displayName)
            ?: return AuthActivateAccountResponse(success = false, failure = Failure.InvalidDisplayName)

        val checked = provider.activateAccountChecked(realm = this, request = request)
            ?: return AuthActivateAccountResponse(success = false)
        val activated = checked.user

        val user = try {
            users.activate(activated, params)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            deps.log.error("Account ${activated._id} is activated, but writing its display name failed", e)
            throw e
        }

        // A realm that switched password sign-in off gets no session through the back door.
        if (!provider.supportsSignIn()) return AuthActivateAccountResponse(success = true, signIn = null)

        val signInResponse = try {
            // The generation the activation reached (its own step): a reset after it ends this session as well
            issueSignIn(user, generation = checked.generation)
        } catch (e: AuthError) {
            deps.log.error("Failed to sign in after activation", e)
            null
        }

        return AuthActivateAccountResponse(success = true, signIn = signInResponse)
    }

    /**
     * "I did not sign up": retires a never-activated account — authorized by the mail's cancel token, or by
     * the activation token from the activation page.
     *
     * Ungated on capabilities for the same reason as [activate].
     */
    suspend fun cancelSignUp(request: AuthCancelSignUpRequest): AuthCancelSignUpResponse {
        return getProvider(request.provider).cancelSignUp(realm = this, request = request)
    }

    /**
     * True when a retire has claimed [userId]'s account and not finished yet.
     *
     * No framework path hands such an account a session; refresh still pays this query as defence in depth for
     * custom providers, which sign users in by their own rules.
     */
    suspend fun isBeingRetired(userId: UserId): Boolean =
        deps.storage.authRecords.findLatestRecordBy(AuthRecord.PendingActivation, realm = id, owner = userId)
            ?.value?.claimedBy == AuthRecord.PendingActivation.CLAIMED_BY_RETIRE

    /** True when [marker]'s account has outlived [RealmTokenConfig.pendingAccountLifetime]. */
    fun isExpired(marker: AuthRecord.PendingActivation): Boolean =
        marker.createdAt.plus(tokenConfig.pendingAccountLifetime) <= deps.kronos.instantNow()

    /**
     * Retires the never-activated account [userId]: frees its address for a new sign-up and removes
     * its auth records. The row stays, since other collections may reference it.
     *
     * CLAIM FIRST: the marker is claimed for the retire by an atomic conditional write before anything
     * destructive happens. If an activation took the marker first, the claim fails and NOTHING changes
     * (false). Once claimed, the account stays blocked for every path — sign-in, activation, reset, SSO,
     * re-send, refresh — until the retire finishes, so it can never become active half-retired. A retire that
     * stops part-way (a crash, a realm whose `retire()` fails or renames nothing) leaves the claim in place;
     * the sweep selects `retire`-claimed markers of any age, so the next run finishes the job.
     *
     * An SSO claim that stopped part-way is TAKEN OVER once the account has expired, by a conditional write
     * `sso → retire` (only with [expiredOnly], i.e. the sweep and an expired-only caller); a live SSO claim is
     * left to its SSO sign-in. Refuses an activated account and — with [expiredOnly] — an unclaimed one still
     * inside its lifetime.
     */
    suspend fun retirePendingAccount(userId: UserId, expiredOnly: Boolean = false): Boolean {
        val records = deps.storage.authRecords

        val marker = records.findLatestRecordBy(AuthRecord.PendingActivation, realm = id, owner = userId)
            ?: return false

        val claimed = when (marker.value.claimedBy) {
            // Ours already: a retire that stopped part-way, resumed.
            AuthRecord.PendingActivation.CLAIMED_BY_RETIRE -> marker

            null -> {
                if (expiredOnly && !isExpired(marker.value)) return false

                claimForRetire(marker, expected = null) ?: return false
            }

            // An SSO activation that stopped part-way: taken over once the account has expired, never before.
            AuthRecord.PendingActivation.CLAIMED_BY_SSO -> {
                if (!expiredOnly || !isExpired(marker.value)) return false

                claimForRetire(marker, expected = AuthRecord.PendingActivation.CLAIMED_BY_SSO) ?: return false
            }

            else -> {
                // Nothing this framework writes: refused everywhere, so say so rather than skip it silently.
                deps.log.error("Pending account $userId in realm $id has an unknown claim '${marker.value.claimedBy}'")
                return false
            }
        }

        // From here the account is ours: credentials and tokens go (the generation stays), then the address.
        records.removeAllOfOwner(realm = id, owner = userId, except = AuthRecord.PendingActivation)
        // The sessions are among them; the generation steps AFTER the removal, so no session created meanwhile follows.
        // A failed step still ends the sessions that exist now.
        val stepped = runCatching { bumpAuthGeneration(userId, password = null) }
        endSessionsOf(userId, keep = null, generation = stepped.getOrNull())
        stepped.getOrThrow()

        // The round trip guards Monko's key-only findById, which could resolve another realm's row.
        val user = users.loadById(userId)?.takeIf { it._id == userId.value }

        if (user != null) {
            val original = user.value.email

            if (!AccountRetirement.isRetired(original)) {
                try {
                    users.retire(user, AccountRetirement.of(userId))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    // Throwable: `AuthError` (as the adapter KDoc advises) and `TODO()` are not Exceptions.
                    deps.log.error("Retiring $userId in realm $id failed; it stays claimed for the next sweep", e)
                    return false
                }

                // A realm whose retire() renamed nothing would leave the address taken forever. The claim
                // stays, so the account stays blocked and the next sweep tries again.
                if (users.loadByEmail(original)?._id == userId.value) {
                    deps.log.error("Retiring $userId in realm $id did not free its address; it stays claimed")
                    return false
                }
            }
        }

        // LAST: the claimed marker is what makes every step above safe to repeat.
        records.removeById(claimed._id)

        deps.log.info("SECURITY: retired never-activated account $userId in realm $id")

        return true
    }

    /**
     * Claims [marker] for a retire while its stored claim is still [expected]; on losing, resumes only if
     * another retire holds it now. Null when this retire must not proceed (nothing has changed).
     */
    private suspend fun claimForRetire(
        marker: Stored<AuthRecord.PendingActivation>,
        expected: String?,
    ): Stored<AuthRecord.PendingActivation>? {
        val records = deps.storage.authRecords

        return records.replaceIfClaimedBy(
            marker.modify { it.copy(claimedBy = AuthRecord.PendingActivation.CLAIMED_BY_RETIRE) },
            expected = expected,
        )
            ?: records.findLatestRecordBy(AuthRecord.PendingActivation, realm = id, owner = marker.value.ownerId)
                ?.takeIf { it.value.claimedBy == AuthRecord.PendingActivation.CLAIMED_BY_RETIRE }
    }

    /**
     * Retires every pending account of this realm that outlived its lifetime — and finishes every retire that
     * stopped part-way, whatever its age — in pages of [pageSize]; returns how many.
     *
     * Pages forward by `createdAt`, and an account that fails is logged and passed, so one that can never
     * be retired cannot hold up the rest; it is tried again by the next run.
     */
    suspend fun retireExpiredPendingAccounts(pageSize: Int = 100): Int {
        val before = deps.kronos.instantNow().minus(tokenConfig.pendingAccountLifetime)
        var after: MpInstant? = null
        var retired = 0

        while (true) {
            val page = deps.storage.authRecords.findCreatedBefore(
                AuthRecord.PendingActivation,
                realm = id,
                before = before,
                orClaimedBy = AuthRecord.PendingActivation.CLAIMED_BY_RETIRE,
                after = after,
                limit = pageSize,
            )

            page.forEach { marker ->
                try {
                    if (retirePendingAccount(marker.value.ownerId, expiredOnly = true)) retired++
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    deps.log.error("Retiring expired ${marker.value.ownerId} in realm $id failed", e)
                }
            }

            // Strictly after the page's newest: a marker sharing that exact millisecond waits for the next run.
            if (page.size < pageSize) return retired
            val newest = page.last().value.createdAt
            // A store that ignored the cursor would hand back the same page forever.
            if (after != null && newest <= after) return retired
            after = newest
        }
    }

    /**
     * The SSO policy for an existing account, shared by every SSO provider: call it with the account the
     * provider's address resolved to. A provider that creates an account instead asks [isEmailVerified] itself.
     *
     * - a retired account, or one being retired → [AuthError.invalidCredentials];
     * - not pending → [user] when [isEmailVerified], else [AuthError.invalidCredentials]: an address the provider
     *   did not verify never reaches an existing account (ULTRA-00118);
     * - pending but EXPIRED → retired here, and null: the address is free, so a sign-up may create a
     *   fresh account (a sign-in has nothing to sign into);
     * - pending and verified → activated, CLAIM FIRST: the marker is claimed for SSO by an atomic conditional
     *   write (losing to a retire changes nothing), then any password is deleted — an account signed up before
     *   email first still holds its sign-up password, possibly chosen by whoever pre-registered the address, and
     *   it must never start working — and the marker goes last. The account is SSO-only until its owner sets a
     *   password through a reset. A claim that stops part-way is
     *   finished by the next verified SSO sign-in — or, once the account has expired, taken over and retired by
     *   the sweep; the final marker delete is conditional on this SSO's claim, so a takeover is never undone and
     *   hands out no session;
     * - pending and not verified → [AuthError.invalidCredentials].
     */
    suspend fun resolveSsoAccount(
        user: Stored<USER>,
        provider: String,
        isEmailVerified: suspend () -> Boolean,
    ): Stored<USER>? {
        if (AccountRetirement.isRetired(user.value.email)) throw AuthError.invalidCredentials()

        val records = deps.storage.authRecords
        val owner = UserId(user._id)

        val marker = records.findLatestRecordBy(AuthRecord.PendingActivation, realm = id, owner = owner)

        if (marker == null) {
            if (!isEmailVerified()) throw AuthError.invalidCredentials()

            // No marker: active, or retired a moment ago. A retire renames the row BEFORE it removes its claimed
            // marker, so the row read now tells which; [user] was loaded before the marker read and may be stale
            // (ULTRA-00288). The round trip on the id guards Monko's key-only findById, as in the retire. The address
            // must still be the one the provider verified: a retire's rename, or a change meanwhile, is refused.
            return users.loadById(owner)
                ?.takeIf {
                    it._id == user._id && it.value.email == user.value.email && !AccountRetirement.isRetired(it.value.email)
                }
                ?: throw AuthError.invalidCredentials()
        }

        when (marker.value.claimedBy) {
            null, AuthRecord.PendingActivation.CLAIMED_BY_SSO -> Unit
            else -> throw AuthError.invalidCredentials()
        }

        if (marker.value.claimedBy == null && isExpired(marker.value)) {
            return when (retirePendingAccount(owner, expiredOnly = true)) {
                true -> null
                false -> throw AuthError.invalidCredentials()
            }
        }

        if (!isEmailVerified()) throw AuthError.invalidCredentials()

        val claimed = when (marker.value.claimedBy) {
            AuthRecord.PendingActivation.CLAIMED_BY_SSO -> marker

            else -> records.replaceIfUnclaimed(
                marker.modify { it.copy(claimedBy = AuthRecord.PendingActivation.CLAIMED_BY_SSO) }
            )
                ?: records.findLatestRecordBy(AuthRecord.PendingActivation, realm = id, owner = owner)
                    ?.takeIf { it.value.claimedBy == AuthRecord.PendingActivation.CLAIMED_BY_SSO }
                // A retire (or an activation) got there first: nothing has been touched.
                ?: throw AuthError.invalidCredentials()
        }

        records.removeAllByOwner(type = AuthRecord.Password, realm = id, owner = owner)
        records.removeAllByOwner(type = AuthRecord.EmailVerificationToken, realm = id, owner = owner)
        records.removeAllByOwner(type = AuthRecord.SignUpCancelToken, realm = id, owner = owner)

        // LAST, and only while the claim is still SSO's: if the sweep took an expired claim over meanwhile, the
        // account is being retired — no session.
        if (!records.removeIfClaimedBy(claimed._id, expected = AuthRecord.PendingActivation.CLAIMED_BY_SSO)) {
            throw AuthError.invalidCredentials()
        }

        // Owner notices continue the pending account's re-send schedule (ULTRA-00051); best effort, insert only
        try {
            records.insertSignUpAttemptNotice(AuthRecord.SignUpAttemptNotice.continuing(claimed.value))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Error) {
            throw e
        } catch (e: Throwable) {
            // Throwable: Karango's failures are no Exceptions
            deps.log.warning("Seeding the sign-up-attempt notice of $owner failed: ${e.message}")
        }

        deps.log.warning(
            "SECURITY: pending account $owner in realm $id activated by '$provider' with a verified address; " +
                    "any password it held was removed"
        )

        return user
    }

    /**
     * Sets a new password for the given user.
     */
    suspend fun setPassword(request: AuthSetPasswordRequest): AuthSetPasswordResponse {
        return getProvider(request.provider)
            .setPassword(realm = this, request = request)
    }

    /**
     * Initiates a password reset.
     */
    suspend fun recoverAccountInitPasswordReset(
        request: AuthRecoverAccountRequest.InitPasswordReset,
    ): AuthRecoverAccountResponse.InitPasswordReset {
        return getProvider(request.provider)
            .recoverAccountInitPasswordReset(realm = this, request = request)
    }

    /**
     * Validates the password reset token.
     */
    suspend fun recoverAccountValidatePasswordResetToken(
        request: AuthRecoverAccountRequest.ValidatePasswordResetToken,
    ): AuthRecoverAccountResponse.ValidatePasswordResetToken {
        return getProvider(request.provider)
            .recoverAccountValidatePasswordResetToken(realm = this, request = request)
    }

    /**
     * Resets the password with the given token.
     */
    suspend fun recoverAccountSetPasswordWithToken(
        request: AuthRecoverAccountRequest.SetPasswordWithToken,
    ): AuthRecoverAccountResponse.SetPasswordWithToken {
        return getProvider(request.provider)
            .recoverAccountSetPasswordWithToken(realm = this, request = request)
    }

    /**
     * Refreshes the token for the user with the given [userId].
     * Loads the user, generates a new JWT, and returns a full sign-in response.
     *
     * With sessions on, [sessionId] must name a live session of [userId] in this realm, read from the database (never
     * the cache): a revoked or expired session cannot refresh, which is what keeps a refresh from laundering a token
     * after a key compromise. The new token carries the row's CURRENT permission version (read before the
     * memberships are re-derived), and the row is extended to now plus [RealmTokenConfig.sessionLifetime], never past
     * its sign-in plus [RealmTokenConfig.sessionMaxLifetime].
     *
     * [expectedUserType] is validated against the newly generated token to prevent
     * cross-realm token refresh attacks (a user from realm A requesting a token from realm B).
     */
    suspend fun refreshToken(
        userId: UserId,
        expectedUserType: String?,
        currentOrgId: OrgId?,
        sessionId: String? = null,
    ): AuthSignInResponse {
        val now = deps.kronos.instantNow()

        val session = if (sessions.isEnabled) {
            val row = sessionId
                ?.let { sessions.getFresh(id, it) }
                ?.takeIf { it.value.ownerId == userId }
                ?: throw AuthError.sessionEnded()

            val cap = tokenConfig.sessionMaxLifetime?.let { row.value.createdAt.plus(it) }

            if (cap != null && cap <= now) throw AuthError.sessionEnded()

            if (sessions.generationOfFresh(id, userId)?.ends(row.value) == true) throw AuthError.sessionEnded()

            row
        } else {
            null
        }

        val user = users.loadById(userId)
            // A retired account (renamed, credentials gone) is gone for every purpose, including a session —
            // and so is one a retire has claimed but not finished.
            ?.takeUnless { AccountRetirement.isRetired(it.value.email) }
            ?.takeUnless { isBeingRetired(UserId(it._id)) }
            ?: throw AuthError.userNotFound(userId.value)

        // An [OrgPolicy.Required] realm has NO valid org-less session: `signIn` and `selectOrg` can
        // never produce one. So a refresh that arrives without a usable org id must force a re-login
        // rather than mint a fresh org-less token — otherwise the caller silently ends up with a
        // valid 1h session in which every org-scoped route 404s, refreshable indefinitely and never
        // self-healing. This is reachable whenever the incoming `org` claim does not parse (e.g. a
        // token minted before the org id became a collection-qualified `_id`).
        if (orgPolicy is OrgPolicy.Required && currentOrgId == null) {
            throw AuthError.noOrganisationAccess()
        }

        // Re-derive the session's org slice from the DB (picks up membership/plan changes). Refresh
        // keeps the SAME org — it never changes which org is active.
        val memberships = if (currentOrgId != null) getMemberships(user) else emptySet()
        val selected = currentOrgId?.let {
            resolveSelectedOrg(it, memberships) ?: throw AuthError.noOrganisationAccess()
        }
        val org = currentOrgId?.let { oid -> getAccessibleOrgs(memberships).firstOrNull { it.id == oid } }

        val claims = if (session != null && sessionId != null) {
            SessionClaims(sessionId = sessionId, version = session.value.permissionVersion, realm = id)
        } else {
            null
        }

        val (response, payload) = successWithPayload(user, selected, org, claims)

        // Validate that the refreshed token's user type matches the original JWT's user type.
        // This prevents cross-realm escalation when realms share a user store with overlapping IDs.
        if (expectedUserType != null) {
            val newToken = deps.jwtGenerator.extractUserData(payload)

            if (newToken.type != expectedUserType) {
                throw AuthError(AuthError.Code.INVALID_CREDENTIALS, "Token refresh denied")
            }
        }

        // Sliding: the session lives on for sessionLifetime from now, never past its cap
        if (session != null) {
            val cap = tokenConfig.sessionMaxLifetime?.let { session.value.createdAt.plus(it) }
            val next = now.plus(tokenConfig.sessionLifetime).let { if (cap != null && cap < it) cap else it }

            // Gone meanwhile (revoked, expired): the token minted above is not handed out
            if (!sessions.extend(session, next.toEpochSeconds())) throw AuthError.sessionEnded()
        }

        return response
    }

    /**
     * Resolves the org-aware sign-in response for a just-authenticated [user] (the 0/1/n flow).
     *
     * - [OrgPolicy.None] → immediate success (org-less session).
     * - [OrgPolicy.Required]: 0 accessible orgs → [AuthError.noOrganisationAccess]; 1 → auto-select;
     *   many → [AuthSignInResponse.OrgSelectionRequired] backed by a single-use selection token.
     *
     * [generation]: the user's auth generation ([authGenerationOf]) read BEFORE the caller checked the credential; a
     * password change or reset after that read refuses the session.
     */
    suspend fun issueSignIn(user: Stored<USER>, generation: Long): AuthSignInResponse {
        val session = createSession(user, generation)

        return withSession(user, session) { resolveSignIn(user, session, generation) }
    }

    /** [issueSignIn] for the created [session]; a selection token carries [generation] on to `selectOrg`. */
    private suspend fun resolveSignIn(
        user: Stored<USER>,
        session: SessionClaims?,
        generation: Long,
    ): AuthSignInResponse {
        return when (orgPolicy) {
            is OrgPolicy.None -> successFor(user, selectedOrg = null, org = null, session = session)

            is OrgPolicy.Required -> {
                val memberships = getMemberships(user)
                val orgs = getAccessibleOrgs(memberships)

                when (orgs.size) {
                    0 -> throw AuthError.noOrganisationAccess()

                    1 -> {
                        val ref = orgs.single()
                        val selected = resolveSelectedOrg(ref.id, memberships)
                            ?: throw AuthError.noOrganisationAccess()
                        successFor(user, selected, ref, session)
                    }

                    else -> {
                        val token = deps.random.getTokenAsBase64(tokenConfig.randomTokenByteLength)

                        deps.storage.authRecords.create {
                            AuthRecord.OrgSelectionToken(
                                realm = id,
                                ownerId = UserId(user._id),
                                tokenHash = TokenHash.of(token),
                                expiresAt = deps.kronos.instantNow()
                                    .plus(tokenConfig.orgSelectionTokenLifetime).toEpochSeconds(),
                                generation = generation,
                            )
                        }

                        AuthSignInResponse.OrgSelectionRequired(
                            realm = asApiModel(),
                            selectionToken = token,
                            organisations = orgs,
                        )
                    }
                }
            }
        }
    }

    /**
     * Completes an org-selection sign-in: validates + consumes the single-use [selectionToken] and
     * issues a session for the chosen [orgId].
     */
    suspend fun selectOrg(selectionToken: String, orgId: OrgId): AuthSignInResponse {
        val record = deps.storage.authRecords
            .findByRawToken(AuthRecord.OrgSelectionToken, realm = id, raw = selectionToken)
            ?: throw AuthError.noOrganisationAccess()

        // Single-use: only the request whose delete removed the token goes on. Two that found it (a double submit, a
        // stolen token raced against its owner) both delete, and the one that removed nothing is refused (ULTRA-00295).
        // At least one: on Monko a remove also takes the record's legacy copies (ULTRA-00376)
        if (deps.storage.authRecords.removeById(record._id).count < 1L) {
            throw AuthError.noOrganisationAccess()
        }

        val user = users.loadById(record.value().ownerId)
            ?: throw AuthError.noOrganisationAccess()

        // The generation the sign-in that issued the token read before its check (a token from before the field: 0)
        val session = createSession(user, generation = record.value().generation ?: 0L)

        return withSession(user, session) {
            val memberships = getMemberships(user)
            val selected = resolveSelectedOrg(orgId, memberships)
                ?: throw AuthError.noOrganisationAccess()
            val ref = getAccessibleOrgs(memberships).firstOrNull { it.id == orgId }
                ?: throw AuthError.noOrganisationAccess()

            successFor(user, selected, ref, session)
        }
    }

    /**
     * Builds a [AuthSignInResponse.Success] for the given [user] and [selectedOrg].
     */
    private suspend fun successFor(
        user: Stored<USER>,
        selectedOrg: SelectedOrg?,
        org: AuthOrgRef?,
        session: SessionClaims?,
    ): AuthSignInResponse.Success = successWithPayload(user, selectedOrg, org, session).first

    /**
     * As [successFor], but also returns the minted token's verified payload.
     *
     * Exists so [refreshToken] can inspect the new token's claims without verifying it a second time.
     */
    private suspend fun successWithPayload(
        user: Stored<USER>,
        selectedOrg: SelectedOrg?,
        org: AuthOrgRef?,
        session: SessionClaims?,
    ): Pair<AuthSignInResponse.Success, JwtPayload> {

        // The realm builds the token; the session claims are added to it here, for every realm alike.
        val token = generateJwt(user, selectedOrg).let { token ->
            if (session == null) return@let token

            try {
                deps.jwtGenerator.addClaims(token, session.toClaims())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // A realm whose generateJwt already sets a funktor session claim, or whose token does not verify
                deps.log.error("Could not add the session claims to the token of realm $id", e)
                throw AuthError(AuthError.Code.SESSION_NOT_ESTABLISHED)
            }
        }

        // Verify our own freshly minted token, and read the response's permissions, expiry and user id
        // back out of it. That is the point: the client is told exactly what the token carries, so the
        // two cannot disagree. Threading them out of `generateJwt` instead would create a second source.
        // Wrapped: `verify` raises JwtVerificationException, which is NOT an AuthError, so it would
        // escape AuthLoginApi's `catch (e: AuthError)` and surface as a 500 -- on the activation path that
        // happens AFTER the password is set and the PendingActivation marker removed, so the user is told
        // nothing worked although the account is active. Same failure shape AuthRealm already defends
        // against for sendAuthEmail. Reachable via a JwtGenerator clock ahead of the realm's Kronos.
        val payload = try {
            deps.jwtGenerator.verify(token)
        } catch (e: JwtVerificationException) {
            deps.log.error("The realm minted a token its own verifier rejected", e)
            throw AuthError(AuthError.Code.SESSION_NOT_ESTABLISHED)
        }

        val success = AuthSignInResponse.Success(
            session = AuthSignInResponse.Session.Bearer(token),
            permissions = deps.jwtGenerator.extractPermissions(payload),
            expiresAt = payload.expiresAt?.let { MpInstant.fromEpochSeconds(it) },
            // extractUserData, not `sub` directly: this is the function the SERVER resolves identity
            // with (it prefers the userNs id claim and only falls back to `sub`), so the response
            // states the identity the request path will actually authorize as.
            userId = deps.jwtGenerator.extractUserData(payload).id.takeIf { it != UserRecord.ANONYMOUS_ID },
            realm = asApiModel(),
            user = users.serialize(user),
            org = org,
        )

        return success to payload
    }

    /**
     * Converts the realm to an api model.
     */
    fun asApiModel(): AuthRealmModel = AuthRealmModel(
        id = id,
        providers = providers.map { it.asApiModel() },
        passwordPolicy = passwordPolicy,
    )

    /**
     * Gets a provider by its id or throws an [AuthError] if not found.
     */
    fun getProvider(id: String): AuthProvider {
        return providers.firstOrNull { it.id == id }
            ?: throw AuthError.providerNotFound(provider = id)
    }

    /**
     * Checks if the provider has the given [capability] or throws an [AuthError] if capability is not supported.
     */
    fun AuthProvider.supporting(capability: Capability): AuthProvider {
        return takeIf { hasCapability(capability) }
            ?: throw AuthError.providerDoesNotSupportAction(
                provider = id,
                action = capability.name,
            )
    }
}

/**
 * After a password write or step of [userId] that failed or timed out and may still land; [from] is the generation read
 * before the write. Ends every session but [keep] below the generation read now, at least below [from] + 1: all a
 * landing step would end, while a later winner's sessions (a reset meanwhile) survive. Every session but [keep] when
 * that read fails, times out or names no password (then the newest record counts, and the write alone switched).
 *
 * [keep] is never re-stamped: its step may never land, and a re-stamp would carry it past the next step. Should the
 * step land late, the generation record's own `keep` spares it for that one step.
 */
internal suspend fun AuthRealm<*>.endSessionsAfterFailedSwitch(userId: UserId, keep: String?, from: Long) {
    // Through the realm's cached store: ending a row forgets it here at once
    val store = sessions
    if (!store.isEnabled) return

    val timeout = tokenConfig.sessionWriteTimeout

    withContext(NonCancellable) {
        val generation = try {
            withTimeoutOrNull(timeout) {
                deps.storage.authRecords.generationOf(realm = id, owner = userId)
                    ?.takeIf { it.password != null }
                    ?.let { maxOf(it.generation, from + 1) }
            }
        } catch (_: Throwable) {
            null
        }

        withTimeoutOrNull(timeout) {
            if (generation == null) {
                store.revokeAllForUser(id, userId, except = keep)
            } else {
                store.revokeBelow(id, userId, generation, except = keep)
            }
        } ?: error("Ending the sessions of $userId in realm $id took longer than $timeout")
    }
}

/** A value that may be null, told apart from the null of a timeout. */
internal class Done<T>(val value: T)

/** Runs [write] within [timeout]: its answer in a [Done], or null past the timeout. */
internal suspend fun <T> withinTimeout(timeout: Duration, write: suspend () -> T): Done<T>? =
    withTimeoutOrNull(timeout) { Done(write()) }

/** What an auth mail must not swallow: a cancellation, a JVM in trouble, a test's assertion. */
internal fun Throwable.escapesAuthMail(): Boolean =
    this is CancellationException || this is VirtualMachineError || this is AssertionError
