package io.peekandpoke.funktor

import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.longs.shouldBeLessThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.string.shouldStartWith
import io.kotest.matchers.types.shouldBeInstanceOf
import io.ktor.http.HttpStatusCode
import io.peekandpoke.funktor.auth.AuthSystem
import io.peekandpoke.funktor.auth.api.AuthApiFeature
import io.peekandpoke.funktor.auth.api.AuthApiFeature.RealmParam
import io.peekandpoke.funktor.auth.domain.AuthRecord
import io.peekandpoke.funktor.auth.model.AuthActivateAccountRequest
import io.peekandpoke.funktor.auth.model.AuthCancelSignUpRequest
import io.peekandpoke.funktor.auth.model.AuthCancelSignUpResponse
import io.peekandpoke.funktor.auth.model.AuthRecoverAccountRequest
import io.peekandpoke.funktor.auth.model.AuthSetPasswordRequest
import io.peekandpoke.funktor.auth.model.AuthSignInRequest
import io.peekandpoke.funktor.auth.model.AuthSignInResponse
import io.peekandpoke.funktor.auth.model.AuthSignUpRequest
import io.peekandpoke.funktor.auth.model.RealmId
import io.peekandpoke.funktor.auth.model.bearerToken
import io.peekandpoke.funktor.auth.provider.EmailAndPasswordAuth
import io.peekandpoke.funktor.cluster.backgroundjobs.BackgroundJobs
import io.peekandpoke.funktor.core.App
import io.peekandpoke.funktor.messaging.senders.CapturedEmails
import io.peekandpoke.funktor.messaging.senders.hrefs
import io.peekandpoke.funktor.messaging.storage.SentMessagesStorage
import io.peekandpoke.funktor.testing.AppSpec
import io.peekandpoke.funktor.testing.backgroundJobsContaining
import io.peekandpoke.funktor.testing.makeQueuedJobsDue
import io.peekandpoke.funktor.testing.runQueuedJobs
import io.peekandpoke.funktor.testing.runQueuedJobsStrictly
import io.peekandpoke.ultra.common.decodeUriComponent
import io.peekandpoke.ultra.datetime.Kronos
import io.peekandpoke.ultra.model.Message
import io.peekandpoke.ultra.security.user.EmailAddress
import io.peekandpoke.ultra.security.user.UserId
import io.peekandpoke.ultra.vault.value
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class AuthEnumerationKarangoE2eSpec : AuthEnumerationE2eSpec(activationHardeningKarangoApp) {
    override val users: HardeningUsers by service(HardeningKaUsersRepo::class)
}

class AuthEnumerationMonkoE2eSpec : AuthEnumerationE2eSpec(activationHardeningMonkoApp) {
    override val users: HardeningUsers by service(HardeningMoUsersRepo::class)
}

/**
 * What the auth API tells a caller about accounts and internals (ULTRA-00051), through the real API on BOTH
 * backends. An active address signs up like a fresh one (its owner gets a notice); a public refusal says one fixed
 * text per flow, never the reason, a realm or a provider name; an authenticated refusal says the code.
 */
abstract class AuthEnumerationE2eSpec(app: App.Definition<FunktorAllTestConfig>) :
    AppSpec<FunktorAllTestConfig>(app) {

    abstract val users: HardeningUsers

    private val api by service(AuthApiFeature::class)
    private val authSystem by service(AuthSystem::class)
    private val emails by service(CapturedEmails::class)
    private val sentMessages by service(SentMessagesStorage::class)
    private val records get() = authSystem.deps.storage.authRecords
    private val kronos get() = kontainer.get(Kronos::class) as Kronos.Mutable
    private val tokenConfig get() = authSystem.getRealm(ActivationHardeningRealm.REALM).tokenConfig

    private val realmParam = RealmParam(realm = ActivationHardeningRealm.REALM)
    private val provider = EmailAndPasswordAuth.ID
    private val password = "Enumeration1234!"
    private val activationLinkPrefix = "https://example.com/auth/$provider/activate/"
    private val cancelLinkPrefix = "https://example.com/auth/$provider/cancel-signup/"
    private val resetLinkPrefix = "https://example.com/auth/$provider/reset-password/"

    /** In a realm, provider or address: no answer may repeat it. */
    private val marker = "en0-marker-${System.nanoTime()}"

    private var counter = 0

    /** Links [activeAccountNow] asks for before it gives up; each further one needs its own sweep to lose. */
    private val activationTries = 5

    private fun freshEmail(tag: String) = "$tag-${System.currentTimeMillis()}-${++counter}@enumeration.test"

    /** An answer as a client sees it: status, data, messages. */
    data class Answer(val status: HttpStatusCode, val data: Any?, val messages: List<Pair<Message.Type, String>>)

    /** Signs [email] up; with [send], the worker then sends what the request queued. */
    private suspend fun signUp(email: String, realm: RealmParam = realmParam, send: Boolean = true): Answer {
        var answer: Answer? = null

        apiApp {
            anonymous {
                val body = AuthSignUpRequest.EmailAndPassword(provider = provider, email = email)

                api.authLogin.signUp(realm, body = body) {
                    val response = apiResponse<Any?>()
                    answer = Answer(status, response.data, response.messages.orEmpty().map { it.type to it.text })
                }
            }
        }

        // The request only queues its mail; the worker sends it (ULTRA-00391)
        if (send) kontainer.runQueuedJobsStrictly()

        return answer.shouldNotBeNull()
    }

    private suspend fun signIn(
        email: String,
        password: String,
        realm: RealmParam = realmParam,
        provider: String = this.provider,
    ): Pair<Answer, String?> {
        var answer: Pair<Answer, String?>? = null

        apiApp {
            anonymous {
                api.authLogin.signIn(
                    realm,
                    body = AuthSignInRequest.EmailAndPassword(provider = provider, email = email, password = password),
                ) {
                    val response = apiResponse<Any?>()
                    val token = when (status) {
                        HttpStatusCode.OK ->
                            apiResponseData<AuthSignInResponse>()
                                .shouldBeInstanceOf<AuthSignInResponse.Success>().bearerToken

                        else -> null
                    }
                    answer = Answer(status, null, response.messages.orEmpty().map { it.type to it.text }) to token
                }
            }
        }

        return answer.shouldNotBeNull()
    }

    /**
     * An active account at [email], with [password]: signed up and activated through the link, [ago] in the past.
     *
     * Activation seeds the owner notices with the pending schedule (ULTRA-00051 round 3), so an account activated
     * just now is inside its first delay. Activated more than `pendingAccountLifetime` ago, its first notice starts a
     * new cycle at once, as a fresh address mails at once.
     */
    private suspend fun activeAccount(email: String, ago: Duration = tokenConfig.pendingAccountLifetime + 1.minutes): String {
        kronos.mutate { advanceBy(-ago) }

        try {
            return activeAccountNow(email)
        } finally {
            kronos.set(Kronos.systemUtc)
        }
    }

    /**
     * Signs [email] up and activates it through its link. On a clock shifted back past the account lifetime the link's
     * token expires in the real past, and the database's TTL sweep may remove it before it is followed: that activation
     * fails, with a 200 like any other (the flake of ULTRA-00391 gate round 2). So the answer is checked, and a swept
     * link is asked for again, as a user would. [sweepFirstLink] removes the first link's token, as the sweep would.
     */
    private suspend fun activeAccountNow(email: String, sweepFirstLink: Boolean = false): String {
        emails.clear()
        signUp(email).status shouldBe HttpStatusCode.OK
        val id = users.byEmail(EmailAddress.of(email)).shouldNotBeNull()._id

        repeat(activationTries) { tried ->
            if (tried > 0) {
                // In the test output, so a run says how often the sweep took a link
                println("ULTRA-00391: the activation link of $email was swept; asking for another")
                // Past the re-send delay of the links mailed so far: signing up again mails a new one
                kronos.mutate { advanceBy(tokenConfig.activationResendDelay(tried - 1) + 1.minutes) }
                signUp(email).status shouldBe HttpStatusCode.OK
            }

            if (sweepFirstLink && tried == 0) sweepActivationTokensOf(id)

            if (activate(activationTokenTo(email))) {
                withClue("activated: no marker left") { isPending(id) shouldBe false }

                return id
            }
        }

        error("$email was not activated in $activationTries tries")
    }

    /** The token of the newest activation link mailed to [email]. */
    private fun activationTokenTo(email: String): String = emails.lastTo(email).shouldNotBeNull().hrefs().first()
        .also { it shouldStartWith activationLinkPrefix }
        .removePrefix(activationLinkPrefix)
        .decodeUriComponent()

    /** Follows an activation link; true when the account was activated. The answer is a 200 either way. */
    private suspend fun activate(token: String): Boolean {
        var success: Boolean? = null

        apiApp {
            anonymous {
                api.authLogin.activateAccount(
                    realmParam,
                    body = AuthActivateAccountRequest(
                        provider = provider, token = token, password = password, displayName = "Test User",
                    ),
                ) {
                    status shouldBe HttpStatusCode.OK
                    success = (apiResponse<Any?>().data as? Map<*, *>)?.get("success") as? Boolean
                }
            }
        }

        return success.shouldNotBeNull()
    }

    /** Removes the activation tokens of account [id], as the database's TTL sweep does once they expire. */
    private suspend fun sweepActivationTokensOf(id: String) {
        while (true) {
            val token = records.findLatestRecordBy(AuthRecord.EmailVerificationToken, ActivationHardeningRealm.REALM, UserId(id))
                ?: return

            records.removeById(token._id)
        }
    }

    /** Asks for a password reset of [email]; answers what a client sees. The mail is only queued. */
    private suspend fun recover(email: String): Answer {
        var answer: Answer? = null

        apiApp {
            anonymous {
                api.authLogin.recoverAccountInitPasswordReset(
                    realmParam,
                    body = AuthRecoverAccountRequest.InitPasswordReset(provider = provider, email = email),
                ) {
                    val response = apiResponse<Any?>()
                    answer = Answer(status, response.data, response.messages.orEmpty().map { it.type to it.text })
                }
            }
        }

        return answer.shouldNotBeNull()
    }

    /** Declines a pending sign-up through the mailed cancel [token]. */
    private suspend fun cancel(token: String): Boolean {
        var success: Boolean? = null

        apiApp {
            anonymous {
                api.authLogin.cancelSignUp(
                    realmParam,
                    body = AuthCancelSignUpRequest(provider = provider, token = token),
                ) {
                    status shouldBe HttpStatusCode.OK
                    success = apiResponseData<AuthCancelSignUpResponse>()?.success
                }
            }
        }

        return success.shouldNotBeNull()
    }

    /** The token in the newest mail to [email] with a link that starts with [prefix]. */
    private fun tokenTo(email: String, prefix: String): String =
        emails.capturedTo(email).last { mail -> mail.hrefs().any { it.startsWith(prefix) } }
            .hrefs().single { it.startsWith(prefix) }
            .removePrefix(prefix).decodeUriComponent()

    /**
     * Runs [call] while every send is parked (ULTRA-00391, decision 5): a send on the request path would hold the
     * answer until the gate opens. Fails when the answer needed the gate, or when anything tried to send.
     */
    private suspend fun <T> whileParked(call: suspend () -> T): T = coroutineScope {
        emails.parkSends()

        try {
            val running = async { call() }
            val answered = withTimeoutOrNull(20.seconds) { running.await() }

            withClue("nothing tries to send while the request runs") { emails.parkedSends shouldBe 0 }

            answered ?: run {
                emails.releaseSends()
                running.await()
                error("The request answered only after a parked send was released: it sends on the request path")
            }
        } finally {
            emails.releaseSends()
        }
    }

    private suspend fun isPending(id: String) = authSystem.deps.storage.authRecords.findLatestRecordBy(
        AuthRecord.PendingActivation, ActivationHardeningRealm.REALM, UserId(id),
    ) != null

    private val signInFailed = listOf(Message.Type.info to "Sign-in failed")

    init {
        "Sign-up with the address of an ACTIVE account" - {
            "answers exactly like a fresh sign-up" {
                val active = freshEmail("active")
                activeAccount(active)

                val fresh = signUp(freshEmail("fresh"))
                val again = signUp(active)

                fresh.status shouldBe HttpStatusCode.OK
                again shouldBe fresh
            }

            "mails its owner one notice, without a link, and leaves the account as it was" {
                val active = freshEmail("active")
                val id = activeAccount(active)
                emails.clear()

                signUp(active).status shouldBe HttpStatusCode.OK

                val mails = emails.capturedTo(active)
                mails shouldHaveSize 1
                mails.single().subject shouldContain "Someone tried to sign up with your address"
                mails.single().hrefs().shouldBeEmpty()

                withClue("still active, the password unchanged") {
                    isPending(id) shouldBe false
                    signIn(active, password).second.shouldNotBeNull()
                }
            }

            "mails one notice within the account's delay, however often, and answers every time alike" {
                // Round 1: anyone may sign an address up, so an unthrottled notice was a mail faucet, and two sign-ups in
                // a row told an active address (two mails) from a pending one (the second within its delay: none).
                val active = freshEmail("active")
                val id = activeAccount(active)
                val fresh = signUp(freshEmail("fresh"))
                emails.clear()

                repeat(3) { signUp(active) shouldBe fresh }

                emails.capturedTo(active) shouldHaveSize 1

                val record = withClue("the slot is stored per owner, as written") {
                    records.findSignUpAttemptNotice(ActivationHardeningRealm.REALM, UserId(id)).shouldNotBeNull()
                        .also { it.value.resends shouldBe it.value.cycleFirst }
                }

                withClue("past the first delay the next notice goes out, and the slot moves on") {
                    try {
                        kronos.mutate { advanceBy(tokenConfig.activationResendDelay(0) + 1.minutes) }

                        signUp(active) shouldBe fresh
                        emails.capturedTo(active) shouldHaveSize 2
                        records.findSignUpAttemptNotice(ActivationHardeningRealm.REALM, UserId(id)).shouldNotBeNull()
                            .value.resends shouldBe record.value.resends + 1
                    } finally {
                        kronos.set(Kronos.systemUtc)
                    }
                }
            }
        }

        "An ACTIVE address and one with NO account mail at the same calls, across the pending-account lifetime" {
            // Round 2: the notice delays grew forever while an expired pending address starts again. The calls climb
            // the delays, then two calls after the lifetime 6 minutes apart: without the restart the active address
            // is still at a long delay and the second call sends nothing.
            val active = freshEmail("active")
            activeAccount(active)
            val none = freshEmail("none")
            val lifetime = tokenConfig.pendingAccountLifetime
            emails.clear()

            // The sixth step, one minute after the fifth, is inside the new cycle's second delay on both sides
            val steps = listOf(
                0.minutes, 6.minutes, 16.minutes, lifetime - 22.minutes + 1.minutes, 6.minutes, 1.minutes,
            )
            val mailed = mutableListOf<Pair<Boolean, Boolean>>()

            try {
                steps.forEach { step ->
                    kronos.mutate { advanceBy(step) }

                    val before = emails.capturedTo(none).size to emails.capturedTo(active).size
                    signUp(none).status shouldBe HttpStatusCode.OK
                    signUp(active).status shouldBe HttpStatusCode.OK

                    mailed += (emails.capturedTo(none).size > before.first) to
                            (emails.capturedTo(active).size > before.second)
                }
            } finally {
                kronos.set(Kronos.systemUtc)
            }

            withClue("per call: (no account mailed, active mailed)") {
                mailed.map { it.second } shouldBe mailed.map { it.first }
                mailed.map { it.first } shouldBe listOf(true, true, true, true, true, false)
            }
        }

        "An address ACTIVATED inside a re-send delay stays silent like a pending one (maintainer, Accept + seed activation)" {
            // Activation seeds the owner notices from the pending marker, so the schedule goes on where it was.
            val activated = freshEmail("activated")
            val pending = freshEmail("pending")
            emails.clear()
            val mailed = mutableListOf<Pair<Boolean, Boolean>>()

            suspend fun probe() {
                val before = emails.capturedTo(pending).size to emails.capturedTo(activated).size
                signUp(pending).status shouldBe HttpStatusCode.OK
                signUp(activated).status shouldBe HttpStatusCode.OK
                mailed += (emails.capturedTo(pending).size > before.first) to
                        (emails.capturedTo(activated).size > before.second)
            }

            try {
                probe() // both sign up: one mail each
                kronos.mutate { advanceBy(6.minutes) }
                probe() // past the first delay: one re-send each

                // Activated through the newest link, inside the second delay (15 minutes)
                kronos.mutate { advanceBy(2.minutes) }
                val token = emails.lastTo(activated).shouldNotBeNull().hrefs().first()
                    .removePrefix(activationLinkPrefix).decodeUriComponent()
                apiApp {
                    anonymous {
                        api.authLogin.activateAccount(
                            realmParam,
                            body = AuthActivateAccountRequest(
                                provider = provider, token = token, password = password, displayName = "Test User",
                            ),
                        ) { status shouldBe HttpStatusCode.OK }
                    }
                }

                kronos.mutate { advanceBy(2.minutes) }
                probe() // inside the delay: silent on both sides
                kronos.mutate { advanceBy(12.minutes) }
                probe() // past it: one mail each, a re-send and a notice
            } finally {
                kronos.set(Kronos.systemUtc)
            }

            withClue("per probe: (pending mailed, activated mailed)") {
                mailed shouldBe listOf(true to true, true to true, false to false, true to true)
            }
        }

        "A burst of sign-ups of one FRESH address answers 200 to every one, and creates one account" {
            // Round 1: the losers of the unique index got 400 while an existing address always gets 200.
            val email = freshEmail("burst")
            emails.clear()

            var answers: List<Answer> = emptyList()

            // Every request passes the existence check before any creates: all but one lose at the unique index
            SignUpGate.arm(parties = 12)

            try {
                apiApp {
                    anonymous {
                        answers = coroutineScope {
                            (1..12).map {
                                async {
                                    var answer: Answer? = null
                                    api.authLogin.signUp(
                                        realmParam,
                                        body = AuthSignUpRequest.EmailAndPassword(provider = provider, email = email),
                                    ) {
                                        val response = apiResponse<Any?>()
                                        val messages = response.messages.orEmpty().map { it.type to it.text }
                                        answer = Answer(status, response.data, messages)
                                    }
                                    answer.shouldNotBeNull()
                                }
                            }.awaitAll()
                        }
                    }
                }
            } finally {
                SignUpGate.disarm()
            }

            answers shouldHaveSize 12

            answers.map { it.status }.toSet() shouldBe setOf(HttpStatusCode.OK)
            answers.toSet() shouldHaveSize 1

            kontainer.runQueuedJobsStrictly()

            withClue("one account, one mail: the activation link, no stray notice") {
                users.byEmail(EmailAddress.of(email)).shouldNotBeNull()
                val mails = emails.capturedTo(email)
                mails shouldHaveSize 1
                mails.single().hrefs().first() shouldStartWith activationLinkPrefix
            }
        }

        "Off the request path (ULTRA-00391)" - {
            // The flake of gate round 2: `active` got a fresh account's activation mail. Its link had been swept.
            "a link swept by the TTL before it is followed fails the activation with a 200; the account stays pending" {
                val email = freshEmail("swept")

                kronos.mutate { advanceBy(-(tokenConfig.pendingAccountLifetime + 1.minutes)) }
                val id = try {
                    signUp(email)
                    val id = users.byEmail(EmailAddress.of(email)).shouldNotBeNull()._id

                    withClue("shifted back past the lifetime, the link's token expires in the real past: the sweep's") {
                        records.findLatestRecordBy(AuthRecord.EmailVerificationToken, ActivationHardeningRealm.REALM, UserId(id))
                            .shouldNotBeNull().value.expiresAt shouldBeLessThan Kronos.systemUtc.instantNow().toEpochSeconds()
                    }

                    val token = activationTokenTo(email)
                    sweepActivationTokensOf(id)

                    activate(token) shouldBe false
                    id
                } finally {
                    kronos.set(Kronos.systemUtc)
                }

                isPending(id) shouldBe true

                withClue("signing up again retires the expired PENDING account and mails a fresh one: what the flake saw") {
                    emails.clear()
                    signUp(email)

                    users.byEmail(EmailAddress.of(email)).shouldNotBeNull()._id shouldNotBe id
                    emails.capturedTo(email).single().hrefs().first() shouldStartWith activationLinkPrefix
                }
            }

            "activeAccount survives a swept link: the account is active, and signing up again only notices its owner" {
                val email = freshEmail("resent")

                kronos.mutate { advanceBy(-(tokenConfig.pendingAccountLifetime + 1.minutes)) }
                val id = try {
                    activeAccountNow(email, sweepFirstLink = true)
                } finally {
                    kronos.set(Kronos.systemUtc)
                }

                emails.clear()
                signUp(email)

                users.byEmail(EmailAddress.of(email)).shouldNotBeNull()._id shouldBe id
                emails.capturedTo(email).single().let {
                    it.hrefs().shouldBeEmpty()
                    it.subject shouldContain "Someone tried to sign up with your address"
                }
            }

            "with every send parked, each public mail route answers for every kind of address; the worker mails after" {
                val fresh = freshEmail("fresh")
                val pending = freshEmail("pending")
                val active = freshEmail("active")
                val unknown = freshEmail("unknown")
                val retired = freshEmail("retired")
                // Activated before the lifetime: its first notice is due at once, like a fresh address's mail
                val activeId = activeAccount(active)

                // Pending past its first delay, so signing up again re-sends; `retired` declined its sign-up
                try {
                    kronos.mutate { advanceBy(-(tokenConfig.activationResendDelay(0) + 1.minutes)) }
                    signUp(pending)
                    signUp(retired)
                } finally {
                    kronos.set(Kronos.systemUtc)
                }
                cancel(tokenTo(retired, cancelLinkPrefix)) shouldBe true
                emails.clear()

                val queuedFrom = kronos.instantNow()
                val signUps = listOf(fresh, pending, active, retired).map { whileParked { signUp(it, send = false) } }
                val resets = listOf(fresh, active, unknown).map { whileParked { recover(it) } }

                signUps.toSet() shouldHaveSize 1
                resets.toSet() shouldHaveSize 1
                withClue("nothing is mailed before the worker runs") {
                    listOf(fresh, pending, active, unknown, retired).forEach { emails.capturedTo(it).shouldBeEmpty() }
                }
                val jobs = kontainer.get(BackgroundJobs::class)

                withClue("one job per request, none left from before") {
                    jobs.listQueuedJobs().toList() shouldHaveSize 7
                }

                kontainer.runQueuedJobsStrictly()

                // In any order: the jobs of one drain are due at the same moment
                fun linksTo(email: String) = emails.capturedTo(email).map { mail ->
                    listOf(activationLinkPrefix, resetLinkPrefix).single { mail.hrefs().first().startsWith(it) }
                }.toSet()

                // Names what went out where, should one of these fail: subjects and link routes, no tokens
                val sent = listOf(fresh, pending, active, unknown, retired).associate { address ->
                    address.substringBefore("-") to emails.capturedTo(address).map { mail ->
                        mail.subject to mail.hrefs().map { it.substringBeforeLast("/") }
                    }
                }

                // And what the worker left: the queue, and what this test's requests archived
                val queue = jobs.listQueuedJobs().toList().map { "${it.value.type} ${it.value.state}" }
                val archive = jobs.listArchivedJobs().toList().filter { (it.value.createdAt ?: queuedFrom) >= queuedFrom }
                    .map { "${it.value.type} after ${it.value.results.size} tries" }

                // A fresh-account mail to `active` means its account was replaced: say whether it still holds the address
                val activeNow = users.byEmail(EmailAddress.of(active))?._id.let { if (it == activeId) "same" else "replaced by $it" }

                withClue(
                    "the worker mails what the request path used to; sent: $sent; queue: $queue; archive: $archive; " +
                            "active account: $activeNow"
                ) {
                    linksTo(fresh) shouldBe setOf(activationLinkPrefix, resetLinkPrefix)
                    emails.capturedTo(fresh) shouldHaveSize 2
                    emails.capturedTo(pending).single().hrefs().first() shouldStartWith activationLinkPrefix
                    emails.capturedTo(active).let { mails ->
                        mails shouldHaveSize 2
                        mails.single { it.hrefs().isEmpty() }.subject shouldContain "Someone tried to sign up with your address"
                        mails.single { it.hrefs().isNotEmpty() }.hrefs().single() shouldStartWith resetLinkPrefix
                    }
                    // `retired` signed up anew: a fresh account, so an activation mail
                    emails.capturedTo(retired).single().hrefs().first() shouldStartWith activationLinkPrefix
                    emails.capturedTo(unknown).shouldBeEmpty()
                }

                withClue("no mailed token is ever stored in a job, queued or archived, decoded or as in the link") {
                    listOf(
                        fresh to activationLinkPrefix, fresh to cancelLinkPrefix,
                        pending to activationLinkPrefix, active to resetLinkPrefix,
                    ).forEach { (address, prefix) ->
                        val inLink = emails.capturedTo(address).flatMap { it.hrefs() }.last { it.startsWith(prefix) }
                            .removePrefix(prefix)

                        kontainer.backgroundJobsContaining(tokenTo(address, prefix)).shouldBeEmpty()
                        kontainer.backgroundJobsContaining(inLink).shouldBeEmpty()
                    }
                }

                withClue("completing the reset answers while parked too; the password-changed mail comes after") {
                    val token = tokenTo(active, resetLinkPrefix)
                    emails.clear()

                    whileParked {
                        apiApp {
                            anonymous {
                                api.authLogin.recoverAccountSetPasswordWithToken(
                                    realmParam,
                                    body = AuthRecoverAccountRequest.SetPasswordWithToken(
                                        provider = provider, token = token, password = "Reset-$password",
                                    ),
                                ) { status shouldBe HttpStatusCode.OK }
                            }
                        }
                    }
                    emails.capturedTo(active).shouldBeEmpty()

                    kontainer.runQueuedJobsStrictly()
                    emails.capturedTo(active).single().subject shouldContain "Your password was changed"
                }
            }

            "the cancel window is closed: after an owner cancels, the sign-up that mails at once answers like the silent one" {
                // ULTRA-00051's known window: a cancel frees the address, so its next sign-up mails at once where an
                // active address inside its delay stays silent. With the mail inline, the answer time told them apart.
                val active = freshEmail("active")
                activeAccount(active)
                val none = freshEmail("none")
                emails.clear()

                // Both mail at once: a fresh sign-up, and the first notice of a new cycle
                signUp(none) shouldBe signUp(active)
                emails.capturedTo(none) shouldHaveSize 1
                emails.capturedTo(active) shouldHaveSize 1

                // The owner of `none`'s mailbox declines the sign-up: the address is free again
                cancel(tokenTo(none, cancelLinkPrefix)) shouldBe true
                emails.clear()

                try {
                    kronos.mutate { advanceBy(1.minutes) }

                    // Inside the first delay. `none` signs up anew and mails at once; `active` stays silent
                    val afterCancel = whileParked { signUp(none, send = false) }
                    val silent = whileParked { signUp(active, send = false) }

                    afterCancel shouldBe silent

                    kontainer.runQueuedJobsStrictly()
                } finally {
                    kronos.set(Kronos.systemUtc)
                }

                withClue("the schedules still differ (accepted), but only the mailbox sees it, not the answer") {
                    emails.capturedTo(none) shouldHaveSize 1
                    emails.capturedTo(active).shouldBeEmpty()
                }
            }

            "a re-send queued, then the account activated before the worker runs: no mail, no new link" {
                val email = freshEmail("raced")

                try {
                    kronos.mutate { advanceBy(-(tokenConfig.activationResendDelay(0) + 1.minutes)) }
                    signUp(email)
                } finally {
                    kronos.set(Kronos.systemUtc)
                }
                val token = tokenTo(email, activationLinkPrefix)
                emails.clear()

                // Past the first delay: the re-send is queued, not sent
                signUp(email, send = false)

                apiApp {
                    anonymous {
                        api.authLogin.activateAccount(
                            realmParam,
                            body = AuthActivateAccountRequest(
                                provider = provider, token = token, password = password, displayName = "Test User",
                            ),
                        ) { status shouldBe HttpStatusCode.OK }
                    }
                }
                val id = users.byEmail(EmailAddress.of(email)).shouldNotBeNull()._id

                kontainer.runQueuedJobsStrictly()

                emails.capturedTo(email).shouldBeEmpty()
                records.findLatestRecordBy(AuthRecord.EmailVerificationToken, ActivationHardeningRealm.REALM, UserId(id))
                    .shouldBe(null)
                isPending(id) shouldBe false
            }

            listOf("a failing sender", "a throwing sender", "a throwing template", "an asserting template").forEach { cause ->
                "$cause on the real worker: 3 tries, an archived failed job, a failed record per try, no token left" {
                    val email = when (cause) {
                        "a failing sender" -> freshEmail("failing")
                        "a throwing sender" -> freshEmail("throwing")
                        // Round 3: an AssertionError quoting the link is a failed try too, and the link stays out of the job
                        "an asserting template" -> ThrowingRecoveryTemplate.ASSERTS_PREFIX + freshEmail("x")
                        else -> ThrowingRecoveryTemplate.PREFIX + freshEmail("x")
                    }
                    val id = activeAccount(email)
                    emails.clear()
                    when (cause) {
                        "a failing sender" -> emails.failSendsTo(email)
                        "a throwing sender" -> emails.failSendsTo(email, throwing = true)
                    }

                    try {
                        recover(email)

                        val first = kontainer.runQueuedJobs()
                        kontainer.makeQueuedJobsDue()
                        kontainer.runQueuedJobs()
                        kontainer.makeQueuedJobsDue()
                        val last = kontainer.runQueuedJobs()

                        withClue("the first try failed and waits for its retry") {
                            first.jobs.single().let { it.archived shouldBe false; it.results shouldHaveSize 1 }
                        }

                        last.jobs.single().let { job ->
                            job.archived shouldBe true
                            job.results shouldHaveSize 3
                            job.failed shouldBe true
                            // No address and no link in what the job stores of its tries
                            job.results.toString() shouldNotContain email
                            job.results.toString() shouldNotContain resetLinkPrefix
                        }
                    } finally {
                        emails.stopFailingSends()
                    }

                    emails.capturedTo(email).shouldBeEmpty()

                    // The account's activation mail is stored under its refs too
                    val stored = sentMessages.findByRefs(setOf(id)).toList().map { it.value() }
                        .filter { "password-reset" in it.tags }
                    stored shouldHaveSize 3
                    stored.forEach { it.result.shouldNotBeNull().success shouldBe false }

                    withClue("each failed try removed the reset token it issued") {
                        records.findLatestRecordBy(
                            AuthRecord.PasswordRecoveryToken, ActivationHardeningRealm.REALM, UserId(id),
                        ) shouldBe null
                    }
                }
            }

            "repeated resets of one address wait as ONE job; addresses with equal 32-bit hashes each get theirs" {
                // "an" and "c0" share String.hashCode, and so do the job data built from them: a dedupe on that hash
                // would let one address's request drop the other's mail
                val suffix = "${System.currentTimeMillis()}-${++counter}@enum.test"
                val one = "an-$suffix"
                val other = "c0-$suffix"
                one.hashCode() shouldBe other.hashCode()
                activeAccount(one)
                activeAccount(other)
                emails.clear()

                repeat(5) { recover(one) }
                recover(other)

                suspend fun queuedFor(address: String) =
                    kontainer.backgroundJobsContaining(address).filter { it.startsWith("queued:") }

                queuedFor(one) shouldHaveSize 1
                queuedFor(other) shouldHaveSize 1

                kontainer.runQueuedJobsStrictly()

                emails.capturedTo(one).single().hrefs().single() shouldStartWith resetLinkPrefix
                emails.capturedTo(other).single().hrefs().single() shouldStartWith resetLinkPrefix
            }

            "a sign-up and its re-send both queued: the worker mails only the newest slot" {
                val email = freshEmail("twice")

                try {
                    kronos.mutate { advanceBy(-(tokenConfig.activationResendDelay(0) + 1.minutes)) }
                    signUp(email, send = false)
                } finally {
                    kronos.set(Kronos.systemUtc)
                }
                // Past the first delay: the re-send takes the next slot while the first job still waits
                signUp(email, send = false)

                kontainer.runQueuedJobsStrictly()

                emails.capturedTo(email).single().hrefs().first() shouldStartWith activationLinkPrefix
            }

            "a queued activation whose account expired before the worker runs: no mail" {
                val email = freshEmail("expired")
                signUp(email, send = false)

                try {
                    kronos.mutate { advanceBy(tokenConfig.pendingAccountLifetime + 1.minutes) }

                    kontainer.runQueuedJobsStrictly()
                } finally {
                    kronos.set(Kronos.systemUtc)
                }

                emails.capturedTo(email).shouldBeEmpty()
            }
        }

        "Public sign-in" - {
            "an unknown address and a wrong password answer alike: one fixed text" {
                val active = freshEmail("active")
                activeAccount(active)

                val unknown = signIn(freshEmail("unknown"), password).first
                val wrong = signIn(active, "Wrong-$password").first

                unknown.status shouldBe HttpStatusCode.Forbidden
                unknown.messages shouldBe signInFailed
                wrong shouldBe unknown
            }

            "names no realm and no provider it could not find" {
                val unknownRealm = RealmParam(realm = RealmId("realm-$marker"))
                val noRealm = signIn(freshEmail("x"), password, realm = unknownRealm).first
                val noProvider = signIn(freshEmail("x"), password, provider = "provider-$marker").first

                listOf(noRealm, noProvider).forEach { answer ->
                    answer.messages shouldBe signInFailed
                    answer.messages.joinToString { it.second } shouldNotContain marker
                }
            }
        }

        "Public password reset names no provider it could not find" {
            var messages: List<Pair<Message.Type, String>>? = null

            apiApp {
                anonymous {
                    api.authLogin.recoverAccountSetPasswordWithToken(
                        realmParam,
                        body = AuthRecoverAccountRequest.SetPasswordWithToken(
                            provider = "provider-$marker", token = "t", password = password,
                        ),
                    ) {
                        status shouldBe HttpStatusCode.BadRequest
                        messages = apiResponse<Any?>().messages.orEmpty().map { it.type to it.text }
                    }
                }
            }

            messages shouldBe listOf(Message.Type.info to "Password reset failed")
        }

        "An authenticated password change that is refused says the code" {
            val active = freshEmail("active")
            val id = activeAccount(active)
            val token = signIn(active, password).second.shouldNotBeNull()
            var messages: List<Pair<Message.Type, String>>? = null

            apiApp {
                authenticate(token) {
                    api.authUser.setPassword(
                        realmParam,
                        body = AuthSetPasswordRequest(
                            provider = provider, userId = UserId(id), currentPassword = "Wrong-$password",
                            newPassword = "New-$password",
                        ),
                    ) {
                        status shouldBe HttpStatusCode.BadRequest
                        messages = apiResponse<Any?>().messages.orEmpty().map { it.type to it.text }
                    }
                }
            }

            messages shouldBe listOf(
                Message.Type.info to "Invalid credentials",
                Message.Type.error to "invalid_credentials",
            )
        }
    }
}
