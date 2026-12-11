package io.peekandpoke.funktor

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.matchers.types.shouldNotBeInstanceOf
import io.peekandpoke.funktor.auth.AuthSystem
import io.peekandpoke.funktor.auth.emails.AuthMailJob
import io.peekandpoke.funktor.auth.emails.AuthMailPerformer
import io.peekandpoke.funktor.auth.emails.AuthMailQueue
import io.peekandpoke.funktor.cluster.backgroundjobs.BackgroundJobs
import io.peekandpoke.funktor.cluster.backgroundjobs.domain.BackgroundJobExecutionResult
import io.peekandpoke.funktor.cluster.backgroundjobs.domain.BackgroundJobQueued
import io.peekandpoke.funktor.core.App
import io.peekandpoke.funktor.core.AppKontainers
import io.peekandpoke.funktor.core.funktorApp
import io.peekandpoke.funktor.core.lifecycle.AppStartFindings
import io.peekandpoke.funktor.insights.InsightsFileRepository
import io.peekandpoke.funktor.insights.InsightsRepository
import io.peekandpoke.funktor.messaging.Email
import io.peekandpoke.funktor.messaging.MessagingServices
import io.peekandpoke.funktor.messaging.api.EmailBody
import io.peekandpoke.funktor.messaging.api.EmailDestination
import io.peekandpoke.funktor.messaging.api.EmailResult
import io.peekandpoke.funktor.messaging.senders.CapturedEmails
import io.peekandpoke.funktor.testing.AppSpec
import io.peekandpoke.funktor.testing.backgroundJobsContaining
import io.peekandpoke.funktor.testing.makeQueuedJobsDue
import io.peekandpoke.funktor.testing.runQueuedJobs
import io.peekandpoke.funktor.testing.runQueuedJobsStrictly
import io.peekandpoke.karango.config.ArangoDbConfig
import io.peekandpoke.karango.karango
import io.peekandpoke.monko.MongoDbConfig
import io.peekandpoke.monko.monko
import io.peekandpoke.ultra.datetime.Kronos
import io.peekandpoke.ultra.datetime.MpInstant
import io.peekandpoke.ultra.kontainer.kontainer
import io.peekandpoke.ultra.log.Log
import io.peekandpoke.ultra.log.LogLevel
import io.peekandpoke.ultra.vault.Stored
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.cancellation.CancellationException
import kotlin.random.Random
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** What [ScriptedAuthMailPerformer] does: records each job, fails while [failuresLeft] is above 0, else sends. */
object ScriptedAuthMail {
    val performed = ConcurrentLinkedQueue<AuthMailJob>()
    val failuresLeft = AtomicInteger(0)

    /** The address every scripted mail goes to. */
    const val TO = "auth-mail-jobs@test.local"
}

/** Sends a plain mail per job through the app's messaging, so it is captured (and can be parked). */
class ScriptedAuthMailPerformer(private val messaging: MessagingServices) : AuthMailPerformer {
    override suspend fun perform(job: AuthMailJob): EmailResult {
        ScriptedAuthMail.performed.add(job)

        if (ScriptedAuthMail.failuresLeft.getAndDecrement() > 0) {
            return EmailResult.ofError(IllegalStateException("scripted failure for ${ScriptedAuthMail.TO}"))
        }

        return messaging.mailing.send(
            Email(
                source = "noreply@test.local",
                destination = EmailDestination.to(ScriptedAuthMail.TO),
                subject = job.describe(),
                body = EmailBody.Text("realm ${job.realm}"),
            )
        )
    }
}

private val karangoAuthMailApp = funktorApp<FunktorAllTestConfig>(
    kontainers = { config ->
        AppKontainers(
            createBlueprint(config).extend {
                dynamic(AuthMailPerformer::class) { messaging: MessagingServices -> ScriptedAuthMailPerformer(messaging) }
            }
        )
    },
)

private val monkoAuthMailApp = funktorApp<FunktorAllTestConfig>(
    kontainers = { config ->
        AppKontainers(
            kontainer {
                funktor(
                    config = config,
                    rest = { jwt() },
                    logging = { useKarango() },
                    cluster = { useMonko() },
                    messaging = { useKarango() },
                    saas = { useKarango() },
                    auth = { useKarango() },
                )

                karango(config = ArangoDbConfig.forUnitTests)
                monko(config = MongoDbConfig.forUnitTests)

                dynamic(InsightsRepository::class) { InsightsFileRepository(insightsDepotDir) }

                module(TestUserModule)

                dynamic(AuthMailPerformer::class) { messaging: MessagingServices -> ScriptedAuthMailPerformer(messaging) }
            }
        )
    },
)

/** Auth mail jobs with the jobs queue on Karango. */
class KarangoAuthMailJobsE2eSpec : AuthMailJobsE2eSpec(karangoAuthMailApp)

/** Auth mail jobs with the jobs queue on Monko. */
class MonkoAuthMailJobsE2eSpec : AuthMailJobsE2eSpec(monkoAuthMailApp)

/** End-to-end: auth mails queued as background jobs are sent by the worker, retried, and leave no secret (ULTRA-00391). */
abstract class AuthMailJobsE2eSpec(app: App.Definition<FunktorAllTestConfig>) : AppSpec<FunktorAllTestConfig>(app) {

    private val queue by service(AuthMailQueue::class)
    private val captured by service(CapturedEmails::class)
    private val jobs by service(BackgroundJobs::class)
    private val handler by service(AuthMailJobHandler::class)

    private fun unique(prefix: String) = "$prefix-${Random.nextLong(Long.MAX_VALUE)}"

    private fun mailsFor(job: AuthMailJob) = captured.capturedTo(ScriptedAuthMail.TO).filter { it.subject == job.describe() }

    /** The queued or archived job carrying [marker] in its data. */
    private suspend fun queuedWith(marker: String): Stored<BackgroundJobQueued>? =
        jobs.listQueuedJobs().toList().singleOrNull { it.resolve().data.toString().contains(marker) }

    private suspend fun archivedWith(marker: String) =
        jobs.listArchivedJobs().toList().singleOrNull { it.resolve().data.toString().contains(marker) }

    init {
        "The app's AuthMailQueue queues background jobs" {
            apiApp { }

            queue.shouldBeInstanceOf<AuthMailJobQueue>()
        }

        "A queued auth mail is sent by the jobs worker, not when it is queued" {
            apiApp { }
            ScriptedAuthMail.failuresLeft.set(0)
            val job = AuthMailJob.PasswordChanged(realm = "e2e", user = unique("user"))

            queue.enqueue(job)
            mailsFor(job).shouldBeEmpty()

            kontainer.runQueuedJobs()

            mailsFor(job) shouldHaveSize 1
            archivedWith(job.user)!!.resolve().results.single().shouldBeInstanceOf<BackgroundJobExecutionResult.Success>()
        }

        "Every kind of auth mail comes back from the job codec as it was queued" {
            apiApp { }
            ScriptedAuthMail.failuresLeft.set(0)
            val id = unique("codec")
            val all = listOf(
                AuthMailJob.Activation(realm = "e2e", user = "$id-a", marker = "$id-m", resends = 2),
                AuthMailJob.SignUpAttemptNotice(realm = "e2e", user = "$id-n"),
                AuthMailJob.PasswordRecovery(realm = "e2e", address = "$id@test.local"),
                AuthMailJob.PasswordChanged(realm = "e2e", user = "$id-c"),
            )

            all.forEach { queue.enqueue(it) }
            kontainer.runQueuedJobs()

            ScriptedAuthMail.performed.filter { it.toString().contains(id) } shouldContainExactlyInAnyOrder all
        }

        "A failing send is tried 3 times, 30 s apart, then archived as failed" {
            apiApp { }
            val job = AuthMailJob.PasswordChanged(realm = "e2e", user = unique("failing"))
            ScriptedAuthMail.failuresLeft.set(3)

            queue.enqueue(job)

            repeat(2) { round ->
                kontainer.runQueuedJobs()

                val waiting = queuedWith(job.user)!!.resolve()
                waiting.state shouldBe BackgroundJobQueued.State.WAITING
                waiting.results shouldHaveSize round + 1
                (waiting.dueAt - Kronos.systemUtc.instantNow()).let {
                    it shouldBeGreaterThan 25.seconds
                    it shouldBeLessThan 31.seconds
                }

                // runQueuedJobs leaves a pending retry to its delay
                kontainer.runQueuedJobs()
                queuedWith(job.user)!!.resolve().results shouldHaveSize round + 1

                kontainer.makeQueuedJobsDue()
            }

            kontainer.runQueuedJobs()

            queuedWith(job.user) shouldBe null
            archivedWith(job.user)!!.resolve().results.let { results ->
                results shouldHaveSize 3
                results.forEach { it.shouldBeInstanceOf<BackgroundJobExecutionResult.Failed>() }
                // the stored error names the mail and the try, and carries no address
                results.map { it.toString() }.forEach { it shouldNotContain ScriptedAuthMail.TO }
            }
            mailsFor(job).shouldBeEmpty()
        }

        "runQueuedJobsStrictly fails on a failed try, naming the job; runQueuedJobs answers it" {
            apiApp { }
            val job = AuthMailJob.PasswordChanged(realm = "e2e", user = unique("strict"))
            ScriptedAuthMail.failuresLeft.set(1)

            queue.enqueue(job)

            shouldThrow<AssertionError> { kontainer.runQueuedJobsStrictly() }.message.shouldNotBeNull().let {
                it shouldContain job.user
                it shouldContain "still queued after 1 tries"
            }

            kontainer.makeQueuedJobsDue()
            val run = kontainer.runQueuedJobs()

            run.jobs.single { it.data.toString().contains(job.user) }.let {
                it.archived shouldBe true
                it.failed shouldBe false
                it.results shouldHaveSize 2
            }
            mailsFor(job) shouldHaveSize 1
        }

        "runQueuedJobs leaves a job queued for later waiting; makeQueuedJobsDue runs it" {
            apiApp { }
            ScriptedAuthMail.failuresLeft.set(0)
            val job = AuthMailJob.PasswordChanged(realm = "e2e", user = unique("later"))

            handler.queue(data = job, dueAt = MpInstant.now().plus(1.hours))

            kontainer.runQueuedJobsStrictly().jobs.none { it.data.toString().contains(job.user) } shouldBe true
            mailsFor(job).shouldBeEmpty()

            kontainer.makeQueuedJobsDue()
            kontainer.runQueuedJobsStrictly()
            mailsFor(job) shouldHaveSize 1
        }

        "A parked send holds the job's mail until released" {
            apiApp { }
            ScriptedAuthMail.failuresLeft.set(0)
            val job = AuthMailJob.PasswordChanged(realm = "e2e", user = unique("parked"))

            captured.parkSends()
            try {
                queue.enqueue(job)

                coroutineScope {
                    val running = async { kontainer.runQueuedJobs() }

                    withTimeout(10.seconds) { while (captured.parkedSends < 1) delay(10.milliseconds) }
                    mailsFor(job).shouldBeEmpty()

                    captured.releaseSends()
                    running.await()
                }
            } finally {
                captured.releaseSends()
            }

            mailsFor(job) shouldHaveSize 1
        }

        "The job scan finds text in queued and in archived jobs, and nothing else" {
            apiApp { }
            ScriptedAuthMail.failuresLeft.set(0)
            val marker = unique("scan")

            queue.enqueue(AuthMailJob.PasswordRecovery(realm = "e2e", address = "$marker@test.local"))

            kontainer.backgroundJobsContaining(marker).single() shouldContain "queued:"

            kontainer.runQueuedJobs()

            kontainer.backgroundJobsContaining(marker).single() shouldContain "archived:"
            kontainer.backgroundJobsContaining(unique("absent")).shouldBeEmpty()
        }
    }
}

/** The handler alone: one warning per failed try, without the error's detail (ULTRA-00391). */
class AuthMailJobHandlerSpec : StringSpec({

    class CapturingLog : Log {
        val warnings = ConcurrentLinkedQueue<String>()
        override fun log(level: LogLevel, message: String, error: Throwable?) {
            if (level == LogLevel.WARNING) warnings.add(message)
        }
    }

    "the jobs start check stays quiet without an email-and-password realm" {
        val findings = AppStartFindings()
        val noRealms = lazy { AuthSystem(realms = lazy { emptyList() }, deps = lazy { error("not used") }) }

        val jobQueue = AuthMailJobQueue(AuthMailJobHandler(lazy { error("not used") }, { null }, CapturingLog()))

        AuthMailJobsStartCheck(BackgroundJobs.Queue.Null(), jobQueue, noRealms, findings).check()

        findings.errors.shouldBeEmpty()
    }

    "the jobs start check stays quiet when auth mails go through an AuthMailQueue of the app's own" {
        val findings = AppStartFindings()
        val ownQueue = AuthMailQueue { }
        // Not even read: what the realms send does not matter when the mails do not go to the jobs
        val realms = lazy<AuthSystem> { error("the realms are not read") }

        AuthMailJobsStartCheck(BackgroundJobs.Queue.Null(), ownQueue, realms, findings).check()

        findings.errors.shouldBeEmpty()
    }

    fun queued(job: AuthMailJob, tries: Int = 0) = BackgroundJobQueued(
        type = AuthMailJobHandler.JOB_TYPE,
        data = job,
        retryPolicy = AuthMailJobHandler.retryPolicy,
        createdAt = Kronos.systemUtc.instantNow(),
        results = List(tries) {
            BackgroundJobExecutionResult.Failed(
                serverId = "s", data = emptyMap(), startedAt = Kronos.systemUtc.instantNow(), endedAt = Kronos.systemUtc.instantNow(),
            )
        },
    )

    val job = AuthMailJob.PasswordRecovery(realm = "r", address = "secret-address@test.local")

    "a success returns the message id and logs nothing" {
        val log = CapturingLog()
        val handler = AuthMailJobHandler(lazy { error("not used") }, { EmailResult.ofMessageId("m-1") }, log)

        handler.execute(queued(job), job) shouldBe "m-1"
        log.warnings.shouldBeEmpty()
    }

    "nothing to send archives the job as done, saying so" {
        val handler = AuthMailJobHandler(lazy { error("not used") }, { null }, CapturingLog())

        handler.execute(queued(job), job) shouldBe AuthMailJobHandler.NOTHING_TO_SEND
    }

    "a failed or throwing send logs one warning per try and throws, never naming the address or the error" {
        listOf(
            // A failed result: its error stays out of the log
            "" to AuthMailPerformer { EmailResult.ofError(IllegalStateException("bounced: secret-address@test.local")) },
            // A throw: its class names the cause, its message stays out
            ": IllegalStateException" to
                    AuthMailPerformer { throw IllegalStateException("template threw for secret-address@test.local") },
            // ULTRA-00391 round 3: an assertion and a foreign cancellation are failed tries like any other
            ": AssertionError" to
                    AuthMailPerformer { throw AssertionError("secret-address@test.local: https://a.b/reset/live-token") },
            ": CancellationException" to AuthMailPerformer { throw CancellationException("not the worker's") },
            ": TimeoutCancellationException" to AuthMailPerformer { withTimeout(1.milliseconds) { delay(1.seconds) }; null },
        ).forEach { (cause, performer) ->
            val log = CapturingLog()
            val handler = AuthMailJobHandler(lazy { error("not used") }, performer, log)

            val thrown = shouldThrow<AuthMailFailedException> { handler.execute(queued(job, tries = 1), job) }

            thrown.message shouldBe "Sending the 'Password Recovery' email in realm r failed (try 2 of 3)$cause"
            log.warnings.toList() shouldBe listOf(thrown.message)
            log.warnings.single() shouldNotContain "secret-address"
            thrown.stackTraceToString() shouldNotContain "live-token"
        }
    }

    "a JVM in trouble escapes the try as it is" {
        val handler = AuthMailJobHandler(lazy { error("not used") }, { throw StackOverflowError() }, CapturingLog())

        shouldThrow<StackOverflowError> { handler.execute(queued(job), job) }
    }

    "the worker's own cancellation escapes the try: no failed try, no warning" {
        val log = CapturingLog()
        val handler = AuthMailJobHandler(
            lazy { error("not used") },
            { currentCoroutineContext().cancel(); throw CancellationException("the worker stops") },
            log,
        )

        val running = async { handler.execute(queued(job), job) }

        shouldThrow<CancellationException> { running.await() }.shouldNotBeInstanceOf<AuthMailFailedException>()
        log.warnings.shouldBeEmpty()
    }
})

private val noJobsQueueApp = funktorApp<FunktorAllTestConfig>(
    kontainers = { config ->
        AppKontainers(
            kontainer {
                funktor(
                    config = config,
                    rest = { jwt() },
                    logging = { useKarango() },
                    // no storage: the jobs queue stays BackgroundJobs.Queue.Null
                    cluster = { },
                    messaging = { useKarango() },
                    saas = { useKarango() },
                    auth = { useKarango() },
                )

                karango(config = ArangoDbConfig.forUnitTests)

                dynamic(InsightsRepository::class) { InsightsFileRepository(insightsDepotDir) }

                module(TestUserModule)
            }
        )
    },
)

/** Without a stored jobs queue the app does not start: auth mails would be dropped (ULTRA-00391). */
class StartCheckAuthMailJobsE2eSpec : AppSpec<FunktorAllTestConfig>(noJobsQueueApp) {
    init {
        "an app whose jobs queue is not stored does not start, and names the fix" {
            failedStartMessage().let {
                it.shouldNameOneErrorFrom(AuthMailJobsStartCheck.SOURCE)
                it shouldContain AuthMailJobsStartCheck.NO_JOBS_QUEUE
            }
        }
    }
}
