package io.peekandpoke.funktor.auth.provider

import io.peekandpoke.funktor.auth.AccountRetirement
import io.peekandpoke.funktor.auth.AuthCallContext
import io.peekandpoke.funktor.auth.AuthError
import io.peekandpoke.funktor.auth.AuthEscapes
import io.peekandpoke.funktor.auth.AuthFrontendRoutes
import io.peekandpoke.funktor.auth.AuthRandom
import io.peekandpoke.funktor.auth.AuthRealm
import io.peekandpoke.funktor.auth.AuthRecordStorage
import io.peekandpoke.funktor.auth.AuthSystem
import io.peekandpoke.funktor.auth.AuthUserAdapter
import io.peekandpoke.funktor.auth.domain.AuthRecord
import io.peekandpoke.funktor.auth.domain.TokenHash
import io.peekandpoke.funktor.auth.emails.AuthMailJob
import io.peekandpoke.funktor.auth.emails.AuthMailQueue
import io.peekandpoke.funktor.auth.endSessionsAfterFailedSwitch
import io.peekandpoke.funktor.auth.model.AuthActivateAccountRequest
import io.peekandpoke.funktor.auth.model.AuthCancelSignUpRequest
import io.peekandpoke.funktor.auth.model.AuthCancelSignUpResponse
import io.peekandpoke.funktor.auth.model.AuthProviderModel
import io.peekandpoke.funktor.auth.model.AuthRecoverAccountRequest
import io.peekandpoke.funktor.auth.model.AuthRecoverAccountResponse
import io.peekandpoke.funktor.auth.model.AuthSetPasswordRequest
import io.peekandpoke.funktor.auth.model.AuthSetPasswordResponse
import io.peekandpoke.funktor.auth.model.AuthSignInRequest
import io.peekandpoke.funktor.auth.model.AuthSignUpRequest
import io.peekandpoke.funktor.auth.model.AuthUser
import io.peekandpoke.funktor.auth.model.PasswordPolicy
import io.peekandpoke.funktor.auth.model.RealmId
import io.peekandpoke.funktor.auth.withinTimeout
import io.peekandpoke.funktor.messaging.api.EmailResult
import io.peekandpoke.ultra.datetime.Kronos
import io.peekandpoke.ultra.datetime.MpInstant
import io.peekandpoke.ultra.log.Log
import io.peekandpoke.ultra.log.LogLevel
import io.peekandpoke.ultra.remote.buildUri
import io.peekandpoke.ultra.security.password.PasswordHasher
import io.peekandpoke.ultra.security.user.EmailAddress
import io.peekandpoke.ultra.security.user.UserId
import io.peekandpoke.ultra.vault.Stored
import io.peekandpoke.ultra.vault.value
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.buildJsonObject
import java.util.UUID
import java.util.WeakHashMap
import kotlin.coroutines.cancellation.CancellationException

/**
 * Authentication provider for handling email and password-based authentication.
 *
 * This class provides methods for user login and user account updates, such as
 * changing passwords. It validates the user's credentials against the stored
 * records while adhering to the realm's password policy.
 */
class EmailAndPasswordAuth(
    override val capabilities: Set<AuthProviderModel.Capability> = setOf(AuthProviderModel.Capability.SignIn),
    private val frontendUrls: FrontendUrls,
    private val log: Log,
    services: Lazy<Services>,
) : AuthProvider {

    companion object {
        const val ID = "email-password"

        /** The `SECURITY:` log ending when a password may be written but the user's sessions may still be alive. */
        private const val SESSIONS_NOT_ENDED = "may NOT have been ended (operator action: end them)"

        /** What the dummy hash of an unknown address hashes: random per process, so nobody can know it. */
        private val DUMMY_PASSWORD: String = UUID.randomUUID().toString()

        /** One dummy hash per hasher instance; weak, so a test's short-lived hasher does not stay. */
        private val dummyHashes = WeakHashMap<PasswordHasher, String>()
    }

    /**
     * Factory for creating instances of the EmailAndPasswordAuth provider.
     *
     * This factory allows the configuration of authentication providers with a default
     * or custom identifier. It streamlines the process of instantiating the provider
     * with the required dependencies.
     *
     * @param deps Lazily loaded dependencies required for creating instances of the provider.
     */
    class Factory(
        private val deps: Lazy<AuthSystem.Deps>,
        private val log: Log,
        private val mailQueue: Lazy<AuthMailQueue>,
    ) {
        operator fun invoke(
            frontendUrls: FrontendUrls,
            capabilities: Set<AuthProviderModel.Capability> = setOf(AuthProviderModel.Capability.SignIn),
            services: Lazy<Services> = lazy { Services(deps.value, mailQueue.value) },
        ) = EmailAndPasswordAuth(
            services = services,
            log = log,
            capabilities = capabilities,
            frontendUrls = frontendUrls,
        )
    }

    /** Interface for providing dependencies to the [EmailAndPasswordAuth] provider. */
    interface Services {
        companion object {
            /** The default services; auth mails go into [mailQueue] (ULTRA-00391). */
            operator fun invoke(deps: AuthSystem.Deps, mailQueue: AuthMailQueue): Services = DefaultServices(
                kronos = lazy { deps.kronos },
                authRandom = lazy { deps.random },
                authRecordStorage = lazy { deps.storage.authRecords },
                passwordHasher = lazy { deps.passwordHasher },
                mailQueue = lazy { mailQueue },
            )
        }

        /** Get the current instant */
        fun instantNow(): MpInstant

        /** Generate a random base64-encoded token with the given length in bytes */
        fun generateRandomBase64Token(length: Int): String

        /** Hash the given plaintext password */
        fun hashPassword(password: String): String

        /** Check if the given plaintext password matches the given hash */
        fun checkPassword(plaintext: String, hash: String): Boolean

        /** True when [hash] is not what the hasher makes today, so a proven password should be hashed again */
        fun passwordNeedsRehash(hash: String): Boolean

        /**
         * A hash of a password nobody knows, made by the configured hasher: a check against it costs what a real
         * check costs, which is what an unknown address must cost at sign-in. Make it once per hasher, not per call:
         * a hash on every call would make the unknown address the slow one. The default `Services` caches per hasher
         * INSTANCE, so a `PasswordHasher` built per request defeats the cache.
         */
        fun dummyPasswordHash(): String

        /** Replace the password record [record] in place while it still exists; false when it is gone */
        suspend fun replacePasswordRecord(record: Stored<AuthRecord.Password>): Boolean

        /** Create a new auth record of the given type */
        suspend fun <T : AuthRecord> createAuthRecord(record: () -> T): Stored<T>

        /**
         * The current password record of [owner] in [realm]: the one the user's auth generation names (none when it is
         * gone), else the newest; see `AuthRecordStorage.findCurrentPassword`.
         */
        suspend fun findLatestPasswordRecord(realm: RealmId, owner: UserId): Stored<AuthRecord.Password>?

        /** Find the password recovery token for the given [realm] and [token] */
        suspend fun findPasswordRecoveryToken(realm: RealmId, token: String): Stored<AuthRecord.PasswordRecoveryToken>?

        /** Find the email verification token for the given [realm] and [token] */
        suspend fun findEmailVerificationToken(
            realm: RealmId, token: String,
        ): Stored<AuthRecord.EmailVerificationToken>?

        /** Remove every email verification token for [realm] / [owner], except [exceptId] */
        suspend fun removeEmailVerificationTokens(realm: RealmId, owner: UserId, exceptId: String? = null)

        /** Let every live email verification token of [realm] / [owner] except [exceptId] expire by [notAfter] at the latest */
        suspend fun capEmailVerificationTokens(realm: RealmId, owner: UserId, exceptId: String, notAfter: MpInstant)

        /**
         * Remove every password record of [realm] / [owner], except [exceptId]. Deprecated: it would also remove the
         * record the user's auth generation names, a later winner's current password; nothing calls it any more.
         */
        @Deprecated("It may remove the current password; use removePasswordRecordsAmong")
        suspend fun removePasswordRecords(realm: RealmId, owner: UserId, exceptId: String? = null)

        /** The ids of the password records of [realm] / [owner]: read before a write, for [removePasswordRecordsAmong]. */
        suspend fun findPasswordRecordIds(realm: RealmId, owner: UserId): List<String>

        /**
         * Remove the password records [earlier] of [realm] / [owner] (listed before the own record was written), never
         * the one the user's auth generation names now: the clean-up after a pending account was won, which must not
         * take a later winner's. Clock-free: a record written after the listing is not among [earlier].
         *
         * A read, then the deletes: a step landing in between that names one of [earlier] leaves the user without a
         * password (fails safe: a reset sets one).
         */
        suspend fun removePasswordRecordsAmong(realm: RealmId, owner: UserId, earlier: Collection<String>)

        /** Find the pending-activation marker for [realm] / [owner], or null when activated */
        suspend fun findPendingActivation(realm: RealmId, owner: UserId): Stored<AuthRecord.PendingActivation>?

        /** The sign-up-attempt notice record of [owner] in [realm], or null before the first notice */
        suspend fun findSignUpAttemptNotice(realm: RealmId, owner: UserId): Stored<AuthRecord.SignUpAttemptNotice>?

        /** Insert the first notice record of its owner; false when one exists (another notice won) */
        suspend fun insertSignUpAttemptNotice(record: AuthRecord.SignUpAttemptNotice): Boolean

        /** Replace the notice record [read] with [next] only while unchanged since; null otherwise */
        suspend fun replaceSignUpAttemptNotice(
            read: Stored<AuthRecord.SignUpAttemptNotice>,
            next: Stored<AuthRecord.SignUpAttemptNotice>,
        ): Stored<AuthRecord.SignUpAttemptNotice>?

        /** Replace the pending-activation marker [read] with [next] only while it is unclaimed and unchanged since; null otherwise */
        suspend fun replacePendingActivation(
            read: Stored<AuthRecord.PendingActivation>,
            next: Stored<AuthRecord.PendingActivation>,
        ): Stored<AuthRecord.PendingActivation>?

        /** Remove the pending-activation marker [id] only while it is unclaimed — i.e. activate; true when THIS call did */
        suspend fun removePendingActivationIfUnclaimed(id: String): Boolean

        /** Find the sign-up cancel token for [realm] and [token] */
        suspend fun findSignUpCancelToken(realm: RealmId, token: String): Stored<AuthRecord.SignUpCancelToken>?

        /** Remove every sign-up cancel token of [realm] / [owner] */
        suspend fun removeSignUpCancelTokens(realm: RealmId, owner: UserId)

        /** Keep [exceptId] and the newest of the other sign-up cancel tokens of [realm] / [owner], [keep] in all */
        suspend fun trimSignUpCancelTokens(realm: RealmId, owner: UserId, exceptId: String, keep: Int)

        /** Remove an auth record by its [id]; true when THIS call removed it */
        suspend fun removeAuthRecord(id: String): Boolean

        /** Queue an auth mail: it is sent off the request path (ULTRA-00391) */
        suspend fun queueAuthMail(job: AuthMailJob)
    }

    /** Default implementation of the [Services] interface. */
    private class DefaultServices(
        kronos: Lazy<Kronos>,
        authRandom: Lazy<AuthRandom>,
        authRecordStorage: Lazy<AuthRecordStorage>,
        passwordHasher: Lazy<PasswordHasher>,
        mailQueue: Lazy<AuthMailQueue>,
    ) : Services {
        private val kronos by kronos
        private val authRandom by authRandom
        private val authRecordStorage by authRecordStorage
        private val passwordHasher by passwordHasher
        private val mailQueue by mailQueue

        /** @{inheritDoc} */
        override fun instantNow(): MpInstant {
            return kronos.instantNow()
        }

        /** @{inheritDoc} */
        override fun generateRandomBase64Token(length: Int): String {
            return authRandom.getTokenAsBase64(length)
        }

        /** @{inheritDoc} */
        override fun hashPassword(password: String): String {
            return passwordHasher.hashAsString(password)
        }

        /** @{inheritDoc} */
        override fun checkPassword(plaintext: String, hash: String): Boolean {
            return passwordHasher.check(plaintext, hash)
        }

        /** @{inheritDoc} */
        override fun passwordNeedsRehash(hash: String): Boolean {
            return passwordHasher.needsRehash(hash)
        }

        /** Made once per hasher instance: services and realms are built per request, the hasher is not. */
        override fun dummyPasswordHash(): String = synchronized(dummyHashes) {
            dummyHashes.getOrPut(passwordHasher) { passwordHasher.hashAsString(DUMMY_PASSWORD) }
        }

        /** @{inheritDoc} */
        override suspend fun replacePasswordRecord(record: Stored<AuthRecord.Password>): Boolean {
            return authRecordStorage.replaceIfUnclaimed(record) != null
        }

        /** @{inheritDoc} */
        override suspend fun findLatestPasswordRecord(realm: RealmId, owner: UserId): Stored<AuthRecord.Password>? {
            return authRecordStorage.findCurrentPassword(realm = realm, owner = owner)
        }

        /** @{inheritDoc} */
        override suspend fun <T : AuthRecord> createAuthRecord(record: () -> T): Stored<T> {
            return authRecordStorage.create { record() }
        }

        /** @{inheritDoc} */
        override suspend fun findPasswordRecoveryToken(
            realm: RealmId,
            token: String,
        ): Stored<AuthRecord.PasswordRecoveryToken>? {
            return authRecordStorage
                .findByRawToken(type = AuthRecord.PasswordRecoveryToken, realm = realm, raw = token)
        }

        /** @{inheritDoc} */
        override suspend fun findEmailVerificationToken(
            realm: RealmId,
            token: String,
        ): Stored<AuthRecord.EmailVerificationToken>? {
            return authRecordStorage
                .findByRawToken(type = AuthRecord.EmailVerificationToken, realm = realm, raw = token)
        }

        /** @{inheritDoc} */
        override suspend fun removeEmailVerificationTokens(realm: RealmId, owner: UserId, exceptId: String?) {
            authRecordStorage.removeAllByOwner(
                type = AuthRecord.EmailVerificationToken, realm = realm, owner = owner, exceptId = exceptId,
            )
        }

        /** @{inheritDoc} */
        override suspend fun capEmailVerificationTokens(
            realm: RealmId, owner: UserId, exceptId: String, notAfter: MpInstant,
        ) {
            val cap = notAfter.toEpochSeconds()

            authRecordStorage
                .findAllByOwner(type = AuthRecord.EmailVerificationToken, realm = realm, owner = owner)
                .filter { it._id != exceptId && it.value.expiresAt > cap }
                // A replace, never a save: a link an activation removed meanwhile must stay removed.
                .forEach { authRecordStorage.replaceIfUnclaimed(it.modify { token -> token.copy(expiresAt = cap) }) }
        }

        /** @{inheritDoc} */
        @Deprecated("It may remove the current password; use removePasswordRecordsAmong")
        override suspend fun removePasswordRecords(realm: RealmId, owner: UserId, exceptId: String?) {
            authRecordStorage.removeAllByOwner(
                type = AuthRecord.Password, realm = realm, owner = owner, exceptId = exceptId,
            )
        }

        /** @{inheritDoc} */
        override suspend fun findPasswordRecordIds(realm: RealmId, owner: UserId): List<String> =
            authRecordStorage.findAllByOwner(type = AuthRecord.Password, realm = realm, owner = owner).map { it._id }

        /** @{inheritDoc} */
        override suspend fun removePasswordRecordsAmong(realm: RealmId, owner: UserId, earlier: Collection<String>) {
            // Read AFTER the own step: a later winner's record is named here, or was written after the listing
            val current = authRecordStorage.generationOf(realm = realm, owner = owner)?.password

            authRecordStorage.findAllByOwner(type = AuthRecord.Password, realm = realm, owner = owner)
                .filter { it._id in earlier && it._key != current }
                .forEach { authRecordStorage.removeById(it._id) }
        }

        /** @{inheritDoc} */
        override suspend fun findPendingActivation(
            realm: RealmId,
            owner: UserId,
        ): Stored<AuthRecord.PendingActivation>? {
            return authRecordStorage
                .findLatestRecordBy(type = AuthRecord.PendingActivation, realm = realm, owner = owner)
        }

        /** @{inheritDoc} */
        override suspend fun findSignUpAttemptNotice(
            realm: RealmId,
            owner: UserId,
        ): Stored<AuthRecord.SignUpAttemptNotice>? {
            return authRecordStorage.findSignUpAttemptNotice(realm = realm, owner = owner)
        }

        /** @{inheritDoc} */
        override suspend fun insertSignUpAttemptNotice(record: AuthRecord.SignUpAttemptNotice): Boolean {
            return authRecordStorage.insertSignUpAttemptNotice(record)
        }

        /** @{inheritDoc} */
        override suspend fun replaceSignUpAttemptNotice(
            read: Stored<AuthRecord.SignUpAttemptNotice>,
            next: Stored<AuthRecord.SignUpAttemptNotice>,
        ): Stored<AuthRecord.SignUpAttemptNotice>? {
            return authRecordStorage.replaceSignUpAttemptNoticeIfUnchanged(read = read, next = next)
        }

        /** @{inheritDoc} */
        override suspend fun replacePendingActivation(
            read: Stored<AuthRecord.PendingActivation>,
            next: Stored<AuthRecord.PendingActivation>,
        ): Stored<AuthRecord.PendingActivation>? {
            return authRecordStorage.replacePendingActivationIfUnchanged(read = read, next = next)
        }

        /** @{inheritDoc} */
        override suspend fun removePendingActivationIfUnclaimed(id: String): Boolean {
            return authRecordStorage.removeIfUnclaimed(id)
        }

        /** @{inheritDoc} */
        override suspend fun findSignUpCancelToken(
            realm: RealmId,
            token: String,
        ): Stored<AuthRecord.SignUpCancelToken>? {
            return authRecordStorage.findByRawToken(type = AuthRecord.SignUpCancelToken, realm = realm, raw = token)
        }

        /** @{inheritDoc} */
        override suspend fun removeSignUpCancelTokens(realm: RealmId, owner: UserId) {
            authRecordStorage.removeAllByOwner(type = AuthRecord.SignUpCancelToken, realm = realm, owner = owner)
        }

        /** @{inheritDoc} */
        override suspend fun trimSignUpCancelTokens(realm: RealmId, owner: UserId, exceptId: String, keep: Int) {
            authRecordStorage
                .findAllByOwner(type = AuthRecord.SignUpCancelToken, realm = realm, owner = owner)
                .filter { it._id != exceptId }
                .sortedByDescending { it.value.createdAt }
                .drop(keep - 1)
                .forEach { authRecordStorage.removeById(it._id) }
        }

        /** @{inheritDoc} */
        override suspend fun removeAuthRecord(id: String): Boolean {
            // At least one: on Monko a remove also takes the record's legacy copies (ULTRA-00376)
            return authRecordStorage.removeById(id).count >= 1L
        }

        /** @{inheritDoc} */
        override suspend fun queueAuthMail(job: AuthMailJob) {
            mailQueue.enqueue(job)
        }
    }

    /** The URLs used for deep-linking into the frontend application. */
    data class FrontendUrls(
        /**
         * The base url of the auth routes in the frontend application.
         *
         * Usually https://my-app.io/auth/
         */
        val baseUrl: String,
        /**
         * Frontend routes, needed for generating deep-links, f.e. for:
         * - account activation/verification after email and password sign-up
         * - password reset
         */
        val routes: AuthFrontendRoutes = AuthFrontendRoutes(mountPoint = baseUrl.trimEnd('/')),
    )

    /** Lazily loaded dependencies required for authentication operations. */
    private val services: Services by services

    /** The provider id */
    override val id: String = ID

    /**
     * {@inheritDoc}
     */
    override fun asApiModel(): AuthProviderModel {
        return AuthProviderModel(
            id = id,
            type = AuthProviderModel.TYPE_EMAIL_PASSWORD,
            capabilities = capabilities,
            config = buildJsonObject { },
        )
    }

    /**
     * {@inheritDoc}
     */
    override suspend fun <USER : AuthUser> signIn(realm: AuthRealm<USER>, request: AuthSignInRequest): Stored<USER> =
        signInChecked(realm, request).user

    /**
     * {@inheritDoc}
     *
     * The generation is read after the user is loaded and before the password is checked.
     */
    override suspend fun <USER : AuthUser> signInChecked(
        realm: AuthRealm<USER>, request: AuthSignInRequest,
    ): AuthProvider.CheckedSignIn<USER> {
        // Validate request type
        val typed: AuthSignInRequest.EmailAndPassword = (request as? AuthSignInRequest.EmailAndPassword)
            ?: throw AuthError.invalidRequest()
        // Raw user input — parse at the boundary. This both VALIDATES and canonicalizes, so the
        // case-sensitive lookup below matches regardless of how the user typed it.
        val email = EmailAddress.parseOrNull(typed.email)
            // A retired key is no account: nothing signs into it, whatever is (still) stored for it.
            ?.takeUnless { AccountRetirement.isRetired(it) }
            ?: throw AuthError.invalidCredentials()
        // Validate password. Longer than any realm accepts: refused before the user is even loaded, so the answer is
        // the same for every address and no megabyte "password" is ever hashed (ULTRA-00296).
        val password = typed.password.takeIf { !PasswordPolicy.isTooLong(it) && it.isNotBlank() }
            ?: throw AuthError.invalidCredentials()
        // Load user. An unknown address costs the same hash check as a known one, or the timing tells (ULTRA-00051).
        val user = realm.users.loadByEmail(email)
            ?: run { checkAgainstDummy(password); throw AuthError.invalidCredentials() }
        // BEFORE the check: the session stores it, so a password change or reset after this read ends the session
        val generation = realm.authGenerationOf(UserId(user._id))
        // Validate password — and keep WHICH password record was proven, see below.
        val proven = validateCurrentPassword(realm, user, password)
            ?: throw AuthError.invalidCredentials()

        // The account must have proven it owns the address. Keyed on the PENDING MARKER, never on
        // "an unexpired verification token exists": tokens expire and expired records are filtered
        // out of every lookup, so the token-based check would erase itself after 24 hours and quietly
        // let every lapsed sign-up in. A pending account signed up since email first holds no password
        // and fails above; one signed up before still holds its sign-up password and is refused here,
        // exactly like a wrong password: the way in is the mailed link, or signing up again for a new one.
        if (services.findPendingActivation(realm = realm.id, owner = UserId(user._id)) != null) {
            throw AuthError.invalidCredentials()
        }

        // The credential proven must still be CURRENT now that the marker has been read. An SSO activation and a
        // retire remove the passwords BEFORE the marker, so a missing marker means that removal is visible here. An
        // activation and a reset of a pending account remove the marker FIRST and step the generation after, so the
        // old password can still read as current here; the generation read above closes that: the step refuses the
        // session this sign-in would create.
        if (services.findLatestPasswordRecord(realm = realm.id, owner = UserId(user._id))?._id != proven._id) {
            throw AuthError.invalidCredentials()
        }

        rehashIfOutdated(proven = proven, password = password)

        return AuthProvider.CheckedSignIn(user = user, generation = generation)
    }

    /**
     * Moves a password hash made by an older or weaker hasher to the current one, now that the sign-in proved the
     * password (ULTRA-00066): adding a stronger hasher then migrates the users as they sign in. In place and only
     * while the record still exists, so a password changed meanwhile is never brought back. Only a new hash that
     * VERIFIES is written: a hasher set-up that cannot check what it makes (a compound nested in a compound) must not
     * replace a working hash. Never fails the sign-in.
     */
    private suspend fun rehashIfOutdated(proven: Stored<AuthRecord.Password>, password: String) {
        try {
            if (!services.passwordNeedsRehash(proven.resolve().token)) return

            val fresh = services.hashPassword(password)

            if (!services.checkPassword(plaintext = password, hash = fresh)) {
                log.warning("Not re-hashing the password of ${proven.value.ownerId}: the hasher cannot verify its own hash")
                return
            }

            services.replacePasswordRecord(proven.modify { it.copy(token = fresh) })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Error) {
            throw e
        } catch (e: Throwable) {
            // Throwable: a store's failures need not be Exceptions (Karango's are not), and none may fail the sign-in.
            log.warning("Re-hashing the password of ${proven.value.ownerId} failed; it keeps its old hash: ${e.message}")
        }
    }

    /**
     * {@inheritDoc}
     */
    override suspend fun <USER : AuthUser> signUp(
        realm: AuthRealm<USER>, request: AuthSignUpRequest,
    ): AuthProvider.SignUpResult<USER> {
        // Check request
        val typed = request as? AuthSignUpRequest.EmailAndPassword
            ?: throw AuthError.invalidRequest()
        // Raw user input. This CREATES an account, so the format check applies here — and it runs
        // before `CreateUserForSignupParams` so an invalid address is a clean AuthError rather than an
        // IllegalArgumentException escaping as a 500.
        val email = EmailAddress.parseOrNull(typed.email)?.takeIf { it.isValidFormat }
            ?: throw AuthError.invalidRequest()
        // Create params for user creation
        val createParams = AuthUserAdapter.CreateUserForSignupParams
            .of(email = email)
        // Ensure no existing user. An EXPIRED pending account gives its address up right here, so expiry
        // does not depend on the sweep having run.
        val existing = realm.users.loadByEmail(createParams.email)

        if (existing != null && !realm.retirePendingAccount(UserId(existing._id), expiredOnly = true)) {
            // Still pending: signing up again is how a new link is asked for. Active: the address is taken, and its
            // owner gets a notice. Both answer exactly like a fresh sign-up, so the answer tells nobody whether an
            // account exists (ULTRA-00051). Both mails wait out the same growing delay per account.
            if (reSendIfPending(realm = realm, user = existing)) {
                return AuthProvider.SignUpResult(user = existing, requiresActivation = true)
            }

            // No marker: active, or retired a moment ago. A retire renames the row BEFORE it removes its marker, so
            // the row read now tells which; [existing] may be stale (as in `AuthRealm.resolveSsoAccount`). Retired or
            // renamed meanwhile, the address is free: on to the create.
            val active = realm.users.loadById(UserId(existing._id))?.takeIf {
                it._id == existing._id && it.value.email == existing.value.email &&
                        !AccountRetirement.isRetired(it.value.email)
            }

            if (active != null) {
                noticeSignUpAttempt(realm = realm, user = active)

                return AuthProvider.SignUpResult(user = active, requiresActivation = true)
            }
        }
        // Create user via realm hook. The check above is best-effort: a unique index on email in the user repository
        // refuses the losers of concurrent sign-ups of one address.
        val user = try {
            realm.users.createForSignupOrRefuse(createParams)
        } catch (e: AuthError) {
            // Lost to a concurrent sign-up of the same address: answer like it, and send nothing, as the winner
            // mails the link. Its marker may not be written yet, so this cannot tell pending from active: no notice.
            val winner = realm.users.loadByEmail(createParams.email) ?: throw e

            log.info("Sign-up of ${winner._id} lost a race to a concurrent sign-up of the same address")

            return AuthProvider.SignUpResult(user = winner, requiresActivation = true)
        }
        // Mark the account as not-yet-activated FIRST, before any mail. NO password (email first): it is chosen
        // on the activation page, so an account that has not proven its address never holds a credential — a
        // pre-registering attacker has nothing to sign in with. `createdAt` explicitly: the expiry counts from it.
        val marker = services.createAuthRecord {
            AuthRecord.PendingActivation(realm = realm.id, ownerId = UserId(user._id), createdAt = services.instantNow())
        }

        queueLogged(
            AuthMailJob.Activation(
                realm = realm.id.value, user = user._id, marker = marker._id, resends = marker.value.resends,
            )
        )

        return AuthProvider.SignUpResult(
            user = user,
            requiresActivation = true,
        )
    }

    /**
     * Signing up again with a pending address: queues the activation mail again once the account's growing delay
     * allows. True when [user] is pending, whether or not a mail went out, so the caller answers exactly like a
     * fresh sign-up; false when it is not (active).
     */
    private suspend fun <USER : AuthUser> reSendIfPending(realm: AuthRealm<USER>, user: Stored<USER>): Boolean {
        val marker = services.findPendingActivation(realm = realm.id, owner = UserId(user._id))
            ?: return false

        // Claimed: being retired or activated. Expired: the caller's retire did not go through. Nothing to send,
        // and nothing to say.
        if (marker.value.claimedBy != null || realm.isExpired(marker.value)) return true

        val now = services.instantNow()

        // The growing delay, per account. Anyone who knows the address can sign it up again, so this is what
        // keeps sign-up from becoming a mail faucet. Silent: telling when the next mail is due would tell an
        // anonymous caller that the address is pending.
        if (marker.value.nextResendAt(realm) > now) return true

        // Reserve the slot BEFORE queueing, so a failing mail cannot be retried at full speed. A
        // REPLACE, never a save: if an activation removed the marker meanwhile, a save would re-insert it
        // and turn the now-active account pending again — and the sweep would retire it on day 7. And only
        // while the marker still holds the `resends` read above: of concurrent sign-ups that all passed the
        // delay check, only the first write lands, so one slot sends one mail (ULTRA-00130).
        val advanced = services.replacePendingActivation(
            read = marker,
            next = marker.modify { it.copy(resends = it.resends + 1, lastSentAt = now) },
        ) ?: return true

        queueLogged(
            AuthMailJob.Activation(
                realm = realm.id.value, user = user._id, marker = advanced._id, resends = advanced.value.resends,
            )
        )

        return true
    }

    /**
     * Mails the owner of the active account [user] that someone signed up with its address, once the account's
     * growing delay allows (the delays of re-sent activation mails), else silently nothing. A failing store or mail
     * is logged and fails nothing; only what [AuthEscapes.onRequest] lets through ends the sign-up.
     */
    private suspend fun <USER : AuthUser> noticeSignUpAttempt(realm: AuthRealm<USER>, user: Stored<USER>) {
        try {
            if (reserveSignUpAttemptNotice(realm = realm, owner = UserId(user._id))) {
                queueLogged(AuthMailJob.SignUpAttemptNotice(realm = realm.id.value, user = user._id))
            }
        } catch (e: Throwable) {
            if (AuthEscapes.onRequest(e)) throw e

            log.log(levelOf(e), "The 'Sign-up attempt' notice for user ${user._id} failed", e)
        }
    }

    /**
     * Reserves the next notice slot of [owner] BEFORE the mail, so a failing or slow mail cannot be retried at full
     * speed: the first notice inserts the record under its fixed key, a later one replaces it while unchanged. Of
     * concurrent notices only one write lands; true for that one.
     *
     * A cycle older than `pendingAccountLifetime` restarts at the first delay, with this notice: an expired pending
     * address is signed up anew and mails at once, so an active one does too (ULTRA-00051 round 2).
     */
    private suspend fun reserveSignUpAttemptNotice(realm: AuthRealm<*>, owner: UserId): Boolean {
        val now = services.instantNow()

        val read = services.findSignUpAttemptNotice(realm = realm.id, owner = owner)
            ?: return services.insertSignUpAttemptNotice(
                AuthRecord.SignUpAttemptNotice(realm = realm.id, ownerId = owner, createdAt = now)
            )

        val notice = read.value
        val cycleStart = notice.cycleStartedAt ?: notice.createdAt

        val next = when {
            // As `AuthRealm.isExpired`: expired AT the boundary
            now >= cycleStart.plus(realm.tokenConfig.pendingAccountLifetime) -> notice.copy(
                resends = notice.resends + 1, lastSentAt = now, cycleStartedAt = now, cycleFirst = notice.resends + 1,
            )

            (notice.lastSentAt ?: cycleStart)
                .plus(realm.tokenConfig.activationResendDelay(notice.resends - notice.cycleFirst)) > now -> return false

            else -> notice.copy(resends = notice.resends + 1, lastSentAt = now)
        }

        return services.replaceSignUpAttemptNotice(read = read, next = read.withValue(next)) != null
    }

    /**
     * Queues one auth mail; a failure is logged and fails nothing, so the answer never depends on the mail. Only what
     * [AuthEscapes.onRequest] is thrown on.
     */
    private suspend fun queueLogged(job: AuthMailJob) {
        try {
            services.queueAuthMail(job)
        } catch (e: Throwable) {
            if (AuthEscapes.onRequest(e)) throw e

            log.log(levelOf(e), "Queueing the ${job.describe()} failed", e)
        }
    }

    /**
     * Sends a queued auth mail, on the worker (ULTRA-00391): re-reads the account, issues any token, sends. Null when
     * there is nothing to send any more; a failed send is a failed result or a throw, and is retried by the queue.
     */
    internal suspend fun <USER : AuthUser> performMail(realm: AuthRealm<USER>, job: AuthMailJob): EmailResult? =
        when (job) {
            is AuthMailJob.Activation -> performActivation(realm, job)
            is AuthMailJob.SignUpAttemptNotice ->
                deliverableUser(realm, job.user)?.let { realm.messaging.sendSignUpAttemptEmail(it) }

            is AuthMailJob.PasswordRecovery -> performRecovery(realm, job)
            is AuthMailJob.PasswordChanged ->
                deliverableUser(realm, job.user)?.let { realm.messaging.sendPasswordChangedEmail(it) }
        }

    /** The user [id], unless gone or retired. */
    private suspend fun <USER : AuthUser> deliverableUser(realm: AuthRealm<USER>, id: String): Stored<USER>? =
        realm.users.loadById(UserId(id))
            ?.takeIf { it._id == id }
            ?.takeUnless { AccountRetirement.isRetired(it.value.email) }

    /**
     * Sends the activation mail of the slot the request reserved: only while the account is still pending on that
     * marker and slot. Activated, retired, claimed, expired, or re-sent again meanwhile: nothing to send.
     */
    private suspend fun <USER : AuthUser> performActivation(
        realm: AuthRealm<USER>, job: AuthMailJob.Activation,
    ): EmailResult? {
        val marker = services.findPendingActivation(realm = realm.id, owner = UserId(job.user))
            ?.takeIf { it._id == job.marker && it.value.resends == job.resends }
            ?.takeIf { it.value.claimedBy == null && !realm.isExpired(it.value) }
            ?: return null

        val user = deliverableUser(realm, job.user) ?: return null

        return issueAndSendActivationToken(realm = realm, user = user, marker = marker.value)
    }

    /**
     * Sends the recovery mail asked for an address: unknown, retired, claimed and expired accounts get none (an
     * expired one is retired here), as the request once decided inline.
     */
    private suspend fun <USER : AuthUser> performRecovery(
        realm: AuthRealm<USER>, job: AuthMailJob.PasswordRecovery,
    ): EmailResult? {
        // A retired account's address cannot receive mail, and a reset would quietly bring it back to life
        val user = EmailAddress.parseOrNull(job.address)
            ?.takeUnless { AccountRetirement.isRetired(it) }
            ?.let { realm.users.loadByEmail(it) }
            ?: return null

        // Claimed accounts belong to their claimant; an EXPIRED pending one is retired: a reset would otherwise
        // activate an account that has outlived its sign-up
        services.findPendingActivation(realm = realm.id, owner = UserId(user._id))
            ?.takeIf { it.value.claimedBy != null || realm.isExpired(it.value) }
            ?.let {
                if (it.value.claimedBy == null) realm.retirePendingAccount(UserId(user._id), expiredOnly = true)
                return null
            }

        val token = services.generateRandomBase64Token(length = realm.tokenConfig.randomTokenByteLength)

        val issued = services.createAuthRecord {
            AuthRecord.PasswordRecoveryToken(
                realm = realm.id,
                ownerId = UserId(user._id),
                tokenHash = TokenHash.of(token),
                expiresAt = services.instantNow()
                    .plus(realm.tokenConfig.passwordRecoveryTokenLifetime).toEpochSeconds(),
            )
        }

        return revokingOnFailure(issued._id) {
            realm.messaging.sendPasswordRecoveryEmil(
                user = user,
                resetUrl = buildUri(frontendUrls.routes.resetPassword.pattern) {
                    set(AuthFrontendRoutes.PROVIDER_PARAM, id)
                    set(AuthFrontendRoutes.TOKEN_PARAM, token)
                },
            )
        }
    }

    /**
     * After an activation out of [marker]: the owner notices continue the pending account's re-send schedule
     * (maintainer, 2026-12-10, "Accept + seed activation"). Insert only: a record there already (a stray notice)
     * stays. Best effort: the activation has won.
     */
    private suspend fun seedSignUpAttemptNotice(marker: AuthRecord.PendingActivation) {
        try {
            services.insertSignUpAttemptNotice(AuthRecord.SignUpAttemptNotice.continuing(marker))
        } catch (e: Throwable) {
            if (AuthEscapes.onRequest(e)) throw e

            log.log(LogLevel.WARNING, "Seeding the sign-up-attempt notice of ${marker.ownerId} failed", e)
        }
    }

    /** A stub that is not implemented is an operator's job: ERROR; a failing mail: WARNING. */
    private fun levelOf(e: Throwable): LogLevel = if (e is NotImplementedError) LogLevel.ERROR else LogLevel.WARNING

    /** When the next re-sent activation mail becomes possible for this marker's account. */
    private fun AuthRecord.PendingActivation.nextResendAt(realm: AuthRealm<*>): MpInstant =
        (lastSentAt ?: createdAt).plus(realm.tokenConfig.activationResendDelay(resends))

    /**
     * Issues a fresh [AuthRecord.EmailVerificationToken] for [user] and mails the deep-links: the worker's half of
     * an [AuthMailJob.Activation], for a sign-up and a re-send alike, so the link shape cannot drift between them.
     *
     * Lives on the PROVIDER, not on `AuthRealm`, because the deep-link needs [frontendUrls], which is
     * provider configuration. Mirrors [performRecovery].
     */
    private suspend fun <USER : AuthUser> issueAndSendActivationToken(
        realm: AuthRealm<USER>,
        user: Stored<USER>,
        marker: AuthRecord.PendingActivation,
    ): EmailResult {
        val token = services.generateRandomBase64Token(length = realm.tokenConfig.randomTokenByteLength)

        val accountExpiresAt = marker.createdAt.plus(realm.tokenConfig.pendingAccountLifetime)

        // Never outlives the pending account, so the LINK cannot activate it after expiry. (The other ways
        // in — reset, SSO — check the account's expiry themselves.)
        val tokenExpiresAt = minOf(
            services.instantNow().plus(realm.tokenConfig.emailVerificationTokenLifetime),
            accountExpiresAt,
        )

        val issued = services.createAuthRecord {
            AuthRecord.EmailVerificationToken(
                realm = realm.id,
                ownerId = UserId(user._id),
                tokenHash = TokenHash.of(token),
                expiresAt = tokenExpiresAt.toEpochSeconds(),
            )
        }

        // The cancel link lives as long as the ACCOUNT, not the activation link, so a victim can still decline on
        // day 6. Stored hashed, it cannot be read back to mail again: every mail gets its own, the oldest go past
        // `maxSignUpCancelTokens`.
        val cancelToken = services.generateRandomBase64Token(length = realm.tokenConfig.randomTokenByteLength)

        // A failing create must not leave the activation token above alive without a mail
        val cancelRecord = revokingOnThrow(issued._id) {
            services.createAuthRecord {
                AuthRecord.SignUpCancelToken(
                    realm = realm.id,
                    ownerId = UserId(user._id),
                    tokenHash = TokenHash.of(cancelToken),
                    expiresAt = accountExpiresAt.toEpochSeconds(),
                )
            }
        }

        // A failed send is retried by the queue; after the last try the account stays pending, and the ways back are
        // signing up again and a password reset, which proves the same mailbox and clears the marker - see
        // [recoverAccountSetPasswordWithToken].
        val result = revokingOnFailure(issued._id, cancelRecord._id) {
            realm.messaging.sendAccountActivationEmail(
                user = user,
                activationUrl = buildUri(frontendUrls.routes.activateAccount.pattern) {
                    set(AuthFrontendRoutes.PROVIDER_PARAM, id)
                    set(AuthFrontendRoutes.TOKEN_PARAM, token)
                },
                cancelUrl = buildUri(frontendUrls.routes.cancelSignUp.pattern) {
                    set(AuthFrontendRoutes.PROVIDER_PARAM, id)
                    set(AuthFrontendRoutes.TOKEN_PARAM, cancelToken)
                },
            )
        }

        // The older links go only once the new ones are out: a failed send must not cut off what was delivered. And
        // a failure here does not fail the try: the mail is out, and a retry would mail it again.
        if (result.success) try {
            // Retire the older links AFTER creating, excluding what was just created. Ordered this way because the
            // reverse lets two interleaved re-sends kill the token the other has already mailed, so a user would
            // receive a link that was dead before it arrived. Not at once: anyone can sign the address up again, and
            // the user may be typing a password into the older link right now. Rows stay bounded by the growing
            // delays, and an activation removes them all.
            val overlap = realm.tokenConfig.activationLinkOverlap

            if (overlap.isPositive()) {
                services.capEmailVerificationTokens(
                    realm = realm.id, owner = UserId(user._id), exceptId = issued._id,
                    notAfter = services.instantNow().plus(overlap),
                )
            } else {
                services.removeEmailVerificationTokens(
                    realm = realm.id, owner = UserId(user._id), exceptId = issued._id,
                )
            }

            services.trimSignUpCancelTokens(
                realm = realm.id, owner = UserId(user._id), exceptId = cancelRecord._id,
                keep = realm.tokenConfig.maxSignUpCancelTokens,
            )
        } catch (e: Throwable) {
            if (AuthEscapes.onWorker(e)) throw e

            log.warning("Retiring the older activation links of ${user._id} failed: ${e::class.simpleName}")
        }

        return result
    }

    /**
     * Sends through [send]; when it fails or throws, removes the token records [issued] for it, so a retried mail
     * does not leave the earlier try's tokens alive. Best effort: a failing removal is logged. Not when the worker
     * itself is stopping ([AuthEscapes.onWorker]): the mail may already be out.
     */
    private suspend fun revokingOnFailure(vararg issued: String, send: suspend () -> EmailResult): EmailResult {
        val result = revokingOnThrow(*issued) { send() }

        if (!result.success) revoke(issued)

        return result
    }

    /** Runs [block]; when it throws, removes the token records [issued], as [revokingOnFailure] does. */
    private suspend fun <T> revokingOnThrow(vararg issued: String, block: suspend () -> T): T =
        try {
            block()
        } catch (e: Throwable) {
            if (!AuthEscapes.onWorker(e)) revoke(issued)
            throw e
        }

    private suspend fun revoke(ids: Array<out String>) {
        ids.forEach { id ->
            try {
                services.removeAuthRecord(id)
            } catch (e: Throwable) {
                if (AuthEscapes.onWorker(e)) throw e

                log.warning("Removing the token record $id of a failed mail failed: ${e::class.simpleName}")
            }
        }
    }

    /**
     * {@inheritDoc}
     */
    override suspend fun <USER : AuthUser> activateAccount(
        realm: AuthRealm<USER>, request: AuthActivateAccountRequest,
    ): Stored<USER>? = activateAccountChecked(realm, request)?.user

    /**
     * {@inheritDoc}
     *
     * The generation is the one the activation's own step reached.
     */
    override suspend fun <USER : AuthUser> activateAccountChecked(
        realm: AuthRealm<USER>, request: AuthActivateAccountRequest,
    ): AuthProvider.CheckedSignIn<USER>? {
        // `AuthRealm.activate` checked the input and gave the reason; checked again here, before the token is touched,
        // for a realm that calls the provider directly. No oracle: the token was not looked at yet.
        if (!realm.passwordPolicy.matches(request.password)) return null

        val tokenRecord = services
            .findEmailVerificationToken(realm = realm.id, token = request.token)
            ?: return null

        // Consumed FIRST, by its count: of two submits of one link, only the one whose delete removed it goes on.
        if (!services.removeAuthRecord(tokenRecord._id)) return null

        val owner = tokenRecord.value.ownerId

        // No marker: active — or retired. A leftover link must never set the password of an active account.
        val marker = services.findPendingActivation(realm = realm.id, owner = owner)
            ?: return null

        // Claimed: a retire (or an SSO activation) owns the account now.
        if (marker.value.claimedBy != null) return null

        // An expired account is retired, not activated — whatever is left of its link.
        if (realm.isExpired(marker.value)) {
            realm.retirePendingAccount(owner, expiredOnly = true)
            return null
        }

        // The hash first: a failing hasher writes nothing
        val record = createPasswordRecord(realmId = realm.id, ownerId = owner, password = request.password)

        // From the write to the step, not cancellable: a cancelled request must not leave the marker gone and the
        // sign-up password (or none) current
        // Each write bounded by `sessionWriteTimeout`: not cancellable, so a hung database must not hold it for ever
        val doing = "Activating the account $owner in realm ${realm.id}"
        val generation = withContext(NonCancellable) {
            // Listed before the own write: only these may go in the clean-up below
            val earlier = within(realm, doing) { services.findPasswordRecordIds(realm = realm.id, owner = owner) }

            // Written inert while the marker decides; made current by the step below once this activation won
            val password = within(realm, doing) { services.createAuthRecord { record } }

            // Dropping the marker IS the activation, atomically and only while unclaimed: if a retire, an SSO
            // activation or a reset got there first, that one won, and exactly the password written here goes again.
            if (!within(realm, doing) { services.removePendingActivationIfUnclaimed(marker._id) }) {
                within(realm, doing) { services.removeAuthRecord(password._id) }
                return@withContext null
            }

            // Having won: this password becomes current by a generation step (it always lands, as a reset's does)
            val reached = within(realm, doing) { realm.bumpAuthGeneration(owner, password = password._key) }

            // Sessions behind the step end: a pending account should hold none, but one stored before generations may
            // (generation 0). Best effort: the activation has won, its clean-up and answer must still follow.
            try {
                realm.endSessionsOf(owner, keep = null, generation = reached)
            } catch (e: Throwable) {
                log.error("SECURITY: $doing: ending the sessions behind the activation failed", e)
            }

            // Only now the older passwords go. An account signed up before email first still holds its sign-up
            // password, possibly a pre-registering attacker's, already dead: sign-in validates only the current
            // record. Never a later winner's (a reset after this one): only records listed before the own write,
            // never the one the generation names now.
            within(realm, doing) {
                services.removePasswordRecordsAmong(realm = realm.id, owner = owner, earlier = earlier)
            }

            reached
        } ?: return null

        // The sign-up's other links are dead weight now.
        services.removeEmailVerificationTokens(realm = realm.id, owner = owner)
        services.removeSignUpCancelTokens(realm = realm.id, owner = owner)
        seedSignUpAttemptNotice(marker.value)

        val user = realm.users.loadById(owner)?.takeIf { it._id == owner.value } ?: return null

        return AuthProvider.CheckedSignIn(user = user, generation = generation)
    }

    /**
     * {@inheritDoc}
     */
    override suspend fun <USER : AuthUser> cancelSignUp(
        realm: AuthRealm<USER>, request: AuthCancelSignUpRequest,
    ): AuthCancelSignUpResponse {

        // The mail's cancel link carries the cancel token (it lives as long as the account); the activation
        // page's own cancel button carries the activation token — whoever may activate may also decline.
        val tokenRecord = services.findSignUpCancelToken(realm = realm.id, token = request.token)
            ?: services.findEmailVerificationToken(realm = realm.id, token = request.token)
            ?: return AuthCancelSignUpResponse(success = false)

        // The RETIRE decides — the token is not consumed up front. A retire that refuses (an activated account, a
        // live SSO claim) changes nothing, so the link stays usable and its page tells the truth. A retire that
        // runs deletes every auth row of the owner, this token included: that is the single use. Two concurrent
        // cancels both reach the retire, which is claim-first and idempotent, so they cannot do more than one.
        return AuthCancelSignUpResponse(
            success = realm.retirePendingAccount(tokenRecord.value.ownerId),
        )
    }

    /**
     * {@inheritDoc}
     */
    override suspend fun <USER : AuthUser> setPassword(
        realm: AuthRealm<USER>, request: AuthSetPasswordRequest,
    ): AuthSetPasswordResponse {

        // 1. Check for new password to meet the password policy
        realm.passwordPolicy.matches(request.newPassword).takeIf { it }
            ?: throw AuthError.weakPassword()

        val user = realm.users.loadById(request.userId)
            ?: throw AuthError.userNotFound(request.userId.value)
        val owner = UserId(user._id)

        // 2. The generation BEFORE the check: the switch below lands only while it is still this one
        val generation = realm.authGenerationOf(owner)

        // 3. Verify the current password before allowing a change
        validateCurrentPassword(realm, user, request.currentPassword)
            ?: throw AuthError.invalidCredentials()

        // 4. Switch to the new password and end every other session of the user (the one that changed it stays).
        // The hash comes first: a failing hasher writes nothing, so no session needs ending
        val record = createPasswordRecord(realmId = realm.id, ownerId = owner, password = request.newPassword)
        val keep = AuthCallContext.current()?.sessionId

        switchPassword(realm, owner, record, keep = keep, what = "Changing", expected = generation) { key ->
            // Lost: another change or a reset landed after step 2; the user checks the (new) password again
            generation.takeIf { realm.advanceAuthGeneration(owner, expected = it, password = key, keep = keep) }?.plus(1)
        } ?: throw AuthError.passwordChangedMeanwhile()

        // The password is changed: a mail that fails to queue must not answer otherwise
        queueLogged(AuthMailJob.PasswordChanged(realm = realm.id.value, user = user._id))

        return AuthSetPasswordResponse(success = true)
    }

    /**
     * {@inheritDoc}
     */
    override suspend fun <USER : AuthUser> recoverAccountInitPasswordReset(
        realm: AuthRealm<USER>, request: AuthRecoverAccountRequest.InitPasswordReset,
    ): AuthRecoverAccountResponse.InitPasswordReset {

        // GAP CLOSED: this used the RAW request email, so a mixed-case reset request silently found no user and sent
        // no email. Every parseable address is queued, known or not: the request does the same work for every kind of
        // address, and the worker decides whether a mail goes out (ULTRA-00391). An unparseable one gets the SAME
        // neutral answer.
        val address = EmailAddress.parseOrNull(request.email)
            ?: return AuthRecoverAccountResponse.InitPasswordReset

        queueLogged(AuthMailJob.PasswordRecovery(realm = realm.id.value, address = address.value))

        return AuthRecoverAccountResponse.InitPasswordReset
    }

    /**
     * Validate token for password reset
     */
    override suspend fun <USER : AuthUser> recoverAccountValidatePasswordResetToken(
        realm: AuthRealm<USER>, request: AuthRecoverAccountRequest.ValidatePasswordResetToken,
    ): AuthRecoverAccountResponse.ValidatePasswordResetToken {

        val tokenRecord = services
            .findPasswordRecoveryToken(realm = realm.id, token = request.token)

        return AuthRecoverAccountResponse.ValidatePasswordResetToken(
            success = tokenRecord != null,
        )
    }

    /**
     * Validate token for password reset
     */
    override suspend fun <USER : AuthUser> recoverAccountSetPasswordWithToken(
        realm: AuthRealm<USER>, request: AuthRecoverAccountRequest.SetPasswordWithToken,
    ): AuthRecoverAccountResponse.SetPasswordWithToken {

        // Before the token is touched, so a weak password leaves the link usable. A reset also activates a
        // pending account: it chooses a first password as much as the activation page does.
        if (!realm.passwordPolicy.matches(request.password)) throw AuthError.weakPassword()

        val tokenRecord = services
            .findPasswordRecoveryToken(realm = realm.id, token = request.token)
            ?: return AuthRecoverAccountResponse.SetPasswordWithToken(success = false)

        // Invalidate the token immediately so it cannot be reused — by its count: of two concurrent
        // completions with one token, only the one whose delete removed it goes on.
        if (!services.removeAuthRecord(tokenRecord._id)) {
            return AuthRecoverAccountResponse.SetPasswordWithToken(success = false)
        }

        val owner = tokenRecord.value.ownerId
        val marker = services.findPendingActivation(realm = realm.id, owner = owner)

        // No marker: active — or a retire FINISHED meanwhile. A retired row gets no new password.
        if (marker == null && isRetiredOwner(realm, owner)) {
            return AuthRecoverAccountResponse.SetPasswordWithToken(success = false)
        }

        if (marker != null) {
            // Claimed by a retire or an SSO activation: not this reset's account to finish.
            if (marker.value.claimedBy != null) return AuthRecoverAccountResponse.SetPasswordWithToken(success = false)

            // A reset link issued before the account expired does not revive it after.
            if (realm.isExpired(marker.value)) {
                realm.retirePendingAccount(owner, expiredOnly = true)
                return AuthRecoverAccountResponse.SetPasswordWithToken(success = false)
            }
        }

        // Switch to the new password and end every session of the account: a reset is what a user does after losing
        // control of it. It always wins: a step that lost to another is tried again on the generation that won.
        // The hash comes first: a failing hasher writes nothing, so no session needs ending
        //
        // Following a link mailed to the address proves what the activation link proves, so a completed reset
        // also activates; the new password supersedes any sign-up password (accounts signed up before email
        // first hold one). The password goes in FIRST, then the marker atomically, only while unclaimed, and only then
        // the switch: if a retire (or an activation) claimed it meanwhile, exactly the password this reset wrote is
        // taken back, never made current, and the claimant finishes.
        val record = createPasswordRecord(realmId = realm.id, ownerId = owner, password = request.password)
        // A reset that activates removes the older passwords after it won: only those listed before its write
        val earlier = if (marker != null) services.findPasswordRecordIds(realm = realm.id, owner = owner) else emptyList()
        switchPassword(
            realm, owner, record, keep = null, what = "Resetting",
            // A pending account is not adopted: an activation winning it makes its own password current
            adopt = marker == null,
            claim = { marker == null || services.removePendingActivationIfUnclaimed(marker._id) },
        ) { key ->
            realm.bumpAuthGeneration(owner, password = key)
        } ?: return AuthRecoverAccountResponse.SetPasswordWithToken(success = false)

        // A reset that activated: the account's other passwords go, as activation and SSO remove them — one signed
        // up before email first may be a pre-registering attacker's.
        if (marker != null) {
            // Only the records listed before its write, never the one the generation names now: a later one stays
            services.removePasswordRecordsAmong(realm = realm.id, owner = owner, earlier = earlier)
            // The sign-up's links are dead weight now, as after an activation.
            services.removeEmailVerificationTokens(realm = realm.id, owner = owner)
            services.removeSignUpCancelTokens(realm = realm.id, owner = owner)
            seedSignUpAttemptNotice(marker.value)
        }

        // Tell the user that their password has been changed
        queueLogged(AuthMailJob.PasswordChanged(realm = realm.id.value, user = owner.value))

        return AuthRecoverAccountResponse.SetPasswordWithToken(
            success = true,
        )
    }

    /**
     * Switches [owner] to the password [record], not cancellable: a cancelled request cannot leave a switched password
     * with the old sessions alive.
     *
     * 1. The record is written, inert: a user whose auth generation names a password keeps that one (a user without a
     *    generation record gets one first when [adopt], naming the newest password: `AuthRecordStorage.adoptGeneration`).
     *    A user without a pointer AND without any password (SSO only, or pending) adopts nothing: there an inert record
     *    is the newest at once, and stays valid if the switch dies before step 3. It is the mailbox owner's own (a
     *    reset's) password, so nobody else gains by it.
     * 2. [claim] decides whether this caller may go on (a reset claiming a pending account); false: the record goes.
     * 3. [step] makes it current by the generation step (`AuthRealm.advanceAuthGeneration` with the record's key) and
     *    answers the generation reached; null: the step lost to another, the record goes, nothing changed.
     * 4. The sessions of [owner] behind that generation end, [keep] re-stamped and kept.
     *
     * Answers the record, now current; null when [claim] or [step] lost. Writing and stepping each have their own
     * `RealmTokenConfig.sessionWriteTimeout`, as the session end has, so a slow success is never reported as a failure.
     * A write or step that fails or takes longer may still land: the sessions but [keep] are ended anyway, a `SECURITY:`
     * line says whether that worked, and the failure is rethrown. So is a failed session end after a switch, with a
     * `SECURITY:` line.
     */
    private suspend fun <USER : AuthUser> switchPassword(
        realm: AuthRealm<USER>,
        owner: UserId,
        record: AuthRecord.Password,
        keep: String?,
        what: String,
        adopt: Boolean = true,
        expected: Long? = null,
        claim: suspend () -> Boolean = { true },
        step: suspend (passwordKey: String) -> Long?,
    ): Stored<AuthRecord.Password>? = withContext(NonCancellable) {
        val doing = "$what the password of $owner in realm ${realm.id}"

        // A user stored before generations existed: the newest password is named first, so this record stays inert.
        // Bounded, but nothing is written yet: a failure ends no session and is rethrown as it is.
        // Also reads the generation before the write: a failed write ends the sessions behind it. A caller whose step
        // expects a generation read earlier ([expected]) passes it: a reset landing in between keeps its sessions.
        val read = adoptGeneration(realm, owner, doing, adopt)
        val from = expected ?: read

        val written = bounded(realm, owner, keep, from, what, doing) { services.createAuthRecord { record } }

        // A claim that fails or times out may still land (the pending account then activated): sessions end, as after a
        // failed write
        if (!bounded(realm, owner, keep, from, what, doing) { claim() }) {
            within(realm, doing) { services.removeAuthRecord(written._id) }
            return@withContext null
        }

        val generation = bounded(realm, owner, keep, from, what, doing) { step(written._key) }

        if (generation == null) {
            // Never current: dead weight, and nothing to end
            within(realm, doing) { services.removeAuthRecord(written._id) }
            return@withContext null
        }

        try {
            realm.endSessionsOf(owner, keep = keep, generation = generation)
        } catch (e: Throwable) {
            log.error(
                "SECURITY: $doing: the password was written, and the user's sessions $SESSIONS_NOT_ENDED", e
            )
            throw e
        }

        written
    }

    /**
     * [AuthRecordStorage.adoptGeneration] for [owner] when [adopt], then the generation read; within
     * `RealmTokenConfig.sessionWriteTimeout`.
     */
    private suspend fun <USER : AuthUser> adoptGeneration(
        realm: AuthRealm<USER>, owner: UserId, doing: String, adopt: Boolean,
    ): Long {
        val timeout = realm.tokenConfig.sessionWriteTimeout

        val done = try {
            withTimeoutOrNull(timeout) {
                if (adopt) realm.deps.storage.authRecords.adoptGeneration(realm.id, owner)
                realm.authGenerationOf(owner)
            }
        } catch (e: Throwable) {
            log.error("$doing: adopting the auth generation failed; no password was written, no session ended", e)
            throw e
        }

        if (done == null) {
            log.error("$doing: adopting the auth generation took longer than $timeout; no password was written")
            error("$doing: adopting the auth generation took longer than $timeout")
        }

        return done
    }

    /** Runs one write of [doing] within `RealmTokenConfig.sessionWriteTimeout`; past it, an ordinary error. */
    private suspend fun <USER : AuthUser, T> within(realm: AuthRealm<USER>, doing: String, write: suspend () -> T): T {
        val timeout = realm.tokenConfig.sessionWriteTimeout
        val done = withinTimeout(timeout, write) ?: error("$doing: a write took longer than $timeout")

        return done.value
    }

    /**
     * Runs one write of [switchPassword] within `RealmTokenConfig.sessionWriteTimeout`. A failure or a timeout may still
     * land: the sessions of [owner] but [keep] are ended, logged, and the failure is (re)thrown.
     */
    private suspend fun <USER : AuthUser, T> bounded(
        realm: AuthRealm<USER>,
        owner: UserId,
        keep: String?,
        from: Long,
        what: String,
        doing: String,
        write: suspend () -> T,
    ): T {
        val timeout = realm.tokenConfig.sessionWriteTimeout

        val done = try {
            withinTimeout(timeout, write)
        } catch (e: Throwable) {
            // Any failure may still land; a cancellation (not expected here) is rethrown untouched as well
            endSessionsAfterFailedWrite(realm, owner, keep, from, failure = "$doing failed", cause = e)
            throw e
        }

        if (done == null) {
            endSessionsAfterFailedWrite(realm, owner, keep, from, failure = "$doing took longer than $timeout", cause = null)
            error("$what the password of $owner took longer than $timeout")
        }

        return done.value
    }

    /**
     * Ends the sessions of [owner] but [keep] after a failed password write ([failure]), see
     * [endSessionsAfterFailedSwitch]; logs whether that worked.
     */
    private suspend fun <USER : AuthUser> endSessionsAfterFailedWrite(
        realm: AuthRealm<USER>,
        owner: UserId,
        keep: String?,
        from: Long,
        failure: String,
        cause: Throwable?,
    ) {
        val ended = try {
            realm.endSessionsAfterFailedSwitch(owner, keep = keep, from = from)
            true
        } catch (_: Throwable) {
            false
        }

        val message = "SECURITY: $failure; the password may be written, and the user's sessions " +
                if (ended) "were ended" else SESSIONS_NOT_ENDED

        if (cause != null) log.error(message, cause) else log.error(message)
    }

    /** True when [owner]'s row exists and carries a retired key. */
    private suspend fun <USER : AuthUser> isRetiredOwner(realm: AuthRealm<USER>, owner: UserId): Boolean =
        realm.users.loadById(owner)?.takeIf { it._id == owner.value }
            ?.let { AccountRetirement.isRetired(it.value.email) } == true

    /**
     * Validates the given [password] against the latest password for the given [user] in the [realm]; returns the
     * record it proved, or null.
     */
    private suspend fun <USER : AuthUser> validateCurrentPassword(
        realm: AuthRealm<USER>, user: Stored<USER>, password: String,
    ): Stored<AuthRecord.Password>? {
        // Refused before hashing (ULTRA-00296). No password set since is longer; an older, longer one needs a reset.
        if (PasswordPolicy.isTooLong(password)) return null

        val record = services
            .findLatestPasswordRecord(realm = realm.id, owner = UserId(user._id))
            // An account without a password (email first, SSO only) costs the same hash check as one with one
            ?: run { checkAgainstDummy(password); return null }

        return record.takeIf { services.checkPassword(plaintext = password, hash = record.resolve().token) }
    }

    /** One failing hash check, as costly as a real one: [Services.dummyPasswordHash] uses the configured hasher. */
    private fun checkAgainstDummy(password: String) {
        services.checkPassword(plaintext = password, hash = services.dummyPasswordHash())
    }

    /**
     * Creates a new password record for the given [realmId], [ownerId] and [password].
     */
    private fun createPasswordRecord(realmId: RealmId, ownerId: UserId, password: String): AuthRecord.Password {
        return AuthRecord.Password(
            realm = realmId,
            ownerId = ownerId,
            token = services.hashPassword(password),
        )
    }
}
