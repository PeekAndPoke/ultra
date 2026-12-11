package io.peekandpoke.funktor.auth.provider

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import io.peekandpoke.funktor.auth.AccountRetirement
import io.peekandpoke.funktor.auth.AuthCallContext
import io.peekandpoke.funktor.auth.AuthError
import io.peekandpoke.funktor.auth.AuthRealm
import io.peekandpoke.funktor.auth.AuthSystem
import io.peekandpoke.funktor.auth.MinimalTestDeps
import io.peekandpoke.funktor.auth.MinimalTestRealm
import io.peekandpoke.funktor.auth.MinimalTestUser
import io.peekandpoke.funktor.auth.NullStorageTestDeps
import io.peekandpoke.funktor.auth.RealmTokenConfig
import io.peekandpoke.funktor.auth.SessionStore
import io.peekandpoke.funktor.auth.TestMessaging
import io.peekandpoke.funktor.auth.domain.AuthRecord
import io.peekandpoke.funktor.auth.domain.TokenHash
import io.peekandpoke.funktor.auth.emails.AuthMailJob
import io.peekandpoke.funktor.auth.emails.AuthMailQueue
import io.peekandpoke.funktor.auth.model.AuthActivateAccountRequest
import io.peekandpoke.funktor.auth.model.AuthActivateAccountResponse
import io.peekandpoke.funktor.auth.model.AuthCancelSignUpRequest
import io.peekandpoke.funktor.auth.model.AuthDisplayName
import io.peekandpoke.funktor.auth.model.AuthProviderModel
import io.peekandpoke.funktor.auth.model.AuthRecoverAccountRequest
import io.peekandpoke.funktor.auth.model.AuthRecoverAccountResponse
import io.peekandpoke.funktor.auth.model.AuthSetPasswordRequest
import io.peekandpoke.funktor.auth.model.AuthSetPasswordResponse
import io.peekandpoke.funktor.auth.model.AuthSignInRequest
import io.peekandpoke.funktor.auth.model.AuthSignUpRequest
import io.peekandpoke.funktor.auth.model.AuthSignUpResponse
import io.peekandpoke.funktor.auth.model.AuthUser
import io.peekandpoke.funktor.auth.model.PasswordPolicy
import io.peekandpoke.funktor.auth.model.RealmId
import io.peekandpoke.funktor.messaging.api.EmailResult
import io.peekandpoke.ultra.datetime.Kronos
import io.peekandpoke.ultra.datetime.MpInstant
import io.peekandpoke.ultra.log.Log
import io.peekandpoke.ultra.log.LogLevel
import io.peekandpoke.ultra.log.NullLog
import io.peekandpoke.ultra.security.user.EmailAddress
import io.peekandpoke.ultra.security.user.UserId
import io.peekandpoke.ultra.vault.Stored
import io.peekandpoke.ultra.vault.value
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** What the provider under test queued; a test hands them to [EmailAndPasswordAuthSpec.work] (ULTRA-00391). */
private val queuedAuthMails = mutableListOf<AuthMailJob>()

class EmailAndPasswordAuthSpec : FreeSpec() {

    /** Performs every queued auth mail through [realm], as the worker would; answers each result. */
    private suspend fun <USER : AuthUser> EmailAndPasswordAuth.work(realm: AuthRealm<USER>): List<EmailResult?> =
        queuedAuthMails.toList().also { queuedAuthMails.clear() }.map { performMail(realm, it) }

    private open class TestServices(
        val onHashPassword: (String) -> String = { error("hashPassword not implemented") },
        val onCheckPassword: (String, String) -> Boolean = { _, _ -> error("checkPassword not implemented") },
        val onPasswordNeedsRehash: (String) -> Boolean = { false },
        val onReplacePasswordRecord: suspend (Stored<AuthRecord.Password>) -> Boolean =
            { error("replacePasswordRecord not implemented") },
        val onFindLatestPasswordRecord: suspend (RealmId, UserId) -> Stored<AuthRecord.Password>? = { _, _ -> error("findLatestPasswordRecord not implemented") },
        val onCreateAuthRecord: suspend (create: () -> AuthRecord) -> Stored<AuthRecord> = { error("createAuthRecord not implemented") },
        val onGenerateToken: (Int) -> String = { error("generateToken not implemented") },
        val onInstantNow: () -> MpInstant = { error("instantNow not implemented") },
        val onFindPasswordRecoveryToken: suspend (RealmId, String) -> Stored<AuthRecord.PasswordRecoveryToken>? =
            { _, _ -> error("findPasswordRecoveryToken not implemented") },
        val onFindEmailVerificationToken: suspend (RealmId, String) -> Stored<AuthRecord.EmailVerificationToken>? =
            { _, _ -> error("findEmailVerificationToken not implemented") },
        val onRemoveEmailVerificationTokens: suspend (RealmId, UserId, String?) -> Unit =
            { _, _, _ -> error("removeEmailVerificationTokens not implemented") },
        val onCapEmailVerificationTokens: suspend (RealmId, UserId, String, MpInstant) -> Unit =
            { _, _, _, _ -> error("capEmailVerificationTokens not implemented") },
        val onRemovePasswordRecords: suspend (RealmId, UserId, String?) -> Unit =
            { _, _, _ -> error("removePasswordRecords not implemented") },
        val onFindPendingActivation: suspend (RealmId, UserId) -> Stored<AuthRecord.PendingActivation>? =
            { _, _ -> error("findPendingActivation not implemented") },
        val onReplacePendingActivation: suspend (
            read: Stored<AuthRecord.PendingActivation>, next: Stored<AuthRecord.PendingActivation>,
        ) -> Stored<AuthRecord.PendingActivation>? =
            { _, _ -> error("replacePendingActivation not implemented") },
        val onFindSignUpCancelToken: suspend (RealmId, String) -> Stored<AuthRecord.SignUpCancelToken>? =
            { _, _ -> error("findSignUpCancelToken not implemented") },
        val onRemoveSignUpCancelTokens: suspend (RealmId, UserId) -> Unit =
            { _, _ -> error("removeSignUpCancelTokens not implemented") },
        val onTrimSignUpCancelTokens: suspend (RealmId, UserId, String, Int) -> Unit =
            { _, _, _, _ -> error("trimSignUpCancelTokens not implemented") },
        val onRemovePendingActivationIfUnclaimed: suspend (String) -> Boolean =
            { error("removePendingActivationIfUnclaimed not implemented") },
        val onRemoveAuthRecord: suspend (String) -> Boolean = { error("removeAuthRecord not implemented") },
        /** Null: a hash of a fixed dummy password through [onHashPassword]. */
        val onDummyPasswordHash: (() -> String)? = null,
        // AssertionError, not error(): the notice swallows an exception, so an unexpected call would go unseen
        val onFindSignUpAttemptNotice: suspend (RealmId, UserId) -> Stored<AuthRecord.SignUpAttemptNotice>? =
            { _, _ -> throw AssertionError("findSignUpAttemptNotice not implemented") },
        val onInsertSignUpAttemptNotice: suspend (AuthRecord.SignUpAttemptNotice) -> Boolean =
            { throw AssertionError("insertSignUpAttemptNotice not implemented") },
        val onReplaceSignUpAttemptNotice: suspend (
            read: Stored<AuthRecord.SignUpAttemptNotice>, next: Stored<AuthRecord.SignUpAttemptNotice>,
        ) -> Stored<AuthRecord.SignUpAttemptNotice>? =
            { _, _ -> throw AssertionError("replaceSignUpAttemptNotice not implemented") },
        val onQueueAuthMail: suspend (AuthMailJob) -> Unit = { queuedAuthMails.add(it) },
    ) : EmailAndPasswordAuth.Services {
        override suspend fun queueAuthMail(job: AuthMailJob) = onQueueAuthMail(job)
        override fun hashPassword(password: String): String = onHashPassword(password)
        override fun dummyPasswordHash(): String = onDummyPasswordHash?.invoke() ?: onHashPassword("the-dummy-password")
        override fun checkPassword(plaintext: String, hash: String): Boolean = onCheckPassword(plaintext, hash)
        override fun passwordNeedsRehash(hash: String): Boolean = onPasswordNeedsRehash(hash)
        override suspend fun replacePasswordRecord(record: Stored<AuthRecord.Password>): Boolean =
            onReplacePasswordRecord(record)
        override suspend fun findLatestPasswordRecord(realm: RealmId, owner: UserId): Stored<AuthRecord.Password>? =
            onFindLatestPasswordRecord(realm, owner)

        @Suppress("UNCHECKED_CAST")
        override suspend fun <T : AuthRecord> createAuthRecord(record: () -> T): Stored<T> =
            onCreateAuthRecord(record) as Stored<T>

        override fun generateRandomBase64Token(length: Int): String = onGenerateToken(length)

        override fun instantNow(): MpInstant = onInstantNow()

        override suspend fun findPasswordRecoveryToken(
            realm: RealmId,
            token: String,
        ): Stored<AuthRecord.PasswordRecoveryToken>? = onFindPasswordRecoveryToken(realm, token)

        override suspend fun findEmailVerificationToken(
            realm: RealmId,
            token: String,
        ): Stored<AuthRecord.EmailVerificationToken>? = onFindEmailVerificationToken(realm, token)

        override suspend fun removeEmailVerificationTokens(realm: RealmId, owner: UserId, exceptId: String?) =
            onRemoveEmailVerificationTokens(realm, owner, exceptId)

        override suspend fun capEmailVerificationTokens(realm: RealmId, owner: UserId, exceptId: String, notAfter: MpInstant) =
            onCapEmailVerificationTokens(realm, owner, exceptId, notAfter)

        @Deprecated("It may remove the current password; use removePasswordRecordsAmong")
        override suspend fun removePasswordRecords(realm: RealmId, owner: UserId, exceptId: String?) =
            onRemovePasswordRecords(realm, owner, exceptId)

        /** The records listed before a write: one older password, read-only. */
        override suspend fun findPasswordRecordIds(realm: RealmId, owner: UserId): List<String> = listOf("earlier-password")

        // Recorded with the ids it may remove, through [onRemovePasswordRecords]
        override suspend fun removePasswordRecordsAmong(realm: RealmId, owner: UserId, earlier: Collection<String>) =
            onRemovePasswordRecords(realm, owner, earlier.joinToString())

        override suspend fun findPendingActivation(
            realm: RealmId,
            owner: UserId,
        ): Stored<AuthRecord.PendingActivation>? = onFindPendingActivation(realm, owner)

        override suspend fun replacePendingActivation(
            read: Stored<AuthRecord.PendingActivation>,
            next: Stored<AuthRecord.PendingActivation>,
        ): Stored<AuthRecord.PendingActivation>? = onReplacePendingActivation(read, next)

        override suspend fun findSignUpCancelToken(realm: RealmId, token: String) = onFindSignUpCancelToken(realm, token)

        override suspend fun removeSignUpCancelTokens(realm: RealmId, owner: UserId) =
            onRemoveSignUpCancelTokens(realm, owner)

        override suspend fun trimSignUpCancelTokens(realm: RealmId, owner: UserId, exceptId: String, keep: Int) =
            onTrimSignUpCancelTokens(realm, owner, exceptId, keep)

        override suspend fun removePendingActivationIfUnclaimed(id: String) = onRemovePendingActivationIfUnclaimed(id)

        override suspend fun removeAuthRecord(id: String) = onRemoveAuthRecord(id)

        override suspend fun findSignUpAttemptNotice(realm: RealmId, owner: UserId) =
            onFindSignUpAttemptNotice(realm, owner)

        override suspend fun insertSignUpAttemptNotice(record: AuthRecord.SignUpAttemptNotice) =
            onInsertSignUpAttemptNotice(record)

        override suspend fun replaceSignUpAttemptNotice(
            read: Stored<AuthRecord.SignUpAttemptNotice>,
            next: Stored<AuthRecord.SignUpAttemptNotice>,
        ) = onReplaceSignUpAttemptNotice(read, next)
    }

    init {
        beforeTest { queuedAuthMails.clear() }

        "Factory" - {
            "invoke" - {
                "should create a new instance with the given parameters" {

                    val deps = lazy { MinimalTestDeps() }
                    val urls = EmailAndPasswordAuth.FrontendUrls(baseUrl = "https://a.b.c")
                    val subject = EmailAndPasswordAuth.Factory(deps, NullLog, lazy { AuthMailQueue.Unconfigured })

                    val result = subject(
                        frontendUrls = urls,
                        capabilities = setOf(
                            AuthProviderModel.Capability.SignIn,
                            AuthProviderModel.Capability.SignUp,
                        )
                    )

                    result.id shouldBe "email-password"
                    result.capabilities shouldContainExactly setOf(
                        AuthProviderModel.Capability.SignIn,
                        AuthProviderModel.Capability.SignUp,
                    )
                }
            }
        }

        "asApiModel" - {
            "should return a correct API model" {

                val deps = lazy { MinimalTestDeps() }
                val urls = EmailAndPasswordAuth.FrontendUrls(baseUrl = "https://a.b.c")
                val factory = EmailAndPasswordAuth.Factory(deps, NullLog, lazy { AuthMailQueue.Unconfigured })
                val subject = factory(urls, setOf(AuthProviderModel.Capability.SignIn))

                val result = subject.asApiModel()

                result.id shouldBe "email-password"
                result.type shouldBe AuthProviderModel.TYPE_EMAIL_PASSWORD
                result.capabilities shouldContainExactly setOf(AuthProviderModel.Capability.SignIn)
                result.config.isEmpty() shouldBe true
            }
        }

        "signIn" - {

            "should throw InvalidCredentials when request is not EmailAndPassword" {
                val deps = lazy { MinimalTestDeps() }
                val urls = EmailAndPasswordAuth.FrontendUrls(baseUrl = "https://a.b.c")
                val factory = EmailAndPasswordAuth.Factory(deps, NullLog, lazy { AuthMailQueue.Unconfigured })
                val subject = factory(urls, setOf(AuthProviderModel.Capability.SignIn))

                // A request that is not EmailAndPassword
                val request = AuthSignInRequest.OAuth("test", "")

                val realm = MinimalTestRealm()

                val error = shouldThrow<AuthError> {
                    subject.signIn(realm, request)
                }

                error.message shouldBe "Invalid request"
            }

            "should throw InvalidCredentials when email is blank" {
                val deps = lazy { MinimalTestDeps() }
                val urls = EmailAndPasswordAuth.FrontendUrls(baseUrl = "https://a.b.c")
                val factory = EmailAndPasswordAuth.Factory(deps, NullLog, lazy { AuthMailQueue.Unconfigured })
                val subject = factory(urls, setOf(AuthProviderModel.Capability.SignIn))

                val request = AuthSignInRequest.EmailAndPassword(
                    provider = subject.id,
                    email = " ",
                    password = "password"
                )

                val realm = MinimalTestRealm()

                val error = shouldThrow<AuthError> {
                    subject.signIn(realm, request)
                }

                error.message shouldBe "Invalid credentials"
            }

            "should throw InvalidCredentials when password is blank" {
                val deps = lazy { MinimalTestDeps() }
                val urls = EmailAndPasswordAuth.FrontendUrls(baseUrl = "https://a.b.c")
                val factory = EmailAndPasswordAuth.Factory(deps, NullLog, lazy { AuthMailQueue.Unconfigured })
                val subject = factory(urls, setOf(AuthProviderModel.Capability.SignIn))

                val request = AuthSignInRequest.EmailAndPassword(
                    provider = subject.id,
                    email = "user@example.com",
                    password = " "
                )

                val realm = MinimalTestRealm()

                val error = shouldThrow<AuthError> {
                    subject.signIn(realm, request)
                }

                error.message shouldBe "Invalid credentials"
            }

            // ULTRA-00051: an unknown address costs one hash check, like a known one, or the timing tells
            "should throw InvalidCredentials when user is not found by email, after one check against a dummy hash" {
                val hashed = mutableListOf<String>()
                val checks = mutableListOf<Pair<String, String>>()
                val subject = EmailAndPasswordAuth(
                    capabilities = setOf(AuthProviderModel.Capability.SignIn),
                    frontendUrls = EmailAndPasswordAuth.FrontendUrls(baseUrl = "https://a.b.c"),
                    log = NullLog,
                    services = lazy {
                        TestServices(
                            onHashPassword = { "hash-of-$it".also { hash -> hashed.add(hash) } },
                            onCheckPassword = { plaintext, hash -> checks.add(plaintext to hash).let { false } },
                        )
                    },
                )

                val request = AuthSignInRequest.EmailAndPassword(
                    provider = subject.id,
                    email = "user@example.com",
                    password = "password"
                )

                val realm = MinimalTestRealm(
                    onLoadUserByEmail = {
                        it shouldBe EmailAddress("user@example.com")
                        null // user not found
                    }
                )

                val error = shouldThrow<AuthError> {
                    subject.signIn(realm, request)
                }

                error.message shouldBe "Invalid credentials"
                error.code shouldBe AuthError.Code.INVALID_CREDENTIALS

                withClue("one check of the given password against a hash the configured hasher made") {
                    hashed.size shouldBe 1
                    checks shouldBe listOf("password" to hashed.single())
                }
            }

            "should throw InvalidCredentials when password is wrong" {

                val storedUser = Stored(_id = "user-id", value = MinimalTestUser())

                val services = lazy<EmailAndPasswordAuth.Services> {
                    TestServices(
                        onCheckPassword = { _, _ -> false }, // password does not match
                        onFindLatestPasswordRecord = { _, _ ->
                            Stored(
                                _id = "password-id",
                                value = AuthRecord.Password(
                                    realm = RealmId("test-realm"),
                                    ownerId = UserId(storedUser._id),
                                    token = "hashed-password"
                                )
                            )
                        }
                    )
                }

                val subject = EmailAndPasswordAuth(
                    capabilities = setOf(AuthProviderModel.Capability.SignIn),
                    log = NullLog,
                    frontendUrls = EmailAndPasswordAuth.FrontendUrls(baseUrl = "https://a.b.c"),
                    services = services
                )

                val request = AuthSignInRequest.EmailAndPassword(
                    provider = subject.id,
                    email = "user@example.com",
                    password = "wrong-password"
                )

                val realm = MinimalTestRealm(
                    onLoadUserByEmail = { storedUser } // user is found
                )

                val error = shouldThrow<AuthError> {
                    subject.signIn(realm, request)
                }

                error.message shouldBe "Invalid credentials"
            }

            // ULTRA-00051: an account without a password (email first, SSO only) costs the same hash check
            "an account WITHOUT a password record is refused after one check against a dummy hash" {
                val hashed = mutableListOf<String>()
                val checks = mutableListOf<Pair<String, String>>()
                val subject = EmailAndPasswordAuth(
                    capabilities = setOf(AuthProviderModel.Capability.SignIn),
                    log = NullLog,
                    frontendUrls = EmailAndPasswordAuth.FrontendUrls(baseUrl = "https://a.b.c"),
                    services = lazy {
                        TestServices(
                            onHashPassword = { "hash-of-$it".also { hash -> hashed.add(hash) } },
                            onCheckPassword = { plaintext, hash -> checks.add(plaintext to hash).let { false } },
                            onFindLatestPasswordRecord = { _, _ -> null },
                        )
                    },
                )

                val error = shouldThrow<AuthError> {
                    subject.signIn(
                        MinimalTestRealm(onLoadUserByEmail = { Stored(_id = "user-id", value = MinimalTestUser()) }),
                        AuthSignInRequest.EmailAndPassword(
                            provider = subject.id, email = "user@example.com", password = "pw",
                        ),
                    )
                }

                error.code shouldBe AuthError.Code.INVALID_CREDENTIALS
                hashed.size shouldBe 1
                checks shouldBe listOf("pw" to hashed.single())
            }

            "a password over 256 characters is refused before the user is even loaded, so the address cannot matter" {
                // ULTRA-00296: the realm's loadByEmail and every service throw if reached.
                val subject = EmailAndPasswordAuth(
                    capabilities = setOf(AuthProviderModel.Capability.SignIn),
                    log = NullLog,
                    frontendUrls = EmailAndPasswordAuth.FrontendUrls(baseUrl = "https://a.b.c"),
                    services = lazy { TestServices() },
                )

                listOf(257, 100_000).forEach { length ->
                    shouldThrow<AuthError> {
                        subject.signIn(
                            MinimalTestRealm(),
                            AuthSignInRequest.EmailAndPassword(provider = subject.id, email = "user@example.com", password = "x".repeat(length)),
                        )
                    }.message shouldBe "Invalid credentials"
                }
            }

            "should return the user on successful sign in" {

                val storedUser = Stored(_id = "user-id", value = MinimalTestUser())

                val services = lazy<EmailAndPasswordAuth.Services> {
                    TestServices(
                        onCheckPassword = { _, _ -> true }, // password matches
                        onFindLatestPasswordRecord = { _, _ ->
                            Stored(
                                _id = "password-id",
                                value = AuthRecord.Password(
                                    realm = RealmId("test-realm"),
                                    ownerId = UserId(storedUser._id),
                                    token = "hashed-password"
                                )
                            )
                        },
                        onFindPendingActivation = { _, _ -> null }, // the account is activated
                    )
                }

                val subject = EmailAndPasswordAuth(
                    capabilities = setOf(AuthProviderModel.Capability.SignIn),
                    log = NullLog,
                    frontendUrls = EmailAndPasswordAuth.FrontendUrls(baseUrl = "https://a.b.c"),
                    services = services
                )

                val request = AuthSignInRequest.EmailAndPassword(
                    provider = subject.id,
                    email = "user@example.com",
                    password = "correct-password"
                )

                val realm = MinimalTestRealm(
                    onLoadUserByEmail = { storedUser }
                )

                val result = subject.signIn(realm, request)

                result shouldBe storedUser
            }

            "rehash (ULTRA-00066): a proven password with an OUTDATED hash is re-hashed in place; a current one is not" {
                val storedUser = Stored(_id = "user-id", value = MinimalTestUser())
                val record = Stored(
                    _id = "password-id",
                    value = AuthRecord.Password(realm = RealmId("test-realm"), ownerId = UserId(storedUser._id), token = "old-hash"),
                )

                fun subjectWith(outdated: Boolean, replace: suspend (Stored<AuthRecord.Password>) -> Boolean) =
                    EmailAndPasswordAuth(
                        capabilities = setOf(AuthProviderModel.Capability.SignIn),
                        log = NullLog,
                        frontendUrls = EmailAndPasswordAuth.FrontendUrls(baseUrl = "https://a.b.c"),
                        services = lazy {
                            TestServices(
                                onCheckPassword = { plaintext, _ -> plaintext == "correct-password" },
                                onPasswordNeedsRehash = { it == "old-hash" && outdated },
                                onHashPassword = { "new-hash-of-$it" },
                                onReplacePasswordRecord = replace,
                                onFindLatestPasswordRecord = { _, _ -> record },
                                onFindPendingActivation = { _, _ -> null },
                            )
                        },
                    )

                fun request(password: String) =
                    AuthSignInRequest.EmailAndPassword(provider = EmailAndPasswordAuth.ID, email = "user@example.com", password = password)

                val realm = MinimalTestRealm(onLoadUserByEmail = { storedUser })

                withClue("outdated: the SAME record (in place), the new hash of the proven password") {
                    val written = mutableListOf<Stored<AuthRecord.Password>>()
                    subjectWith(outdated = true) { written += it; true }.signIn(realm, request("correct-password")) shouldBe storedUser

                    written.single()._id shouldBe "password-id"
                    written.single().resolve().token shouldBe "new-hash-of-correct-password"
                }

                withClue("current: nothing written") {
                    val written = mutableListOf<Stored<AuthRecord.Password>>()
                    subjectWith(outdated = false) { written += it; true }.signIn(realm, request("correct-password")) shouldBe
                        storedUser

                    written shouldBe emptyList()
                }

                withClue("a wrong password re-hashes nothing, outdated or not") {
                    val written = mutableListOf<Stored<AuthRecord.Password>>()
                    shouldThrow<AuthError> {
                        subjectWith(outdated = true) { written += it; true }.signIn(realm, request("wrong-password"))
                    }

                    written shouldBe emptyList()
                }

                withClue("a new hash the hasher cannot verify is never written (a compound nested in a compound)") {
                    val written = mutableListOf<Stored<AuthRecord.Password>>()
                    val subject = EmailAndPasswordAuth(
                        capabilities = setOf(AuthProviderModel.Capability.SignIn),
                        log = NullLog,
                        frontendUrls = EmailAndPasswordAuth.FrontendUrls(baseUrl = "https://a.b.c"),
                        services = lazy {
                            TestServices(
                                // The stored hash checks; what the primary makes now does not.
                                onCheckPassword = { plaintext, hash -> plaintext == "correct-password" && hash == "old-hash" },
                                onPasswordNeedsRehash = { true },
                                onHashPassword = { "unverifiable-$it" },
                                onReplacePasswordRecord = { written += it; true },
                                onFindLatestPasswordRecord = { _, _ -> record },
                                onFindPendingActivation = { _, _ -> null },
                            )
                        },
                    )

                    subject.signIn(realm, request("correct-password")) shouldBe storedUser
                    written shouldBe emptyList()
                }

                withClue("a failing rewrite never fails the sign-in, also when the store's failure is no Exception (Karango's)") {
                    subjectWith(outdated = true) { throw object : Throwable("the store is down") {} }
                        .signIn(realm, request("correct-password")) shouldBe storedUser
                }
            }

            "a pending account signed up BEFORE email first refuses its sign-up password, exactly like a wrong one" {
                // The credentials are CORRECT here. Anything less would pass for the wrong reason —
                // the point is that a valid password is not enough until the address is proven. Since email
                // first, a pending account has no password at all; one signed up before still has it.

                val storedUser = Stored(_id = "user-id", value = MinimalTestUser())

                val services = lazy<EmailAndPasswordAuth.Services> {
                    TestServices(
                        onCheckPassword = { _, _ -> true },
                        onFindLatestPasswordRecord = { _, _ ->
                            Stored(
                                _id = "password-id",
                                value = AuthRecord.Password(
                                    realm = RealmId("test-realm"),
                                    ownerId = UserId(storedUser._id),
                                    token = "hashed-password"
                                )
                            )
                        },
                        onFindPendingActivation = { realm, owner ->
                            owner shouldBe UserId(storedUser._id)
                            Stored(
                                _id = "pending-activation",
                                value = AuthRecord.PendingActivation(realm = realm, ownerId = owner),
                            )
                        },
                    )
                }

                val subject = EmailAndPasswordAuth(
                    capabilities = setOf(AuthProviderModel.Capability.SignIn),
                    log = NullLog,
                    frontendUrls = EmailAndPasswordAuth.FrontendUrls(baseUrl = "https://a.b.c"),
                    services = services
                )

                val request = AuthSignInRequest.EmailAndPassword(
                    provider = subject.id,
                    email = "user@example.com",
                    password = "correct-password"
                )

                val realm = MinimalTestRealm(
                    onLoadUserByEmail = { storedUser }
                )

                val error = shouldThrow<AuthError> {
                    subject.signIn(realm, request)
                }

                error.message shouldBe "Invalid credentials"
            }

            "a RETIRED key never signs in — the account is not even looked up" {
                // `onLoadUserByEmail` keeps its exploding default.
                val retired = AccountRetirement.of(UserId("users/1")).rename(EmailAddress.of("user@example.com"))
                val subject = EmailAndPasswordAuth(
                    capabilities = setOf(AuthProviderModel.Capability.SignIn),
                    log = NullLog,
                    frontendUrls = EmailAndPasswordAuth.FrontendUrls(baseUrl = "https://a.b.c"),
                    services = lazy { TestServices() },
                )

                shouldThrow<AuthError> {
                    subject.signIn(
                        MinimalTestRealm(),
                        AuthSignInRequest.EmailAndPassword(provider = subject.id, email = retired.value, password = "pw"),
                    )
                }.message shouldBe "Invalid credentials"
            }

            "a CLAIMED account refuses sign-in, even with the right password" {
                val storedUser = Stored(_id = "user-id", value = MinimalTestUser())
                val subject = EmailAndPasswordAuth(
                    capabilities = setOf(AuthProviderModel.Capability.SignIn),
                    log = NullLog,
                    frontendUrls = EmailAndPasswordAuth.FrontendUrls(baseUrl = "https://a.b.c"),
                    services = lazy {
                        TestServices(
                            onCheckPassword = { _, _ -> true },
                            onFindLatestPasswordRecord = { realm, owner ->
                                Stored(_id = "pw", value = AuthRecord.Password(realm = realm, ownerId = owner, token = "h"))
                            },
                            onFindPendingActivation = { realm, owner ->
                                Stored(
                                    _id = "pending",
                                    value = AuthRecord.PendingActivation(
                                        realm = realm, ownerId = owner,
                                        claimedBy = AuthRecord.PendingActivation.CLAIMED_BY_RETIRE,
                                    ),
                                )
                            },
                        )
                    },
                )

                val error = shouldThrow<AuthError> {
                    subject.signIn(
                        MinimalTestRealm(onLoadUserByEmail = { storedUser }),
                        AuthSignInRequest.EmailAndPassword(provider = subject.id, email = "user@example.com", password = "pw"),
                    )
                }

                error.message shouldBe "Invalid credentials"
            }
        }

        "signUp" - {

            "should throw when request is not for email and password" {
                // Setup
                val services = lazy { TestServices() }
                val subject = EmailAndPasswordAuth(
                    capabilities = setOf(AuthProviderModel.Capability.SignUp),
                    frontendUrls = EmailAndPasswordAuth.FrontendUrls(baseUrl = "https://a.b.c"),
                    log = NullLog,
                    services = services,
                )

                // A sign-up request that is not for email and password
                val request = AuthSignUpRequest.OAuth("test", "")
                val realm = MinimalTestRealm()

                // Execute & Verify
                val error = shouldThrow<AuthError> {
                    subject.signUp(realm, request)
                }

                error.message shouldBe "Invalid request"
            }

            "should throw when email is blank" {
                // Setup
                val services = lazy { TestServices() }
                val subject = EmailAndPasswordAuth(
                    capabilities = setOf(AuthProviderModel.Capability.SignUp),
                    frontendUrls = EmailAndPasswordAuth.FrontendUrls(baseUrl = "https://a.b.c"),
                    log = NullLog,
                    services = services,
                )
                val request = AuthSignUpRequest.EmailAndPassword(
                    provider = subject.id,
                    email = " "
                )
                val realm = MinimalTestRealm()

                // Execute & Verify
                val error = shouldThrow<AuthError> {
                    subject.signUp(realm, request)
                }
                error.message shouldBe "Invalid request"
            }

            "should throw when email is not a valid email" {
                // Setup
                val services = lazy { TestServices() }
                val subject = EmailAndPasswordAuth(
                    capabilities = setOf(AuthProviderModel.Capability.SignUp),
                    frontendUrls = EmailAndPasswordAuth.FrontendUrls(baseUrl = "https://a.b.c"),
                    log = NullLog,
                    services = services,
                )
                val request = AuthSignUpRequest.EmailAndPassword(
                    provider = subject.id,
                    email = "this-is-not-an-email"
                )
                val realm = MinimalTestRealm()

                // Execute & Verify
                val error = shouldThrow<AuthError> {
                    subject.signUp(realm, request)
                }
                error.message shouldBe "Invalid request"
            }

            "a sign-up whose user cannot be created (a concurrent sign-up won the index) is refused, also for a Throwable" {
                // A Karango user repository fails with Throwables, not Exceptions; that was a 500.
                val subject = EmailAndPasswordAuth(
                    capabilities = setOf(AuthProviderModel.Capability.SignUp),
                    frontendUrls = EmailAndPasswordAuth.FrontendUrls(baseUrl = "https://a.b.c"),
                    log = NullLog,
                    services = lazy { TestServices() },
                )
                listOf(
                    object : Throwable("unique constraint violated") {} to "User already exists",
                    // A realm without sign-up refuses with its own AuthError: its message survives.
                    AuthError.notSupported() to "Not supported",
                ).forEach { (failure, answer) ->
                    val realm = MinimalTestRealm(onLoadUserByEmail = { null }, onCreateUserForSignup = { throw failure })

                    withClue(failure.message) {
                        shouldThrow<AuthError> {
                            subject.signUp(realm, AuthSignUpRequest.EmailAndPassword(provider = subject.id, email = "new@example.com"))
                        }.message shouldBe answer
                    }
                }
            }

            // ULTRA-00051: the address of an ACTIVE account answers like a fresh sign-up; its owner gets a notice
            "an ACTIVE user's address answers like a fresh sign-up and mails the owner a notice" {
                // Setup: the first notice of this owner, so its record is inserted
                val inserted = mutableListOf<AuthRecord.SignUpAttemptNotice>()
                val services = lazy {
                    TestServices(
                        onFindPendingActivation = { _, _ -> null },
                        onInstantNow = { MpInstant.parse("2026-12-10T10:00:00Z") },
                        onFindSignUpAttemptNotice = { _, _ -> null },
                        onInsertSignUpAttemptNotice = { inserted.add(it); true },
                    )
                }
                val existing = Stored(_id = "existing-user", value = MinimalTestUser())
                val noticed = mutableListOf<Stored<MinimalTestUser>>()
                val subject = EmailAndPasswordAuth(
                    capabilities = setOf(AuthProviderModel.Capability.SignUp),
                    frontendUrls = EmailAndPasswordAuth.FrontendUrls(baseUrl = "https://a.b.c"),
                    log = NullLog,
                    services = services,
                )
                val request = AuthSignUpRequest.EmailAndPassword(
                    provider = subject.id,
                    email = "test@example.com"
                )
                // An ACTIVE account: no marker. Only the notice may be mailed: no activation mail, no link.
                val realm = MinimalTestRealm(
                    passwordPolicy = PasswordPolicy.default,
                    onLoadUserByEmail = {
                        it shouldBe EmailAddress("test@example.com")
                        existing
                    },
                    // The re-read before the notice: still the same active account
                    onLoadUserById = { existing },
                    getMessaging = {
                        TestMessaging(onSendSignUpAttemptEmail = { noticed.add(it); EmailResult.ofMessageId("id") })
                    },
                )

                // Execute & Verify
                subject.signUp(realm, request) shouldBe
                        AuthProvider.SignUpResult(user = existing, requiresActivation = true)
                subject.work(realm)
                noticed shouldBe listOf(existing)
                inserted.map { it.ownerId to it.createdAt } shouldBe
                        listOf(UserId("existing-user") to MpInstant.parse("2026-12-10T10:00:00Z"))
            }

            // ULTRA-00051 round 1: the notice waits out the growing delay of re-sent activation mails, silently
            "a notice within the account's delay sends nothing, and the answer stays the same" {
                val now = MpInstant.parse("2026-12-10T10:00:00Z")
                val existing = Stored(_id = "existing-user", value = MinimalTestUser())
                // One notice sent 1 minute ago: the first delay (5 minutes by default) has not passed
                val record = Stored(
                    _id = "system_auth_records/sun-x",
                    value = AuthRecord.SignUpAttemptNotice(
                        realm = RealmId("test"), ownerId = UserId("existing-user"), createdAt = now.minus(1.minutes),
                    ),
                )
                val replaced = mutableListOf<AuthRecord.SignUpAttemptNotice>()
                val noticed = mutableListOf<Stored<MinimalTestUser>>()

                fun subjectAt(at: MpInstant) = EmailAndPasswordAuth(
                    capabilities = setOf(AuthProviderModel.Capability.SignUp),
                    frontendUrls = EmailAndPasswordAuth.FrontendUrls(baseUrl = "https://a.b.c"),
                    log = NullLog,
                    services = lazy {
                        TestServices(
                            onFindPendingActivation = { _, _ -> null },
                            onInstantNow = { at },
                            onFindSignUpAttemptNotice = { _, _ -> record },
                            onReplaceSignUpAttemptNotice = { _, next -> replaced.add(next.value); next },
                        )
                    },
                )
                val realm = MinimalTestRealm(
                    onLoadUserByEmail = { existing },
                    onLoadUserById = { existing },
                    getMessaging = {
                        TestMessaging(onSendSignUpAttemptEmail = { noticed.add(it); EmailResult.ofMessageId("id") })
                    },
                )
                val request = AuthSignUpRequest.EmailAndPassword(provider = "email-password", email = "test@example.com")

                subjectAt(now).signUp(realm, request) shouldBe
                        AuthProvider.SignUpResult(user = existing, requiresActivation = true)
                subjectAt(now).work(realm)
                noticed shouldBe emptyList()
                replaced shouldBe emptyList()

                // Past the delay: the slot is reserved by a replace, then one notice is queued and goes out
                subjectAt(now.plus(5.minutes)).signUp(realm, request) shouldBe
                        AuthProvider.SignUpResult(user = existing, requiresActivation = true)
                subjectAt(now).work(realm)
                noticed shouldBe listOf(existing)
                replaced.map { it.resends to it.lastSentAt } shouldBe listOf(1 to now.plus(5.minutes))
            }

            "a notice past its delay whose REPLACE lost to a concurrent one sends nothing" {
                val now = MpInstant.parse("2026-12-10T10:00:00Z")
                val existing = Stored(_id = "existing-user", value = MinimalTestUser())
                val record = Stored(
                    _id = "system_auth_records/sun-x",
                    value = AuthRecord.SignUpAttemptNotice(
                        realm = RealmId("test"), ownerId = UserId("existing-user"), createdAt = now.minus(1.hours),
                    ),
                )
                val noticed = mutableListOf<Stored<MinimalTestUser>>()
                var replaces = 0
                val subject = EmailAndPasswordAuth(
                    capabilities = setOf(AuthProviderModel.Capability.SignUp),
                    frontendUrls = EmailAndPasswordAuth.FrontendUrls(baseUrl = "https://a.b.c"),
                    log = NullLog,
                    services = lazy {
                        TestServices(
                            onFindPendingActivation = { _, _ -> null },
                            onInstantNow = { now },
                            onFindSignUpAttemptNotice = { _, _ -> record },
                            onReplaceSignUpAttemptNotice = { _, _ -> replaces++; null },
                        )
                    },
                )
                val realm = MinimalTestRealm(
                    onLoadUserByEmail = { existing },
                    onLoadUserById = { existing },
                    getMessaging = {
                        TestMessaging(onSendSignUpAttemptEmail = { noticed.add(it); EmailResult.ofMessageId("id") })
                    },
                )

                subject.signUp(realm, AuthSignUpRequest.EmailAndPassword(provider = subject.id, email = "test@example.com")) shouldBe
                        AuthProvider.SignUpResult(user = existing, requiresActivation = true)
                subject.work(realm)
                replaces shouldBe 1
                noticed shouldBe emptyList()
            }

            // ULTRA-00051 round 2: an expired pending address signs up anew and mails at once; an active one must too
            "a notice cycle older than the pending-account lifetime restarts at the first delay, with this notice" {
                val start = MpInstant.parse("2026-12-01T10:00:00Z")
                val config = RealmTokenConfig()
                val existing = Stored(_id = "existing-user", value = MinimalTestUser())
                // A grown cycle: the next notice would wait the longest delay
                val record = Stored(
                    _id = "system_auth_records/sun-x",
                    value = AuthRecord.SignUpAttemptNotice(
                        realm = RealmId("test"), ownerId = UserId("existing-user"), createdAt = start,
                        resends = 9, lastSentAt = start.plus(config.pendingAccountLifetime).minus(1.hours),
                    ),
                )
                val now = start.plus(config.pendingAccountLifetime).plus(1.minutes)
                val replaced = mutableListOf<AuthRecord.SignUpAttemptNotice>()
                val noticed = mutableListOf<Stored<MinimalTestUser>>()
                val subject = EmailAndPasswordAuth(
                    capabilities = setOf(AuthProviderModel.Capability.SignUp),
                    frontendUrls = EmailAndPasswordAuth.FrontendUrls(baseUrl = "https://a.b.c"),
                    log = NullLog,
                    services = lazy {
                        TestServices(
                            onFindPendingActivation = { _, _ -> null },
                            onInstantNow = { now },
                            onFindSignUpAttemptNotice = { _, _ -> record },
                            onReplaceSignUpAttemptNotice = { _, next -> replaced.add(next.value); next },
                        )
                    },
                )
                val realm = MinimalTestRealm(
                    tokenConfig = config,
                    onLoadUserByEmail = { existing },
                    onLoadUserById = { existing },
                    getMessaging = {
                        TestMessaging(onSendSignUpAttemptEmail = { noticed.add(it); EmailResult.ofMessageId("id") })
                    },
                )

                subject.signUp(realm, AuthSignUpRequest.EmailAndPassword(provider = subject.id, email = "test@example.com"))
                subject.work(realm)

                noticed shouldBe listOf(existing)
                replaced.single().let {
                    withClue("resends still grows (the replace's condition); the new cycle indexes from here") {
                        it.resends shouldBe 10
                        it.cycleFirst shouldBe 10
                        it.cycleStartedAt shouldBe now
                        it.lastSentAt shouldBe now
                    }
                }
            }

            "a notice whose slot another sign-up took (insert or replace lost) sends nothing" {
                val noticed = mutableListOf<Stored<MinimalTestUser>>()
                val existing = Stored(_id = "existing-user", value = MinimalTestUser())
                val subject = EmailAndPasswordAuth(
                    capabilities = setOf(AuthProviderModel.Capability.SignUp),
                    frontendUrls = EmailAndPasswordAuth.FrontendUrls(baseUrl = "https://a.b.c"),
                    log = NullLog,
                    services = lazy {
                        TestServices(
                            onFindPendingActivation = { _, _ -> null },
                            onInstantNow = { MpInstant.parse("2026-12-10T10:00:00Z") },
                            onFindSignUpAttemptNotice = { _, _ -> null },
                            onInsertSignUpAttemptNotice = { false },
                        )
                    },
                )
                val realm = MinimalTestRealm(
                    onLoadUserByEmail = { existing },
                    onLoadUserById = { existing },
                    getMessaging = {
                        TestMessaging(onSendSignUpAttemptEmail = { noticed.add(it); EmailResult.ofMessageId("id") })
                    },
                )

                subject.signUp(realm, AuthSignUpRequest.EmailAndPassword(provider = subject.id, email = "test@example.com")) shouldBe
                        AuthProvider.SignUpResult(user = existing, requiresActivation = true)
                subject.work(realm)
                noticed shouldBe emptyList()
            }

            // Round 3, MINOR 4: only a JVM failure or a test's assertion escapes a mail; since ULTRA-00391 the request
            // only queues it, so this holds for the queue (the worker's half: AuthMailJobHandlerSpec in funktor-all)
            "a notice whose queue is a TODO() stub answers like any sign-up; an AssertionError from it escapes" {
                val existing = Stored(_id = "existing-user", value = MinimalTestUser())

                fun subjectFor(queue: suspend (AuthMailJob) -> Unit) = EmailAndPasswordAuth(
                    capabilities = setOf(AuthProviderModel.Capability.SignUp),
                    frontendUrls = EmailAndPasswordAuth.FrontendUrls(baseUrl = "https://a.b.c"),
                    log = NullLog,
                    services = lazy {
                        TestServices(
                            onFindPendingActivation = { _, _ -> null },
                            onInstantNow = { MpInstant.parse("2026-12-10T10:00:00Z") },
                            onFindSignUpAttemptNotice = { _, _ -> null },
                            onInsertSignUpAttemptNotice = { true },
                            onQueueAuthMail = queue,
                        )
                    },
                )

                val realm = MinimalTestRealm(onLoadUserByEmail = { existing }, onLoadUserById = { existing })
                val request = AuthSignUpRequest.EmailAndPassword(provider = "email-password", email = "test@example.com")

                subjectFor { TODO("an app's unfinished queue") }.signUp(realm, request) shouldBe
                        AuthProvider.SignUpResult(user = existing, requiresActivation = true)

                shouldThrow<AssertionError> {
                    subjectFor { throw AssertionError("a test's assertion") }.signUp(realm, request)
                }.message shouldBe "a test's assertion"
            }

            // Round 3, MINOR 1: the existing row may be stale; a retire renames it before it removes the marker
            "an address whose account was retired or renamed meanwhile is signed up anew: no notice to the old row" {
                val now = MpInstant.parse("2026-12-10T10:00:00Z")
                val stale = Stored(_id = "users/old", value = MinimalTestUser(email = EmailAddress("test@example.com")))
                val created = Stored(_id = "users/new", value = MinimalTestUser(email = EmailAddress("test@example.com")))
                val records = mutableListOf<AuthRecord>()

                listOf(
                    // retired: the row now holds the retired key
                    stale.modify { it.copy(email = AccountRetirement.of(UserId(stale._id)).rename(it.email)) },
                    // gone
                    null,
                ).forEach { reread ->
                    val mailed = mutableListOf<String>()
                    val subject = EmailAndPasswordAuth(
                        capabilities = setOf(AuthProviderModel.Capability.SignUp),
                        frontendUrls = EmailAndPasswordAuth.FrontendUrls(baseUrl = "https://a.b.c"),
                        log = NullLog,
                        services = lazy {
                            TestServices(
                                // Only the marker this sign-up created, for the worker: the old row has none
                                onFindPendingActivation = { _, owner ->
                                    records.filterIsInstance<AuthRecord.PendingActivation>()
                                        .lastOrNull { it.ownerId == owner }
                                        ?.let { Stored(_id = "record-${records.lastIndexOf(it) + 1}", value = it) }
                                },
                                onInstantNow = { now },
                                onCreateAuthRecord = { create ->
                                    val record = create()
                                    records.add(record)
                                    Stored(_id = "record-${records.size}", value = record)
                                },
                                onGenerateToken = { "token-$it" },
                                onCapEmailVerificationTokens = { _, _, _, _ -> },
                                onTrimSignUpCancelTokens = { _, _, _, _ -> },
                            )
                        },
                    )
                    val realm = MinimalTestRealm(
                        onLoadUserByEmail = { stale },
                        onLoadUserById = { id -> if (id.value == created._id) created else reread },
                        onCreateUserForSignup = { created },
                        getMessaging = {
                            TestMessaging(
                                onSendAccountActivationEmail = { user, _, _ ->
                                    mailed.add("activation to ${user._id}"); EmailResult.ofMessageId("id")
                                },
                                onSendSignUpAttemptEmail = { mailed.add("notice"); EmailResult.ofMessageId("id") },
                            )
                        },
                    )

                    withClue("re-read: $reread") {
                        subject.signUp(realm, AuthSignUpRequest.EmailAndPassword(provider = subject.id, email = "test@example.com")) shouldBe
                                AuthProvider.SignUpResult(user = created, requiresActivation = true)
                        subject.work(realm)
                        mailed shouldBe listOf("activation to users/new")
                    }
                }
            }

            // Round 3, MINORs 2 and 3: the cycle boundary as `isExpired` has it, and a cycle's own start
            "the notice cycle: expired AT the boundary, and a second cycle counts from its own start" {
                val config = RealmTokenConfig()
                val t0 = MpInstant.parse("2026-11-01T10:00:00Z")
                val existing = Stored(_id = "existing-user", value = MinimalTestUser())

                suspend fun signUpAt(
                    now: MpInstant, notice: AuthRecord.SignUpAttemptNotice,
                ): Pair<Boolean, AuthRecord.SignUpAttemptNotice?> {
                    var replaced: AuthRecord.SignUpAttemptNotice? = null
                    var mailed = false
                    val subject = EmailAndPasswordAuth(
                        capabilities = setOf(AuthProviderModel.Capability.SignUp),
                        frontendUrls = EmailAndPasswordAuth.FrontendUrls(baseUrl = "https://a.b.c"),
                        log = NullLog,
                        services = lazy {
                            TestServices(
                                onFindPendingActivation = { _, _ -> null },
                                onInstantNow = { now },
                                onFindSignUpAttemptNotice = { _, _ ->
                                    Stored(_id = "system_auth_records/sun-x", value = notice)
                                },
                                onReplaceSignUpAttemptNotice = { _, next -> replaced = next.value; next },
                            )
                        },
                    )
                    val realm = MinimalTestRealm(
                        tokenConfig = config,
                        onLoadUserByEmail = { existing },
                        onLoadUserById = { existing },
                        getMessaging = {
                            TestMessaging(onSendSignUpAttemptEmail = { mailed = true; EmailResult.ofMessageId("id") })
                        },
                    )

                    subject.signUp(realm, AuthSignUpRequest.EmailAndPassword(provider = subject.id, email = "test@example.com"))
                    subject.work(realm)

                    return mailed to replaced
                }

                withClue("exactly at createdAt + lifetime the cycle restarts, as a pending account is expired then") {
                    val grown = AuthRecord.SignUpAttemptNotice(
                        realm = RealmId("test"), ownerId = UserId("existing-user"), createdAt = t0,
                        resends = 9, lastSentAt = t0.plus(config.pendingAccountLifetime).minus(1.hours),
                    )
                    val (mailed, next) = signUpAt(t0.plus(config.pendingAccountLifetime), grown)
                    mailed shouldBe true
                    next.shouldNotBeNull().cycleFirst shouldBe 10
                }

                // A second cycle: started 1 hour ago (long after createdAt), its first notice then, one more since
                val cycleAt = t0.plus(30.days)
                val second = AuthRecord.SignUpAttemptNotice(
                    realm = RealmId("test"), ownerId = UserId("existing-user"), createdAt = t0,
                    resends = 6, cycleFirst = 5, cycleStartedAt = cycleAt, lastSentAt = cycleAt.plus(1.minutes),
                )

                withClue("inside the cycle's second delay: nothing") {
                    signUpAt(cycleAt.plus(10.minutes), second) shouldBe (false to null)
                }

                withClue("past it: one notice, the cycle unchanged") {
                    val (mailed, next) = signUpAt(cycleAt.plus(17.minutes), second)
                    mailed shouldBe true
                    next.shouldNotBeNull().let {
                        it.resends shouldBe 7
                        it.cycleFirst shouldBe 5
                        it.cycleStartedAt shouldBe cycleAt
                    }
                }
            }

            "a throwing notice queue or store never fails the sign-up" {
                val existing = Stored(_id = "existing-user", value = MinimalTestUser())
                val realm = MinimalTestRealm(
                    onLoadUserByEmail = { existing },
                    onLoadUserById = { existing },
                    getMessaging = { TestMessaging(onSendSignUpAttemptEmail = { throw IllegalStateException("smtp down") }) },
                )

                listOf(
                    // the queue throws
                    TestServices(
                        onFindPendingActivation = { _, _ -> null },
                        onInstantNow = { MpInstant.parse("2026-12-10T10:00:00Z") },
                        onFindSignUpAttemptNotice = { _, _ -> null },
                        onInsertSignUpAttemptNotice = { true },
                        onQueueAuthMail = { throw IllegalStateException("queue down") },
                    ),
                    // the queue times out: on the request path a timeout is a failure, not an escape (round 3)
                    TestServices(
                        onFindPendingActivation = { _, _ -> null },
                        onInstantNow = { MpInstant.parse("2026-12-10T10:00:00Z") },
                        onFindSignUpAttemptNotice = { _, _ -> null },
                        onInsertSignUpAttemptNotice = { true },
                        onQueueAuthMail = { withTimeout(1.milliseconds) { delay(1.seconds) } },
                    ),
                    // the store throws
                    TestServices(
                        onFindPendingActivation = { _, _ -> null },
                        onInstantNow = { MpInstant.parse("2026-12-10T10:00:00Z") },
                        onFindSignUpAttemptNotice = { _, _ -> throw IllegalStateException("store down") },
                    ),
                ).forEach { services ->
                    val subject = EmailAndPasswordAuth(
                        capabilities = setOf(AuthProviderModel.Capability.SignUp),
                        frontendUrls = EmailAndPasswordAuth.FrontendUrls(baseUrl = "https://a.b.c"),
                        log = NullLog,
                        services = lazy { services },
                    )

                    subject.signUp(realm, AuthSignUpRequest.EmailAndPassword(provider = subject.id, email = "test@example.com")) shouldBe
                            AuthProvider.SignUpResult(user = existing, requiresActivation = true)
                }
            }

            // ULTRA-00051 round 1: a realm whose adapter creates no users (notSupported) must not answer a fresh address
            // with a 400, as an existing one answers 200
            "a sign-up refused as not supported below the provider answers like any sign-up, with no session" {
                val subject = EmailAndPasswordAuth(
                    capabilities = setOf(AuthProviderModel.Capability.SignUp),
                    frontendUrls = EmailAndPasswordAuth.FrontendUrls(baseUrl = "https://a.b.c"),
                    log = NullLog,
                    services = lazy { TestServices() },
                )

                fun realmCreating(failure: Throwable) = MinimalTestRealm(
                    onLoadUserByEmail = { null },
                    onCreateUserForSignup = { throw failure },
                    getProviders = { listOf(subject) },
                )

                val request = AuthSignUpRequest.EmailAndPassword(provider = subject.id, email = "new@example.com")

                realmCreating(AuthError.notSupported()).signUp(request) shouldBe
                        AuthSignUpResponse(signIn = null, requiresActivation = true)

                withClue("through another provider (SSO) the refusal stays a refusal") {
                    val sso = object : AuthProvider {
                        override val id = "sso-stub"
                        override val capabilities = setOf(AuthProviderModel.Capability.SignUp)
                        override fun asApiModel(): AuthProviderModel = error("Not needed for test")
                    }
                    val realm = MinimalTestRealm(onLoadUserByEmail = { null }, getProviders = { listOf(sso) })

                    shouldThrow<AuthError> {
                        realm.signUp(AuthSignUpRequest.EmailAndPassword(provider = sso.id, email = "new@example.com"))
                    }.code shouldBe AuthError.Code.NOT_SUPPORTED
                }

                withClue("any other refusal still throws") {
                    shouldThrow<AuthError> {
                        realmCreating(object : Throwable("unique constraint violated") {}).signUp(request)
                    }.code shouldBe AuthError.Code.INVALID_REQUEST
                }
            }

            // ULTRA-00051 round 1: the losers of a sign-up race on a fresh address answer like the winner
            "a sign-up that loses the unique index to a concurrent one answers like it, and mails nothing" {
                val winner = Stored(_id = "winner", value = MinimalTestUser())
                var loads = 0
                val subject = EmailAndPasswordAuth(
                    capabilities = setOf(AuthProviderModel.Capability.SignUp),
                    frontendUrls = EmailAndPasswordAuth.FrontendUrls(baseUrl = "https://a.b.c"),
                    // Exploding defaults: no record, no token, no mail
                    log = NullLog,
                    services = lazy { TestServices() },
                )
                val mailed = mutableListOf<String>()
                val realm = MinimalTestRealm(
                    // Nobody at the first look, the winner at the second
                    onLoadUserByEmail = { if (loads++ == 0) null else winner },
                    onCreateUserForSignup = { throw object : Throwable("unique constraint violated") {} },
                    getMessaging = {
                        TestMessaging(
                            onSendAccountActivationEmail = { _, _, _ -> mailed.add("activation"); EmailResult.ofMessageId("id") },
                            onSendSignUpAttemptEmail = { mailed.add("notice"); EmailResult.ofMessageId("id") },
                        )
                    },
                )

                subject.signUp(realm, AuthSignUpRequest.EmailAndPassword(provider = subject.id, email = "new@example.com")) shouldBe
                        AuthProvider.SignUpResult(user = winner, requiresActivation = true)
                loads shouldBe 2
                mailed shouldBe emptyList()
            }

            // ULTRA-00051 round 2: a throwing recovery mail answered a known address with a 500, an unknown one with 200
            "a password-reset request whose mail THROWS answers like one for an unknown address: both only queue" {
                val user = Stored(_id = "user-id", value = MinimalTestUser())
                val subject = EmailAndPasswordAuth(
                    capabilities = setOf(AuthProviderModel.Capability.SignIn),
                    frontendUrls = EmailAndPasswordAuth.FrontendUrls(baseUrl = "https://a.b.c/auth"),
                    log = NullLog,
                    services = lazy {
                        TestServices(
                            onFindPendingActivation = { _, _ -> null },
                            onGenerateToken = { "token-$it" },
                            onInstantNow = { MpInstant.parse("2026-12-10T10:00:00Z") },
                            onCreateAuthRecord = { create -> Stored(_id = "record-1", value = create()) },
                        )
                    },
                )
                val request = AuthRecoverAccountRequest.InitPasswordReset(provider = subject.id, email = "user@example.com")

                val known = MinimalTestRealm(
                    onLoadUserByEmail = { user },
                    getMessaging = { TestMessaging(onSendPasswordRecoveryEmil = { _, _ -> throw IllegalStateException("smtp down") }) },
                )
                val unknown = MinimalTestRealm(onLoadUserByEmail = { null })

                subject.recoverAccountInitPasswordReset(known, request) shouldBe AuthRecoverAccountResponse.InitPasswordReset
                subject.recoverAccountInitPasswordReset(unknown, request) shouldBe AuthRecoverAccountResponse.InitPasswordReset

                // ULTRA-00391: the same job for both; the worker finds the account, or not, and its throw is retried
                val job = AuthMailJob.PasswordRecovery(realm = known.id.value, address = "user@example.com")
                queuedAuthMails shouldBe listOf(job, job)
                shouldThrow<IllegalStateException> { subject.performMail(known, job) }
                subject.performMail(unknown, job) shouldBe null
            }

            // ULTRA-00391 gate round 2: a users repo that answers another account is no one to mail
            "a mail job sends nothing when the realm loads a different user than the job names" {
                val other = Stored(_id = "other-id", value = MinimalTestUser())
                var sent = 0
                val subject = EmailAndPasswordAuth(
                    capabilities = setOf(AuthProviderModel.Capability.SignIn),
                    frontendUrls = EmailAndPasswordAuth.FrontendUrls(baseUrl = "https://a.b.c/auth"),
                    log = NullLog,
                    services = lazy { TestServices() },
                )
                val realm = MinimalTestRealm(
                    onLoadUserById = { other },
                    getMessaging = {
                        TestMessaging(onSendPasswordChangedEmail = { sent++; EmailResult.ofMessageId("m") })
                    },
                )

                subject.performMail(realm, AuthMailJob.PasswordChanged(realm = realm.id.value, user = "user-id")) shouldBe null
                sent shouldBe 0
            }

            // ULTRA-00391 gate round 2: what a failed, a throwing and a cancelled activation send leave behind
            // Round 3: only the worker's own stop keeps the tokens; an assertion or a foreign cancellation is a failed try
            listOf(
                "fails", "throws", "asserts", "meets a foreign cancellation", "is stopped with the worker", "succeeds",
                "succeeds, but cutting the older links fails", "has its cancel token fail",
            ).forEach { outcome ->
                "an activation send that $outcome: tokens kept only when out or maybe out, older links cut only after success" {
                    val now = MpInstant.parse("2026-12-10T10:00:00Z")
                    val user = Stored(_id = "user-id", value = MinimalTestUser())
                    val created = mutableListOf<String>()
                    val removed = mutableListOf<String>()
                    val cutOlder = mutableListOf<String>()
                    val marker = Stored(
                        _id = "marker-1",
                        value = AuthRecord.PendingActivation(realm = RealmId("test-realm"), ownerId = UserId(user._id), createdAt = now),
                    )

                    val subject = EmailAndPasswordAuth(
                        capabilities = setOf(AuthProviderModel.Capability.SignUp),
                        frontendUrls = EmailAndPasswordAuth.FrontendUrls(baseUrl = "https://a.b.c/auth"),
                        log = NullLog,
                        services = lazy {
                            TestServices(
                                onFindPendingActivation = { _, _ -> marker },
                                onGenerateToken = { "token-$it" },
                                onInstantNow = { now },
                                onCreateAuthRecord = { create ->
                                    val record = create()
                                    if (outcome == "has its cancel token fail" && record is AuthRecord.SignUpCancelToken) {
                                        error("store down")
                                    }
                                    Stored(_id = "record-${created.size + 1}", value = record).also { created += it._id }
                                },
                                onRemoveAuthRecord = { id -> removed += id; true },
                                onCapEmailVerificationTokens = { _, _, _, _ ->
                                    if (outcome == "succeeds, but cutting the older links fails") error("store down")
                                    cutOlder += "cap"
                                },
                                onTrimSignUpCancelTokens = { _, _, _, _ -> cutOlder += "trim" },
                            )
                        },
                    )

                    val realm = MinimalTestRealm(
                        onLoadUserById = { user },
                        getDeps = { NullStorageTestDeps(kronos = Kronos.fixed(now)) },
                        getMessaging = {
                            TestMessaging(
                                onSendAccountActivationEmail = { _, _, _ ->
                                    when (outcome) {
                                        "fails" -> EmailResult.error("bounced")
                                        "throws" -> throw IllegalStateException("smtp down")
                                        "asserts" -> throw AssertionError("https://a.b.c/auth/activate/token-32")
                                        "meets a foreign cancellation" -> throw CancellationException("not the worker's")
                                        "is stopped with the worker" -> {
                                            currentCoroutineContext().cancel()
                                            throw CancellationException("the worker stops")
                                        }
                                        else -> EmailResult.ofMessageId("m-1")
                                    }
                                }
                            )
                        },
                    )
                    val job = AuthMailJob.Activation(realm = realm.id.value, user = user._id, marker = marker._id, resends = 0)

                    // On a coroutine of its own, so the worker's stop ends only it
                    val tried = async { runCatching { subject.performMail(realm, job) } }
                    val answer = runCatching { tried.await() }.fold({ it }, { Result.failure(it) })

                    when (outcome) {
                        "fails" -> answer.getOrThrow().shouldNotBeNull().success shouldBe false
                        "throws", "has its cancel token fail" -> answer.exceptionOrNull().shouldBeInstanceOf<IllegalStateException>()
                        "asserts" -> answer.exceptionOrNull().shouldBeInstanceOf<AssertionError>()
                        "meets a foreign cancellation", "is stopped with the worker" ->
                            answer.exceptionOrNull().shouldBeInstanceOf<CancellationException>()
                        // The mail is out: a failing cut must not fail the try, or the retry mails again
                        else -> answer.getOrThrow().shouldNotBeNull().success shouldBe true
                    }

                    withClue("the tokens of this try") {
                        created shouldBe if (outcome == "has its cancel token fail") listOf("record-1") else listOf("record-1", "record-2")
                    }

                    when (outcome) {
                        // The worker stops: the mail may be out, its links stay
                        "is stopped with the worker", "succeeds", "succeeds, but cutting the older links fails" ->
                            removed.shouldBeEmpty()

                        else -> removed shouldBe created
                    }

                    cutOlder shouldBe when (outcome) {
                        "succeeds" -> listOf("cap", "trim")
                        else -> emptyList()
                    }
                }
            }

            // ULTRA-00051 round 1: a throwing activation mail failed only the fresh sign-up (a 500 next to the others' 200)
            "a fresh sign-up whose activation mail THROWS still answers like any sign-up" {
                val storedUser = Stored(_id = "user-id", value = MinimalTestUser())
                val created = mutableListOf<AuthRecord>()
                val subject = EmailAndPasswordAuth(
                    capabilities = setOf(AuthProviderModel.Capability.SignUp),
                    frontendUrls = EmailAndPasswordAuth.FrontendUrls(baseUrl = "https://a.b.c/auth"),
                    log = NullLog,
                    services = lazy {
                        TestServices(
                            onCreateAuthRecord = { create ->
                                val record = create()
                                created.add(record)
                                Stored(_id = "record-${created.size}", value = record)
                            },
                            onGenerateToken = { "token-$it" },
                            onInstantNow = { MpInstant.parse("2026-12-10T10:00:00Z") },
                            onCapEmailVerificationTokens = { _, _, _, _ -> },
                            onTrimSignUpCancelTokens = { _, _, _, _ -> },
                        )
                    },
                )
                val realm = MinimalTestRealm(
                    onLoadUserByEmail = { null },
                    onCreateUserForSignup = { storedUser },
                    getMessaging = {
                        TestMessaging(onSendAccountActivationEmail = { _, _, _ -> throw IllegalStateException("smtp down") })
                    },
                )

                subject.signUp(realm, AuthSignUpRequest.EmailAndPassword(provider = subject.id, email = "test@example.com")) shouldBe
                        AuthProvider.SignUpResult(user = storedUser, requiresActivation = true)

                withClue("the account is pending: signing up again or a reset gets it a link") {
                    created.filterIsInstance<AuthRecord.PendingActivation>() shouldHaveSize 1
                }
                withClue("the mail is only queued (ULTRA-00391): its throw happens on the worker, and is retried there") {
                    queuedAuthMails.single().shouldBeInstanceOf<AuthMailJob.Activation>()
                }
            }

            "should sign up user successfully" {
                // Setup
                val storedUser = Stored(_id = "user-id", value = MinimalTestUser())
                val email = "test@example.com"
                val verificationToken = "the-verification-token"
                val generated = ArrayDeque(listOf(verificationToken, "the-cancel-token"))
                val now = MpInstant.parse("2026-07-27T10:00:00Z")

                val createdAuthRecords = mutableListOf<AuthRecord>()
                var activationUrl: String? = null
                var cancelUrl: String? = null

                val services = lazy {
                    // `onHashPassword` keeps its exploding default: sign-up never touches a password.
                    TestServices(
                        onCreateAuthRecord = { create ->
                            val record = create()
                            createdAuthRecords.add(record)
                            @Suppress("UNCHECKED_CAST")
                            Stored(_id = "record-${createdAuthRecords.size}", value = record)
                        },
                        onGenerateToken = { generated.removeFirst() },
                        onInstantNow = { now },
                        // The worker re-reads the marker the sign-up wrote
                        onFindPendingActivation = { _, _ ->
                            createdAuthRecords.filterIsInstance<AuthRecord.PendingActivation>().singleOrNull()
                                ?.let { Stored(_id = "record-1", value = it) }
                        },
                        // A brand-new user has no earlier tokens; the shared issue-and-send path calls
                        // this anyway, so the sign-up and re-sent links cannot drift apart.
                        onCapEmailVerificationTokens = { _, _, _, _ -> },
                        onTrimSignUpCancelTokens = { _, _, _, _ -> },
                    )
                }

                val subject = EmailAndPasswordAuth(
                    capabilities = setOf(AuthProviderModel.Capability.SignUp),
                    frontendUrls = EmailAndPasswordAuth.FrontendUrls(baseUrl = "https://a.b.c/auth"),
                    log = NullLog,
                    services = services,
                )

                val request = AuthSignUpRequest.EmailAndPassword(
                    provider = subject.id,
                    email = email
                )

                val realm = MinimalTestRealm(
                    passwordPolicy = PasswordPolicy.default,
                    onLoadUserByEmail = { null },
                    onCreateUserForSignup = { params ->
                        params.email shouldBe EmailAddress.of(email)
                        // Sign-up takes no name: the default from the address, until the activation page sets one.
                        params.displayName shouldBe "test"
                        storedUser
                    },
                    onLoadUserById = { storedUser },
                    // The worker's expiry check reads the realm's clock
                    getDeps = { NullStorageTestDeps(kronos = Kronos.fixed(now)) },
                    getMessaging = {
                        TestMessaging(
                            onSendAccountActivationEmail = { user, url, cancel ->
                                user shouldBe storedUser
                                activationUrl = url
                                cancelUrl = cancel
                                EmailResult.ofMessageId("message-id")
                            }
                        )
                    },
                )

                // Execute: the request queues the mail, the worker sends it (ULTRA-00391)
                val result = subject.signUp(realm, request)

                withClue("the request writes the marker and queues the mail; no token yet") {
                    createdAuthRecords.map { it::class } shouldBe listOf(AuthRecord.PendingActivation::class)
                    queuedAuthMails shouldBe listOf(
                        AuthMailJob.Activation(realm = realm.id.value, user = storedUser._id, marker = "record-1", resends = 0)
                    )
                    activationUrl shouldBe null
                }

                subject.work(realm) shouldBe listOf(EmailResult.ofMessageId("message-id"))

                // Verify
                result.user shouldBe storedUser
                result.requiresActivation shouldBe true

                withClue("email first: a pending account holds NO credential") {
                    createdAuthRecords.filterIsInstance<AuthRecord.Password>() shouldBe emptyList()
                }

                // The marker is what actually blocks sign-in, so its absence would make the whole
                // activation flow decorative — assert it exists, and that it is non-expiring. A marker
                // with an expiry would silently activate the account when it lapsed.
                val marker = createdAuthRecords.filterIsInstance<AuthRecord.PendingActivation>().single()
                marker.ownerId shouldBe UserId(storedUser._id)
                marker.realm shouldBe realm.id
                marker.expiresAt shouldBe null
                // The account's lifetime counts from here, and the activation link's with it.
                marker.createdAt shouldBe now

                val verification = createdAuthRecords.filterIsInstance<AuthRecord.EmailVerificationToken>().single()
                verification.ownerId shouldBe UserId(storedUser._id)
                verification.realm shouldBe realm.id
                withClue("stored as its hash, never in clear text") {
                    verification.tokenHash shouldBe TokenHash.of(verificationToken)
                    verification.token shouldBe null
                }
                verification.expiresAt shouldBe now
                    .plus(realm.tokenConfig.emailVerificationTokenLifetime).toEpochSeconds()

                // The mailed link must carry the token the server will accept, into the route the
                // frontend actually serves.
                activationUrl shouldBe "https://a.b.c/auth/${subject.id}/activate/$verificationToken"
                // ... and the way out for someone who did not sign up: its OWN token, living as long as the
                // ACCOUNT (7 days), not the 24 h activation link.
                val cancel = createdAuthRecords.filterIsInstance<AuthRecord.SignUpCancelToken>().single()
                cancel.ownerId shouldBe UserId(storedUser._id)
                cancel.expiresAt shouldBe now.plus(realm.tokenConfig.pendingAccountLifetime).toEpochSeconds()
                cancel.tokenHash shouldBe TokenHash.of("the-cancel-token")
                cancelUrl shouldBe "https://a.b.c/auth/${subject.id}/cancel-signup/the-cancel-token"
            }
        }

        "signUp writes the marker FIRST" - {
            "a failing link insert leaves a PENDING account, never an active one" {
                val created = mutableListOf<AuthRecord>()
                val services = lazy {
                    TestServices(
                        onInstantNow = { MpInstant.parse("2026-10-20T10:00:00Z") },
                        onCreateAuthRecord = { create ->
                            val record = create()
                            check(record !is AuthRecord.EmailVerificationToken) { "the store fails on the link insert" }
                            created += record
                            Stored(_id = "record-${created.size}", value = record)
                        },
                        onGenerateToken = { "token" },
                        onFindPendingActivation = { _, _ ->
                            created.filterIsInstance<AuthRecord.PendingActivation>().singleOrNull()
                                ?.let { Stored(_id = "record-1", value = it) }
                        },
                    )
                }
                val subject = EmailAndPasswordAuth(
                    capabilities = setOf(AuthProviderModel.Capability.SignUp),
                    frontendUrls = EmailAndPasswordAuth.FrontendUrls(baseUrl = "https://a.b.c/auth"),
                    log = NullLog,
                    services = services,
                )
                val user = Stored(_id = "user-id", value = MinimalTestUser())
                val realm = MinimalTestRealm(
                    getDeps = { NullStorageTestDeps(kronos = Kronos.fixed(MpInstant.parse("2026-10-20T10:00:00Z"))) },
                    onLoadUserByEmail = { null },
                    onCreateUserForSignup = { user },
                    onLoadUserById = { user },
                )

                subject.signUp(realm, AuthSignUpRequest.EmailAndPassword(provider = subject.id, email = "new@example.com"))

                // The link is inserted by the worker (ULTRA-00391); its failure is retried there
                shouldThrow<IllegalStateException> { subject.work(realm) }

                created.single().shouldBeInstanceOf<AuthRecord.PendingActivation>()
            }
        }

        "activateAccount" - {

            val ownerId = UserId("user-id")
            val storedUser = Stored(_id = ownerId.value, value = MinimalTestUser())

            fun subjectWith(services: Lazy<EmailAndPasswordAuth.Services>) = EmailAndPasswordAuth(
                capabilities = setOf(AuthProviderModel.Capability.SignUp),
                frontendUrls = EmailAndPasswordAuth.FrontendUrls(baseUrl = "https://a.b.c/auth"),
                log = NullLog,
                services = services,
            )

            fun linkRecord(realm: RealmId, token: String) = Stored(
                _id = "verification-record",
                value = AuthRecord.EmailVerificationToken(
                    realm = realm, ownerId = ownerId, tokenHash = TokenHash.of(token), expiresAt = Long.MAX_VALUE,
                ),
            )

            fun pendingMarker(realm: RealmId) = Stored(
                _id = "pending-activation",
                value = AuthRecord.PendingActivation(
                    realm = realm, ownerId = ownerId, createdAt = Kronos.systemUtc.instantNow(),
                ),
            )

            "should answer null for an unknown token, without touching anything" {
                val services = lazy {
                    TestServices(
                        onFindEmailVerificationToken = { _, _ -> null },
                        // Everything else keeps its exploding default: an unknown token must not consume,
                        // write or activate ANYTHING.
                    )
                }

                subjectWith(services).activateAccount(
                    MinimalTestRealm(),
                    AuthActivateAccountRequest(
                        provider = EmailAndPasswordAuth.ID, token = "no-such-token", password = "New-1234!",
                        displayName = "Test User",
                    ),
                ) shouldBe null
            }

            "a WEAK password or a bad NAME is refused by the realm before the token is even looked up — the link stays usable" {
                // Every service keeps its exploding default: the provider is never asked.
                val subject = subjectWith(lazy { TestServices() })
                val realm = MinimalTestRealm(passwordPolicy = PasswordPolicy.default, getProviders = { listOf(subject) })

                fun request(password: String, displayName: String) = AuthActivateAccountRequest(
                    provider = subject.id, token = "t", password = password, displayName = displayName,
                )

                realm.activate(request(password = "weak", displayName = "Ada")) shouldBe
                    AuthActivateAccountResponse(success = false, failure = AuthActivateAccountResponse.Failure.WeakPassword)

                for (name in listOf("", "   ", "x".repeat(AuthDisplayName.MAX_LENGTH + 1), "Ada${Char(0x0A)}Lovelace", "Ada${Char(0x202E)}")) {
                    withClue("name '$name'") {
                        realm.activate(request(password = "New-1234!", displayName = name)) shouldBe AuthActivateAccountResponse(
                            success = false, failure = AuthActivateAccountResponse.Failure.InvalidDisplayName,
                        )
                    }
                }
            }

            "the PROVIDER refuses a weak password itself, before the token, for a realm that calls it directly" {
                // Every service keeps its exploding default: the token is never looked up.
                subjectWith(lazy { TestServices() }).activateAccount(
                    MinimalTestRealm(passwordPolicy = PasswordPolicy.default),
                    AuthActivateAccountRequest(
                        provider = EmailAndPasswordAuth.ID, token = "t", password = "weak", displayName = "Ada",
                    ),
                ) shouldBe null
            }

            "consumes the link FIRST, then sets the chosen password, then drops the marker" {
                val token = "the-verification-token"
                val events = mutableListOf<String>()
                var markerLookedUpFor: Pair<RealmId, UserId>? = null
                val created = mutableListOf<AuthRecord>()
                val seeded = mutableListOf<AuthRecord.SignUpAttemptNotice>()
                var handedOut: AuthRecord.PendingActivation? = null

                val services = lazy {
                    TestServices(
                        onFindEmailVerificationToken = { realm, requested ->
                            requested shouldBe token
                            linkRecord(realm, token)
                        },
                        onFindPendingActivation = { realm, owner ->
                            markerLookedUpFor = realm to owner
                            pendingMarker(realm).also { handedOut = it.value }
                        },
                        onRemoveAuthRecord = { events += "remove:$it"; true },
                        onRemovePasswordRecords = { _, owner, ids -> events += "remove-passwords:${owner.value}-among:$ids" },
                        onHashPassword = { "hash($it)" },
                        onCreateAuthRecord = { create ->
                            val record = create()
                            created += record
                            events += "create:${record::class.simpleName}"
                            Stored(_id = "new-password", value = record)
                        },
                        onRemovePendingActivationIfUnclaimed = { events += "activate:$it"; true },
                        onRemoveEmailVerificationTokens = { _, _, _ -> events += "remove-links" },
                        onRemoveSignUpCancelTokens = { _, owner -> events += "remove-cancel-links:${owner.value}" },
                        onInsertSignUpAttemptNotice = { seeded += it; events += "seed-notice"; true },
                    )
                }

                val realm = MinimalTestRealm(onLoadUserById = { storedUser })

                subjectWith(services).activateAccount(
                    realm,
                    AuthActivateAccountRequest(
                        provider = EmailAndPasswordAuth.ID, token = token, password = "New-1234!",
                        displayName = "Test User",
                    ),
                ) shouldBe storedUser

                // The link by its delete count FIRST (single use), the chosen password before the marker (a failure
                // in between leaves a pending account), any OTHER password only once the marker is won (an account
                // signed up before email first holds its sign-up password; removed earlier, a concurrent reset that
                // wins would lose its own), and the dead links last.
                events shouldBe listOf(
                    "remove:verification-record",
                    "create:Password",
                    "activate:pending-activation",
                    "remove-passwords:${ownerId.value}-among:earlier-password",
                    "remove-links",
                    "remove-cancel-links:${ownerId.value}",
                    "seed-notice",
                )

                withClue("the owner notices continue the pending account's re-send schedule (round 3, item 8)") {
                    seeded shouldBe listOf(AuthRecord.SignUpAttemptNotice.continuing(handedOut.shouldNotBeNull()))
                }

                val password = created.filterIsInstance<AuthRecord.Password>().single()
                password.ownerId shouldBe ownerId
                password.realm shouldBe realm.id
                password.token shouldBe "hash(New-1234!)"

                // ... and the marker is the token's OWNER's, not whoever is calling.
                markerLookedUpFor shouldBe (realm.id to ownerId)
            }

            "a session end failing after the activation's step is best effort: it still succeeds and cleans up" {
                val events = mutableListOf<String>()
                val failing = object : SessionStore by SessionStore.Null {
                    override val isEnabled = true
                    override suspend fun revokeBelow(realm: RealmId, ownerId: UserId, generation: Long, except: String?) =
                        error("sessions down")
                }
                val services = lazy {
                    TestServices(
                        onFindEmailVerificationToken = { realm, token -> linkRecord(realm, token) },
                        onFindPendingActivation = { realm, _ -> pendingMarker(realm) },
                        onRemoveAuthRecord = { true },
                        onRemovePasswordRecords = { _, _, ids -> events += "remove-passwords:$ids" },
                        onHashPassword = { "hash" },
                        onCreateAuthRecord = { create -> Stored(_id = "new-password", value = create()) },
                        onRemovePendingActivationIfUnclaimed = { true },
                        onRemoveEmailVerificationTokens = { _, _, _ -> events += "remove-links" },
                        onRemoveSignUpCancelTokens = { _, _ -> events += "remove-cancel-links" },
                        onInsertSignUpAttemptNotice = { true },
                    )
                }
                val realm = MinimalTestRealm(
                    onLoadUserById = { storedUser },
                    getDeps = { object : AuthSystem.Deps by NullStorageTestDeps() { override val sessions = failing } },
                )

                subjectWith(services).activateAccount(
                    realm,
                    AuthActivateAccountRequest(
                        provider = EmailAndPasswordAuth.ID, token = "t", password = "New-1234!", displayName = "Ada",
                    ),
                ) shouldBe storedUser

                events shouldBe listOf("remove-passwords:earlier-password", "remove-links", "remove-cancel-links")
            }

            "a leftover link of an ACTIVE account sets NO password and answers null" {
                // Since the link chooses the password, a leftover one would be a password reset nobody asked for.
                // `onCreateAuthRecord` and `onRemovePasswordRecords` keep their exploding defaults.
                val removed = mutableListOf<String>()

                val services = lazy {
                    TestServices(
                        onFindEmailVerificationToken = { realm, token -> linkRecord(realm, token) },
                        onFindPendingActivation = { _, _ -> null },
                        onRemoveAuthRecord = { removed += it; true },
                    )
                }

                subjectWith(services).activateAccount(
                    MinimalTestRealm(onLoadUserById = { storedUser }),
                    AuthActivateAccountRequest(
                        provider = EmailAndPasswordAuth.ID, token = "t", password = "New-1234!",
                        displayName = "Test User",
                    ),
                ) shouldBe null

                withClue("the leftover link is used up") {
                    removed shouldBe listOf("verification-record")
                }
            }

            "a link another submit consumed first goes no further" {
                // `onFindPendingActivation` and every write keep their exploding defaults.
                val services = lazy {
                    TestServices(
                        onFindEmailVerificationToken = { realm, token -> linkRecord(realm, token) },
                        onRemoveAuthRecord = { false },
                    )
                }

                subjectWith(services).activateAccount(
                    MinimalTestRealm(),
                    AuthActivateAccountRequest(
                        provider = EmailAndPasswordAuth.ID, token = "t", password = "New-1234!",
                        displayName = "Test User",
                    ),
                ) shouldBe null
            }

            "a retire, SSO or reset that won the marker meanwhile: exactly the password written here is taken back" {
                // `onRemovePasswordRecords` keeps its exploding default: a lost activation must not touch the winner's
                // password — a reset that won holds one.
                val removed = mutableListOf<String>()

                val services = lazy {
                    TestServices(
                        onFindEmailVerificationToken = { realm, token -> linkRecord(realm, token) },
                        onFindPendingActivation = { realm, _ -> pendingMarker(realm) },
                        onRemoveAuthRecord = { removed += it; true },
                        onHashPassword = { "hash" },
                        onCreateAuthRecord = { create -> Stored(_id = "new-password", value = create()) },
                        onRemovePendingActivationIfUnclaimed = { false },
                    )
                }

                subjectWith(services).activateAccount(
                    MinimalTestRealm(onLoadUserById = { storedUser }),
                    AuthActivateAccountRequest(
                        provider = EmailAndPasswordAuth.ID, token = "t", password = "New-1234!",
                        displayName = "Test User",
                    ),
                ) shouldBe null

                removed shouldBe listOf("verification-record", "new-password")
            }
        }

        "signUp again with a PENDING address" - {

            // Expressed against the config rather than magic numbers, so the tests still mean something
            // if the defaults change.
            val now = MpInstant.parse("2026-07-27T12:00:00Z")
            val config = MinimalTestRealm().tokenConfig
            val firstDelay = config.activationResendDelays[0]
            val thirdDelay = config.activationResendDelays[2]
            val storedUser = Stored(_id = "user-id", value = MinimalTestUser())
            val owner = UserId(storedUser._id)

            fun pendingMarker(
                realm: RealmId,
                createdAt: MpInstant,
                resends: Int = 0,
                lastSentAt: MpInstant? = null,
                claimedBy: String? = null,
            ) = Stored(
                _id = "pending-activation",
                value = AuthRecord.PendingActivation(
                    realm = realm, ownerId = owner, createdAt = createdAt, resends = resends, lastSentAt = lastSentAt,
                    claimedBy = claimedBy,
                ),
            )

            fun subjectWith(services: Lazy<EmailAndPasswordAuth.Services>) = EmailAndPasswordAuth(
                frontendUrls = EmailAndPasswordAuth.FrontendUrls(baseUrl = "https://a.b.c/auth"),
                log = NullLog,
                services = services,
            )

            // The existing pending account. `onCreateUserForSignup` keeps its exploding default: signing up again
            // never creates a second account. `getMessaging` explodes too unless a test supplies it.
            fun realmWith(
                tokenConfig: RealmTokenConfig = RealmTokenConfig(),
                getMessaging: (() -> TestMessaging)? = null,
            ) = MinimalTestRealm(
                getDeps = { NullStorageTestDeps(kronos = Kronos.fixed(now)) },
                onLoadUserByEmail = { storedUser },
                // The worker re-reads the account (ULTRA-00391)
                onLoadUserById = { storedUser },
                getMessaging = getMessaging ?: { TestMessaging() },
                tokenConfig = tokenConfig,
            )

            suspend fun EmailAndPasswordAuth.signUpAgain(realm: MinimalTestRealm) =
                signUp(realm, AuthSignUpRequest.EmailAndPassword(provider = id, email = "user@example.com"))

            "inside the first delay: answered exactly like a fresh sign-up, and NOTHING is sent or reserved" {
                // `onReplacePendingActivation` keeps its exploding default, and so does every mail.
                val services = lazy {
                    TestServices(
                        onInstantNow = { now },
                        onFindPendingActivation = { realm, _ ->
                            pendingMarker(realm, createdAt = now.minus(firstDelay).plus(1.seconds))
                        },
                    )
                }

                val result = subjectWith(services).signUpAgain(realmWith())

                result.user shouldBe storedUser
                result.requiresActivation shouldBe true
                queuedAuthMails.shouldBeEmpty()
            }

            "the delay GROWS: after two re-sends the next one waits the third delay" {
                // One second short of the THIRD delay. With a flat cooldown (the first delay) this would
                // send, so this is the test that fails if the schedule stops growing.
                val services = lazy {
                    TestServices(
                        onInstantNow = { now },
                        onFindPendingActivation = { realm, _ ->
                            pendingMarker(
                                realm, createdAt = now.minus(1.days), resends = 2,
                                lastSentAt = now.minus(thirdDelay).plus(1.seconds),
                            )
                        },
                    )
                }

                subjectWith(services).signUpAgain(realmWith()).requiresActivation shouldBe true
                queuedAuthMails.shouldBeEmpty()
            }

            "a CLAIMED account, or an EXPIRED one the retire did not free: same answer, nothing sent" {
                for (marker in listOf(
                    { realm: RealmId ->
                        pendingMarker(
                            realm, createdAt = now.minus(1.days), claimedBy = AuthRecord.PendingActivation.CLAIMED_BY_SSO,
                        )
                    },
                    { realm: RealmId -> pendingMarker(realm, createdAt = now.minus(config.pendingAccountLifetime)) },
                )) {
                    val services = lazy {
                        TestServices(onInstantNow = { now }, onFindPendingActivation = { realm, _ -> marker(realm) })
                    }

                    subjectWith(services).signUpAgain(realmWith()).requiresActivation shouldBe true
                    queuedAuthMails.shouldBeEmpty()
                }
            }

            "an activation that removed the marker meanwhile wins: nothing is re-inserted, nothing is sent" {
                // A save here would re-insert the marker and make the now-ACTIVE account pending again — and
                // the day-7 sweep would then retire it.
                val services = lazy {
                    TestServices(
                        onInstantNow = { now },
                        onFindPendingActivation = { realm, _ -> pendingMarker(realm, createdAt = now.minus(1.days)) },
                        onReplacePendingActivation = { _, _ -> null }, // the marker is gone
                    )
                }

                subjectWith(services).signUpAgain(realmWith()).requiresActivation shouldBe true
                queuedAuthMails.shouldBeEmpty()
            }

            "once due: reserves the slot BEFORE mailing, rotates the link, and mails a NEW one" {
                val newToken = "the-new-token"
                val generated = ArrayDeque(listOf(newToken, "the-new-cancel-token"))

                val events = mutableListOf<String>()
                var rotation: List<Any>? = null
                var trimmed: List<Any>? = null
                var saved: AuthRecord.PendingActivation? = null
                var activationUrl: String? = null
                var cancelUrl: String? = null
                val createdAuthRecords = mutableListOf<AuthRecord>()

                val services = lazy {
                    TestServices(
                        onInstantNow = { now },
                        onGenerateToken = { generated.removeFirst() },
                        // The worker re-reads the reserved marker
                        onFindPendingActivation = { realm, _ ->
                            saved?.let { Stored(_id = "pending-activation", value = it) }
                                ?: pendingMarker(realm, createdAt = now.minus(firstDelay))
                        },
                        onReplacePendingActivation = { _, marker ->
                            events += "reserve"
                            saved = marker.value()
                            marker
                        },
                        // `onRemoveEmailVerificationTokens` keeps its exploding default: the older links are capped,
                        // not removed.
                        onCapEmailVerificationTokens = { realm, o, exceptId, notAfter ->
                            rotation = listOf(realm, o, exceptId, notAfter)
                        },
                        // Stored hashed, the cancel token cannot be mailed again: every mail mints its own.
                        onTrimSignUpCancelTokens = { realm, o, exceptId, keep -> trimmed = listOf(realm, o, exceptId, keep) },
                        onCreateAuthRecord = { create ->
                            val record = create()
                            createdAuthRecords.add(record)
                            @Suppress("UNCHECKED_CAST")
                            Stored(_id = "record-${createdAuthRecords.size}", value = record)
                        },
                    )
                }

                val realm = realmWith {
                    TestMessaging(
                        onSendAccountActivationEmail = { user, url, cancel ->
                            events += "mail"
                            user shouldBe storedUser
                            activationUrl = url
                            cancelUrl = cancel
                            EmailResult.ofMessageId("message-id")
                        }
                    )
                }

                val result = subjectWith(services).signUpAgain(realm)

                result.user shouldBe storedUser
                result.requiresActivation shouldBe true

                events shouldBe listOf("reserve")
                queuedAuthMails shouldBe listOf(
                    AuthMailJob.Activation(realm = realm.id.value, user = storedUser._id, marker = "pending-activation", resends = 1)
                )
                subjectWith(services).work(realm)

                // The slot is taken before the mail goes out, so a failing or slow mail cannot be
                // retried at full speed.
                events shouldBe listOf("reserve", "mail")
                saved?.resends shouldBe 1
                saved?.lastSentAt shouldBe now

                val issued = createdAuthRecords.filterIsInstance<AuthRecord.EmailVerificationToken>().single()
                withClue("the link is stored as its hash, never in clear text") {
                    issued.tokenHash shouldBe TokenHash.of(newToken)
                    issued.token shouldBe null
                }
                issued.ownerId shouldBe owner

                // Rotation must EXCLUDE the row just created. Rotating first (or without the exception)
                // lets two interleaved re-sends kill the token the other has already mailed, so a user
                // receives a link that was dead before it arrived. The older links live on for the overlap.
                rotation shouldBe listOf(realm.id, owner, "record-1", now.plus(config.activationLinkOverlap))

                // The re-sent links must be built exactly like the sign-up ones.
                activationUrl shouldBe "https://a.b.c/auth/${EmailAndPasswordAuth.ID}/activate/$newToken"
                cancelUrl shouldBe "https://a.b.c/auth/${EmailAndPasswordAuth.ID}/cancel-signup/the-new-cancel-token"
                withClue("a cancel token of its own, stored as its hash only; the older ones trimmed to the cap") {
                    val cancel = createdAuthRecords.filterIsInstance<AuthRecord.SignUpCancelToken>().single()
                    cancel.tokenHash shouldBe TokenHash.of("the-new-cancel-token")
                    cancel.token shouldBe null
                    trimmed shouldBe listOf(realm.id, owner, "record-2", config.maxSignUpCancelTokens)
                }
                withClue("no password is ever stored") {
                    createdAuthRecords.filterIsInstance<AuthRecord.Password>() shouldBe emptyList()
                }
            }

            "with NO overlap, the older links are removed at once" {
                var removed: Triple<RealmId, UserId, String?>? = null
                var reserved: Stored<AuthRecord.PendingActivation>? = null

                val services = lazy {
                    TestServices(
                        onInstantNow = { now },
                        onGenerateToken = { "token" },
                        onFindPendingActivation = { realm, _ ->
                            reserved ?: pendingMarker(realm, createdAt = now.minus(firstDelay))
                        },
                        onReplacePendingActivation = { _, next -> next.also { reserved = it } },
                        // `onCapEmailVerificationTokens` keeps its exploding default.
                        onRemoveEmailVerificationTokens = { realm, o, exceptId -> removed = Triple(realm, o, exceptId) },
                        onTrimSignUpCancelTokens = { _, _, _, _ -> },
                        onCreateAuthRecord = { create -> Stored(_id = "record", value = create()) },
                    )
                }

                val realm = realmWith(tokenConfig = RealmTokenConfig(activationLinkOverlap = Duration.ZERO)) {
                    TestMessaging(onSendAccountActivationEmail = { _, _, _ -> EmailResult.ofMessageId("id") })
                }

                subjectWith(services).signUpAgain(realm).requiresActivation shouldBe true
                subjectWith(services).work(realm)

                removed shouldBe Triple(realm.id, owner, "record")
            }

            "the new link never outlives the pending account" {
                // Six and a half days in: a full 24h link would still activate after the account has
                // expired, whether or not the sweep has retired it yet.
                val signedUpAt = now.minus(config.pendingAccountLifetime).plus(12.hours)
                val createdAuthRecords = mutableListOf<AuthRecord>()
                var reserved: Stored<AuthRecord.PendingActivation>? = null

                val services = lazy {
                    TestServices(
                        onInstantNow = { now },
                        onGenerateToken = { "token" },
                        onFindPendingActivation = { realm, _ -> reserved ?: pendingMarker(realm, createdAt = signedUpAt) },
                        onReplacePendingActivation = { _, next -> next.also { reserved = it } },
                        onCapEmailVerificationTokens = { _, _, _, _ -> },
                        onTrimSignUpCancelTokens = { _, _, _, _ -> },
                        onCreateAuthRecord = { create ->
                            val record = create()
                            createdAuthRecords.add(record)
                            Stored(_id = "record", value = record)
                        },
                    )
                }

                val realm = realmWith {
                    TestMessaging(onSendAccountActivationEmail = { _, _, _ -> EmailResult.ofMessageId("id") })
                }
                subjectWith(services).signUpAgain(realm).requiresActivation shouldBe true
                subjectWith(services).work(realm)

                createdAuthRecords.filterIsInstance<AuthRecord.EmailVerificationToken>().single()
                    .expiresAt shouldBe signedUpAt.plus(config.pendingAccountLifetime).toEpochSeconds()
            }
        }

        "cancelSignUp" - {

            fun subjectWith(services: Lazy<EmailAndPasswordAuth.Services>) = EmailAndPasswordAuth(
                frontendUrls = EmailAndPasswordAuth.FrontendUrls(baseUrl = "https://a.b.c/auth"),
                log = NullLog,
                services = services,
            )

            "should answer success=false for an unknown token, without touching anything" {
                val services = lazy {
                    TestServices(
                        onFindSignUpCancelToken = { _, _ -> null },
                        onFindEmailVerificationToken = { _, _ -> null },
                    )
                }

                subjectWith(services).cancelSignUp(
                    MinimalTestRealm(),
                    AuthCancelSignUpRequest(provider = EmailAndPasswordAuth.ID, token = "nope"),
                ).success shouldBe false
            }

            "the token is NOT consumed up front: the retire decides, and a refused retire leaves it usable" {
                // `onRemoveAuthRecord` keeps its exploding default; the realm's (empty) store has no marker, so
                // its retire refuses.
                val services = lazy {
                    TestServices(
                        onFindSignUpCancelToken = { realm, token ->
                            Stored(
                                _id = "cancel-record",
                                value = AuthRecord.SignUpCancelToken(
                                    realm = realm, ownerId = UserId("user-id"), expiresAt = Long.MAX_VALUE, tokenHash = TokenHash.of(token),
                                ),
                            )
                        },
                    )
                }

                subjectWith(services).cancelSignUp(
                    MinimalTestRealm(),
                    AuthCancelSignUpRequest(provider = EmailAndPasswordAuth.ID, token = "t"),
                ).success shouldBe false
            }
        }

        "recoverAccountSetPasswordWithToken" - {

            "should ALSO activate the account — the reset link proves the same mailbox" {
                // The way back for a pending owner who does not know the sign-up password (e.g. one an
                // attacker chose when pre-registering the address): the new password supersedes it.

                val storedUser = Stored(_id = "user-id", value = MinimalTestUser())
                val ownerId = UserId(storedUser._id)

                var activatedOwner: Pair<RealmId, UserId>? = null
                val removedIds = mutableListOf<String>()

                val services = lazy {
                    TestServices(
                        onHashPassword = { "hashed-password" },
                        onFindPasswordRecoveryToken = { realm, token ->
                            Stored(
                                _id = "recovery-record",
                                value = AuthRecord.PasswordRecoveryToken(
                                    realm = realm,
                                    ownerId = ownerId,
                                    tokenHash = TokenHash.of(token),
                                    expiresAt = Long.MAX_VALUE,
                                )
                            )
                        },
                        onCreateAuthRecord = { create ->
                            @Suppress("UNCHECKED_CAST")
                            Stored(_id = "new-password-record", value = create())
                        },
                        onFindPendingActivation = { realm, owner ->
                            activatedOwner = realm to owner
                            Stored(
                                _id = "pending-activation",
                                value = AuthRecord.PendingActivation(
                                    realm = realm, ownerId = owner, createdAt = Kronos.systemUtc.instantNow(),
                                ),
                            )
                        },
                        onRemovePendingActivationIfUnclaimed = { removedIds += it; true },
                        onRemoveAuthRecord = { removedIds += it; true },
                        onRemovePasswordRecords = { _, owner, ids -> removedIds += "passwords-of:${owner.value}-among:$ids" },
                        onRemoveEmailVerificationTokens = { _, owner, _ -> removedIds += "links-of:${owner.value}" },
                        onRemoveSignUpCancelTokens = { _, owner -> removedIds += "cancel-links-of:${owner.value}" },
                        onInsertSignUpAttemptNotice = { removedIds += "seed-notice-of:${it.ownerId.value}"; true },
                    )
                }

                val subject = EmailAndPasswordAuth(
                    capabilities = setOf(AuthProviderModel.Capability.SignIn),
                    frontendUrls = EmailAndPasswordAuth.FrontendUrls(baseUrl = "https://a.b.c/auth"),
                    log = NullLog,
                    services = services,
                )

                val realm = MinimalTestRealm(
                    onLoadUserById = { storedUser },
                    getMessaging = {
                        TestMessaging(
                            onSendPasswordChangedEmail = { EmailResult.ofMessageId("message-id") }
                        )
                    },
                )

                val result = subject.recoverAccountSetPasswordWithToken(
                    realm,
                    AuthRecoverAccountRequest.SetPasswordWithToken(
                        provider = subject.id,
                        token = "the-recovery-token",
                        password = "A-valid-password-123!",
                    ),
                )

                result.success shouldBe true

                activatedOwner shouldBe (realm.id to ownerId)
                // ... and, having activated, the account's other passwords go: one signed up before email first may
                // be a pre-registering attacker's.
                removedIds shouldBe listOf(
                    "recovery-record", "pending-activation", "passwords-of:${ownerId.value}-among:earlier-password",
                    // ... and the sign-up's links, as after an activation (ULTRA-00291).
                    "links-of:${ownerId.value}", "cancel-links-of:${ownerId.value}",
                    // ... and the owner notices continue the pending account's schedule (round 3, item 8)
                    "seed-notice-of:${ownerId.value}",
                )
                // ... and the owner is told, off the request path (ULTRA-00391)
                queuedAuthMails shouldBe listOf(AuthMailJob.PasswordChanged(realm = realm.id.value, user = ownerId.value))
            }

            "on an ACTIVE (non-retired) account — no marker — sets the password" {
                // The most common reset in production; the retired-owner guard must not catch it.
                val storedUser = Stored(_id = "user-id", value = MinimalTestUser())
                val created = mutableListOf<AuthRecord>()

                val services = lazy {
                    TestServices(
                        onHashPassword = { "hashed-password" },
                        onFindPasswordRecoveryToken = { realm, token ->
                            Stored(
                                _id = "recovery-record",
                                value = AuthRecord.PasswordRecoveryToken(
                                    realm = realm, ownerId = UserId(storedUser._id), tokenHash = TokenHash.of(token), expiresAt = Long.MAX_VALUE,
                                ),
                            )
                        },
                        onRemoveAuthRecord = { true },
                        onFindPendingActivation = { _, _ -> null },
                        // `removePendingActivationIfUnclaimed` keeps its exploding default: there is no marker.
                        onCreateAuthRecord = { create -> create().let { created += it; Stored(_id = "new-password-record", value = it) } },
                    )
                }

                val subject = EmailAndPasswordAuth(
                    capabilities = setOf(AuthProviderModel.Capability.SignIn),
                    frontendUrls = EmailAndPasswordAuth.FrontendUrls(baseUrl = "https://a.b.c/auth"),
                    log = NullLog,
                    services = services,
                )

                subject.recoverAccountSetPasswordWithToken(
                    MinimalTestRealm(
                        onLoadUserById = { storedUser },
                        getMessaging = { TestMessaging(onSendPasswordChangedEmail = { EmailResult.ofMessageId("message-id") }) },
                    ),
                    AuthRecoverAccountRequest.SetPasswordWithToken(
                        provider = subject.id, token = "the-recovery-token", password = "A-valid-password-123!",
                    ),
                ).success shouldBe true

                created.map { it::class } shouldBe listOf(AuthRecord.Password::class)
            }

            "a failing password hasher fails before the write: no session ends and nothing may be written" {
                val storedUser = Stored(_id = "user-id", value = MinimalTestUser())
                val cutOffs = mutableListOf<UserId>()
                var writes = 0
                val sessions = object : SessionStore by SessionStore.Null {
                    override val isEnabled = true
                    override suspend fun revokeBelow(realm: RealmId, ownerId: UserId, generation: Long, except: String?) {
                        cutOffs += ownerId
                    }

                    override suspend fun revokeAllForUser(realm: RealmId, ownerId: UserId, except: String?) {
                        cutOffs += ownerId
                    }
                }
                val services = lazy {
                    TestServices(
                        onHashPassword = { error("hasher down") },
                        onFindPasswordRecoveryToken = { realm, token ->
                            Stored(
                                _id = "recovery-record",
                                value = AuthRecord.PasswordRecoveryToken(
                                    realm = realm,
                                    ownerId = UserId(storedUser._id),
                                    tokenHash = TokenHash.of(token),
                                    expiresAt = Long.MAX_VALUE,
                                ),
                            )
                        },
                        onRemoveAuthRecord = { true },
                        onFindPendingActivation = { _, _ -> null },
                        onCreateAuthRecord = { create ->
                            writes++
                            Stored(_id = "new-password-record", value = create())
                        },
                    )
                }
                val subject = EmailAndPasswordAuth(
                    capabilities = setOf(AuthProviderModel.Capability.SignIn),
                    frontendUrls = EmailAndPasswordAuth.FrontendUrls(baseUrl = "https://a.b.c/auth"),
                    log = NullLog,
                    services = services,
                )

                shouldThrow<IllegalStateException> {
                    subject.recoverAccountSetPasswordWithToken(
                        MinimalTestRealm(
                            onLoadUserById = { storedUser },
                            getDeps = {
                                object : AuthSystem.Deps by NullStorageTestDeps() { override val sessions = sessions }
                            },
                        ),
                        AuthRecoverAccountRequest.SetPasswordWithToken(
                            provider = subject.id, token = "the-recovery-token", password = "A-valid-password-123!",
                        ),
                    )
                }.message shouldBe "hasher down"

                cutOffs shouldBe emptyList()
                writes shouldBe 0
            }
        }

        "recoverAccountSetPasswordWithToken on a pending account that is not plainly live" - {

            fun recoveryToken(realm: RealmId) = Stored(
                _id = "recovery-record",
                value = AuthRecord.PasswordRecoveryToken(
                    realm = realm, ownerId = UserId("user-id"), tokenHash = TokenHash.of("t"), expiresAt = Long.MAX_VALUE,
                ),
            )

            fun subjectWith(services: Lazy<EmailAndPasswordAuth.Services>) = EmailAndPasswordAuth(
                frontendUrls = EmailAndPasswordAuth.FrontendUrls(baseUrl = "https://a.b.c/auth"),
                log = NullLog,
                services = services,
            )

            val request = AuthRecoverAccountRequest.SetPasswordWithToken(provider = "email-password", token = "t", password = "Pw-123456!")

            "a WEAK password is refused before the token is even looked up — the link stays usable" {
                // Every service keeps its exploding default. A reset also activates a pending account, so it chooses
                // a first password as much as the activation page does (red-team ULTRA-00127 §7: only the frontend
                // checked).
                shouldThrow<AuthError> {
                    subjectWith(lazy { TestServices() }).recoverAccountSetPasswordWithToken(
                        MinimalTestRealm(),
                        request.copy(password = "weak"),
                    )
                }.message shouldBe "Weak password"
            }

            "a token another completion consumed first does nothing" {
                // `createAuthRecord` keeps its exploding default.
                val services = lazy {
                    TestServices(
                        onFindPasswordRecoveryToken = { realm, _ -> recoveryToken(realm) },
                        onRemoveAuthRecord = { false },
                    )
                }

                subjectWith(services).recoverAccountSetPasswordWithToken(MinimalTestRealm(), request).success shouldBe false
            }

            "an account a retire has CLAIMED is not this reset's to finish" {
                val services = lazy {
                    TestServices(
                        onFindPasswordRecoveryToken = { realm, _ -> recoveryToken(realm) },
                        onRemoveAuthRecord = { true },
                        onFindPendingActivation = { realm, owner ->
                            Stored(
                                _id = "pending-activation",
                                value = AuthRecord.PendingActivation(
                                    realm = realm, ownerId = owner, createdAt = Kronos.systemUtc.instantNow(),
                                    claimedBy = AuthRecord.PendingActivation.CLAIMED_BY_RETIRE,
                                ),
                            )
                        },
                    )
                }

                subjectWith(services).recoverAccountSetPasswordWithToken(MinimalTestRealm(), request).success shouldBe false
            }

            "an EXPIRED pending account is not revived by a reset link issued before it expired" {
                // `createAuthRecord` keeps its exploding default: no password may be written.
                val services = lazy {
                    TestServices(
                        onFindPasswordRecoveryToken = { realm, _ -> recoveryToken(realm) },
                        onRemoveAuthRecord = { true },
                        onFindPendingActivation = { realm, owner ->
                            Stored(
                                _id = "pending-activation",
                                value = AuthRecord.PendingActivation(
                                    realm = realm, ownerId = owner,
                                    createdAt = Kronos.systemUtc.instantNow().minus(RealmTokenConfig().pendingAccountLifetime),
                                ),
                            )
                        },
                    )
                }

                subjectWith(services).recoverAccountSetPasswordWithToken(MinimalTestRealm(), request).success shouldBe false
            }

            "a claim that fails may still have landed: the sessions end, SECURITY is logged, the error is rethrown" {
                val ends = mutableListOf<String>()
                val recording = object : SessionStore by SessionStore.Null {
                    override val isEnabled = true
                    override suspend fun revokeAllForUser(realm: RealmId, ownerId: UserId, except: String?) {
                        ends += "all"
                    }
                    override suspend fun revokeBelow(realm: RealmId, ownerId: UserId, generation: Long, except: String?) {
                        ends += "below($generation)"
                    }
                }
                val log = ErrorLog()
                val services = lazy {
                    TestServices(
                        onHashPassword = { "hash" },
                        onFindPasswordRecoveryToken = { realm, _ -> recoveryToken(realm) },
                        onCreateAuthRecord = { create -> Stored(_id = "new-password", value = create()) },
                        onFindPendingActivation = { realm, owner ->
                            Stored(
                                _id = "pending-activation",
                                value = AuthRecord.PendingActivation(
                                    realm = realm, ownerId = owner, createdAt = Kronos.systemUtc.instantNow(),
                                ),
                            )
                        },
                        onRemoveAuthRecord = { true },
                        onRemovePendingActivationIfUnclaimed = { error("claim down") },
                    )
                }
                val subject = EmailAndPasswordAuth(
                    frontendUrls = EmailAndPasswordAuth.FrontendUrls(baseUrl = "https://a.b.c/auth"),
                    log = log,
                    services = services,
                )
                val realm = MinimalTestRealm(
                    getDeps = { object : AuthSystem.Deps by NullStorageTestDeps() { override val sessions = recording } },
                )

                shouldThrow<IllegalStateException> {
                    subject.recoverAccountSetPasswordWithToken(realm, request)
                }.message shouldBe "claim down"

                ends shouldBe listOf("all")
                log.errors.single() shouldContain "SECURITY:"
            }

            "a retire that claimed the marker meanwhile takes back exactly the password this reset wrote" {
                val removed = mutableListOf<String>()

                val services = lazy {
                    TestServices(
                        onHashPassword = { "hash" },
                        onFindPasswordRecoveryToken = { realm, _ -> recoveryToken(realm) },
                        onCreateAuthRecord = { create -> Stored(_id = "new-password", value = create()) },
                        onFindPendingActivation = { realm, owner ->
                            Stored(
                                _id = "pending-activation",
                                value = AuthRecord.PendingActivation(
                                    realm = realm, ownerId = owner, createdAt = Kronos.systemUtc.instantNow(),
                                ),
                            )
                        },
                        onRemoveAuthRecord = { id -> removed += id; true },
                        // A retire claimed the marker meanwhile.
                        onRemovePendingActivationIfUnclaimed = { false },
                    )
                }

                subjectWith(services).recoverAccountSetPasswordWithToken(MinimalTestRealm(), request).success shouldBe false
                // The token, then EXACTLY the password this reset wrote — not any other.
                removed shouldBe listOf("recovery-record", "new-password")
            }
        }

        "setPassword" - {

            "should throw weakPassword when new password does not meet policy" {
                // Setup
                val services = lazy { TestServices() }
                val subject = EmailAndPasswordAuth(
                    frontendUrls = EmailAndPasswordAuth.FrontendUrls(baseUrl = "https://a.b.c"),
                    log = NullLog,
                    services = services,
                )
                val request = AuthSetPasswordRequest(
                    provider = subject.id,
                    userId = UserId("user-id"),
                    currentPassword = "old-password",
                    newPassword = "weak",
                )
                val realm = MinimalTestRealm(
                    passwordPolicy = PasswordPolicy.default
                )

                // Execute & Verify
                val error = shouldThrow<AuthError> {
                    subject.setPassword(realm, request)
                }
                error.message shouldBe "Weak password"
            }

            "a NEW password over 256 characters is a weak password; a CURRENT one is refused before any hashing" {
                // ULTRA-00296. The fakes' defaults throw: nothing may be hashed, checked or looked up.
                val subject = EmailAndPasswordAuth(
                    frontendUrls = EmailAndPasswordAuth.FrontendUrls(baseUrl = "https://a.b.c"),
                    log = NullLog,
                    services = lazy { TestServices() },
                )
                val user = Stored(_id = "user-id", value = MinimalTestUser())
                val strong = "Aa1!" + "x".repeat(253) // 257

                shouldThrow<AuthError> {
                    subject.setPassword(
                        MinimalTestRealm(passwordPolicy = PasswordPolicy.default),
                        AuthSetPasswordRequest(subject.id, UserId(user._id), currentPassword = "old", newPassword = strong),
                    )
                }.message shouldBe "Weak password"

                shouldThrow<AuthError> {
                    subject.setPassword(
                        MinimalTestRealm(passwordPolicy = PasswordPolicy.default, onLoadUserById = { user }),
                        AuthSetPasswordRequest(
                            subject.id, UserId(user._id), currentPassword = "x".repeat(257), newPassword = "A-valid-password-123!",
                        ),
                    )
                }.message shouldBe "Invalid credentials"
            }

            "should throw userNotFound when user does not exist" {
                // Setup
                val services = lazy { TestServices() }
                val subject = EmailAndPasswordAuth(
                    frontendUrls = EmailAndPasswordAuth.FrontendUrls(baseUrl = "https://a.b.c"),
                    log = NullLog,
                    services = services,
                )

                val request = AuthSetPasswordRequest(
                    provider = subject.id,
                    userId = UserId("user-id"),
                    currentPassword = "old-password",
                    newPassword = "A-valid-password-123!",
                )

                val realm = MinimalTestRealm(
                    onLoadUserById = {
                        it shouldBe UserId("user-id")
                        null // User not found
                    }
                )

                // Execute & Verify
                val error = shouldThrow<AuthError> {
                    subject.setPassword(realm, request)
                }
                error.message shouldBe "User 'user-id' not found"
            }

            "should throw invalidCredentials when current password is wrong" {
                // Setup
                val storedUser = Stored(_id = "user-id", value = MinimalTestUser())

                val services = lazy {
                    TestServices(
                        onFindLatestPasswordRecord = { realm, owner ->
                            Stored(
                                _id = "password-record",
                                value = AuthRecord.Password(
                                    realm = realm,
                                    ownerId = owner,
                                    token = "hashed-current-password",
                                )
                            )
                        },
                        onCheckPassword = { _, _ ->
                            false // wrong password
                        },
                    )
                }
                val subject = EmailAndPasswordAuth(
                    frontendUrls = EmailAndPasswordAuth.FrontendUrls(baseUrl = "https://a.b.c"),
                    log = NullLog,
                    services = services,
                )
                val request = AuthSetPasswordRequest(
                    provider = subject.id,
                    userId = UserId(storedUser._id),
                    currentPassword = "wrong-password",
                    newPassword = "Strong-password-123!",
                )
                val realm = MinimalTestRealm(
                    onLoadUserById = {
                        it shouldBe UserId(storedUser._id)
                        storedUser
                    },
                )

                // Execute & Verify
                val error = shouldThrow<AuthError> {
                    subject.setPassword(realm, request)
                }
                error.message shouldBe "Invalid credentials"
            }

            "a slow password write and a slow session end, each within the bound, are a success, not a failure" {
                val storedUser = Stored(_id = "user-id", value = MinimalTestUser())
                val cutOffs = mutableListOf<UserId>()
                val slowSessions = object : SessionStore by SessionStore.Null {
                    override val isEnabled = true
                    override suspend fun revokeBelow(realm: RealmId, ownerId: UserId, generation: Long, except: String?) {
                        delay(700)
                        cutOffs += ownerId
                    }
                }
                val subject = EmailAndPasswordAuth(
                    frontendUrls = EmailAndPasswordAuth.FrontendUrls(baseUrl = "https://a.b.c"),
                    log = NullLog,
                    services = lazy {
                        TestServices(
                            onFindLatestPasswordRecord = { realm, owner ->
                                Stored(_id = "password-record", value = AuthRecord.Password(realm, owner, token = "h"))
                            },
                            onCheckPassword = { _, _ -> true },
                            onHashPassword = { "hashed" },
                            onCreateAuthRecord = { create ->
                                delay(700)
                                Stored(_id = "new-password-record", value = create())
                            },
                        )
                    },
                )
                val realm = MinimalTestRealm(
                    onLoadUserById = { storedUser },
                    getMessaging = { TestMessaging(onSendPasswordChangedEmail = { EmailResult.ofMessageId("m") }) },
                    getDeps = { object : AuthSystem.Deps by NullStorageTestDeps() { override val sessions = slowSessions } },
                    tokenConfig = RealmTokenConfig(sessionWriteTimeout = 1.seconds),
                )

                subject.setPassword(
                    realm,
                    AuthSetPasswordRequest(subject.id, UserId(storedUser._id), "Current-password-1!", "Strong-password-123!"),
                ) shouldBe AuthSetPasswordResponse(success = true)

                cutOffs shouldBe listOf(UserId(storedUser._id))
            }

            "a won password change ends the sessions below the generation IT reached, not every session" {
                val fixture = PasswordWriteFixture(write = {}, caller = "the-callers-session-id")

                fixture.setPassword() shouldBe AuthSetPasswordResponse(success = true)

                withClue("A reset after this change, and the sessions signed in with its password, must survive") {
                    fixture.ends shouldBe listOf("restamp(1)", "below(1)")
                }
            }

            "a failed password write never re-stamps the caller's session: its step may never land" {
                val fixture = PasswordWriteFixture(
                    write = { error("database down") }, caller = "the-callers-session-id", initialGeneration = 3,
                )

                shouldThrow<IllegalStateException> { fixture.setPassword() }

                withClue("below the generation a landing step would reach, the caller spared, never re-stamped") {
                    fixture.ends shouldBe listOf("below(4)")
                    fixture.excepts shouldBe listOf("the-callers-session-id")
                }
            }

            "a failed password write whose generation read then fails ends every session but the caller's" {
                lateinit var fixture: PasswordWriteFixture
                fixture = PasswordWriteFixture(
                    write = {
                        fixture.deps.onGenerationRead = { error("read down") }
                        error("database down")
                    },
                    caller = "the-callers-session-id",
                    initialGeneration = 3,
                )

                shouldThrow<IllegalStateException> { fixture.setPassword() }.message shouldBe "database down"

                fixture.ends shouldBe listOf("all")
                fixture.excepts shouldBe listOf("the-callers-session-id")
            }

            "a failed password write whose generation read then hangs ends every session but the caller's, in time" {
                lateinit var fixture: PasswordWriteFixture
                fixture = PasswordWriteFixture(
                    write = {
                        fixture.deps.onGenerationRead = { delay(60_000) }
                        error("database down")
                    },
                    caller = "the-callers-session-id",
                    initialGeneration = 3,
                    bound = 200.milliseconds,
                )

                val started = System.currentTimeMillis()
                shouldThrow<IllegalStateException> { fixture.setPassword() }.message shouldBe "database down"

                (System.currentTimeMillis() - started < 10_000) shouldBe true
                fixture.ends shouldBe listOf("all")
            }

            "an adoption that fails writes nothing, ends no session, and is rethrown" {
                val fixture = PasswordWriteFixture(write = {}, adoption = { error("adoption down") })

                shouldThrow<IllegalStateException> { fixture.setPassword() }.message shouldBe "adoption down"

                fixture.writes shouldBe 0
                fixture.ends shouldBe emptyList()
                fixture.log.errors.single() shouldContain "adopting the auth generation failed; no password was written"
            }

            "a hung adoption cannot hold the request: it fails within the bound, nothing written, no session ended" {
                val fixture = PasswordWriteFixture(write = {}, adoption = { delay(60_000) }, bound = 200.milliseconds)

                val started = System.currentTimeMillis()
                shouldThrow<IllegalStateException> { fixture.setPassword() }.message shouldContain
                        "adopting the auth generation took longer than"

                (System.currentTimeMillis() - started < 10_000) shouldBe true
                fixture.writes shouldBe 0
                fixture.ends shouldBe emptyList()
                fixture.log.errors.single() shouldContain "no password was written"
            }

            "a hung password write cannot hold the request: it fails within the bound, and the sessions still end" {
                val fixture = PasswordWriteFixture(write = { delay(60_000) }, bound = 200.milliseconds)

                val started = System.currentTimeMillis()
                shouldThrow<IllegalStateException> { fixture.setPassword() }

                (System.currentTimeMillis() - started < 10_000) shouldBe true
                withClue("The write may still land: the sessions end anyway; no password named, so every one") {
                    fixture.ends shouldBe listOf("all")
                }
                fixture.log.errors.single() shouldContain "SECURITY:"
                fixture.log.errors.single() shouldContain "may be written, and the user's sessions were ended"
            }

            "a hung password write whose session end fails too logs that the sessions may NOT have been ended" {
                val fixture = PasswordWriteFixture(
                    write = { delay(60_000) },
                    cutOff = { error("cut-off down") },
                    bound = 200.milliseconds,
                )

                shouldThrow<IllegalStateException> { fixture.setPassword() }.message shouldContain "took longer than"

                fixture.log.errors.single() shouldContain
                        "may be written, and the user's sessions may NOT have been ended (operator action: end them)"
            }

            "a written password whose session end fails logs that the sessions may NOT have been ended and fails" {
                val fixture = PasswordWriteFixture(write = {}, cutOff = { error("cut-off down") })

                shouldThrow<IllegalStateException> { fixture.setPassword() }.message shouldBe "cut-off down"

                fixture.log.errors.single() shouldContain "SECURITY:"
                fixture.log.errors.single() shouldContain
                        "was written, and the user's sessions may NOT have been ended (operator action: end them)"
            }

            "a failing password hasher fails before the write: no session ends and nothing may be written" {
                val fixture = PasswordWriteFixture(write = {}, hash = { error("hasher down") })

                shouldThrow<IllegalStateException> { fixture.setPassword() }.message shouldBe "hasher down"

                fixture.cutOffs shouldBe emptyList()
                fixture.writes shouldBe 0
                fixture.log.errors shouldBe emptyList()
            }

            "a password write failing with any error still ends the sessions, and the error is rethrown" {
                val fixture = PasswordWriteFixture(write = { throw IllegalArgumentException("database down") })

                shouldThrow<IllegalArgumentException> { fixture.setPassword() }.message shouldBe "database down"

                withClue("The failed write may still land: the sessions end anyway") {
                    fixture.cutOffs shouldBe listOf(fixture.owner)
                }
                fixture.log.errors.single() shouldContain "may be written, and the user's sessions were ended"
            }

            "should set the password successfully when current password is correct" {
                // Setup
                val storedUser = Stored(_id = "user-id", value = MinimalTestUser())
                var passwordEmailSent = false
                val currentPassword = "Current-password-123!"
                val newPassword = "Strong-password-123!"
                val hashedPassword = "hashed-new-password"

                val services = lazy {
                    TestServices(
                        onFindLatestPasswordRecord = { realm, owner ->
                            Stored(
                                _id = "password-record",
                                value = AuthRecord.Password(
                                    realm = realm,
                                    ownerId = owner,
                                    token = "hashed-current-password",
                                )
                            )
                        },
                        onCheckPassword = { plaintext, _ ->
                            plaintext == currentPassword
                        },
                        onHashPassword = {
                            it shouldBe newPassword
                            hashedPassword
                        },
                        onCreateAuthRecord = { create ->
                            val record = create() as AuthRecord.Password
                            record.realm shouldBe RealmId("test-realm")
                            record.ownerId shouldBe UserId(storedUser._id)
                            record.token shouldBe hashedPassword

                            Stored(_id = "new-password-record", value = record)
                        },
                    )
                }
                val subject = EmailAndPasswordAuth(
                    frontendUrls = EmailAndPasswordAuth.FrontendUrls(baseUrl = "https://a.b.c"),
                    log = NullLog,
                    services = services,
                )
                val request = AuthSetPasswordRequest(
                    provider = subject.id,
                    userId = UserId(storedUser._id),
                    currentPassword = currentPassword,
                    newPassword = newPassword,
                )
                val realm = MinimalTestRealm(
                    onLoadUserById = {
                        it shouldBe UserId(storedUser._id)
                        storedUser
                    },
                    getMessaging = {
                        TestMessaging(
                            onSendPasswordChangedEmail = {
                                it shouldBe storedUser
                                passwordEmailSent = true
                                EmailResult.ofMessageId(messageId = "message-id")
                            }
                        )
                    },
                )

                // Execute
                val response = subject.setPassword(realm, request)

                // Verify: the mail is queued, and the worker sends it (ULTRA-00391)
                response shouldBe AuthSetPasswordResponse(success = true)
                queuedAuthMails shouldBe listOf(AuthMailJob.PasswordChanged(realm = realm.id.value, user = storedUser._id))
                passwordEmailSent shouldBe false
                subject.work(realm)
                passwordEmailSent shouldBe true
            }
        }
    }

    /** Records the messages logged at [LogLevel.ERROR]. */
    private class ErrorLog : Log {
        val errors = mutableListOf<String>()

        override fun log(level: LogLevel, message: String, error: Throwable?) {
            if (level == LogLevel.ERROR) errors += message
        }
    }

    /** A password change whose [hash], [write] and session [cutOff] behave as given, each step bounded by [bound]. */
    private class PasswordWriteFixture(
        write: suspend () -> Unit,
        cutOff: suspend () -> Unit = {},
        hash: () -> String = { "hashed" },
        bound: Duration = 1.seconds,
        adoption: suspend () -> Unit = {},
        /** The caller's own session id, kept by the change. */
        private val caller: String? = null,
        /** The user's generation before the change, naming a password; null: none. */
        initialGeneration: Long? = null,
    ) {
        val log = ErrorLog()
        val owner = UserId("user-id")
        val cutOffs = mutableListOf<UserId>()

        /** How the sessions were ended: "restamp(<generation>)", "below(<generation>)" or "all". */
        val ends = mutableListOf<String>()

        /** The session each revoke spared. */
        val excepts = mutableListOf<String?>()

        val deps = NullStorageTestDeps(onAdoptionRead = adoption, initialGeneration = initialGeneration)

        var writes = 0

        private val storedUser = Stored(_id = owner.value, value = MinimalTestUser())

        private val sessions = object : SessionStore by SessionStore.Null {
            override val isEnabled = true

            override suspend fun revokeBelow(realm: RealmId, ownerId: UserId, generation: Long, except: String?) {
                cutOffs += ownerId
                ends += "below($generation)"
                excepts += except
                cutOff()
            }

            override suspend fun revokeAllForUser(realm: RealmId, ownerId: UserId, except: String?) {
                cutOffs += ownerId
                ends += "all"
                excepts += except
                cutOff()
            }

            override suspend fun restamp(realm: RealmId, ownerId: UserId, sessionId: String, generation: Long): Boolean {
                ends += "restamp($generation)"
                return true
            }
        }

        private val subject = EmailAndPasswordAuth(
            frontendUrls = EmailAndPasswordAuth.FrontendUrls(baseUrl = "https://a.b.c"),
            log = log,
            services = lazy {
                TestServices(
                    onFindLatestPasswordRecord = { realm, owner ->
                        Stored(_id = "password-record", value = AuthRecord.Password(realm, owner, token = "h"))
                    },
                    onCheckPassword = { _, _ -> true },
                    onHashPassword = { hash() },
                    onCreateAuthRecord = { create ->
                        writes++
                        write()
                        Stored(_id = "new-password-record", value = create())
                    },
                )
            },
        )

        private val realm = MinimalTestRealm(
            onLoadUserById = { storedUser },
            getMessaging = { TestMessaging(onSendPasswordChangedEmail = { EmailResult.ofMessageId("m") }) },
            getDeps = {
                object : AuthSystem.Deps by this@PasswordWriteFixture.deps {
                    override val sessions = this@PasswordWriteFixture.sessions
                }
            },
            tokenConfig = RealmTokenConfig(sessionWriteTimeout = bound),
        )

        suspend fun setPassword(): AuthSetPasswordResponse =
            withContext(AuthCallContext(userAgent = null, ipAddress = null, sessionId = caller)) {
                subject.setPassword(
                    realm,
                    AuthSetPasswordRequest(subject.id, owner, "Current-password-1!", "Strong-password-123!"),
                )
            }
    }
}
