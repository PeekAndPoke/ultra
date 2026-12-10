package io.peekandpoke.funktor

import io.ktor.server.application.Application
import io.peekandpoke.funktor.auth.emails.AuthMailJob
import io.peekandpoke.funktor.auth.emails.AuthMailPerformer
import io.peekandpoke.funktor.auth.emails.AuthMailQueue
import io.peekandpoke.funktor.cluster.backgroundjobs.BackgroundJobs
import io.peekandpoke.funktor.cluster.backgroundjobs.domain.BackgroundJobQueued
import io.peekandpoke.funktor.cluster.backgroundjobs.domain.BackgroundJobRetryPolicy
import io.peekandpoke.funktor.core.lifecycle.AppLifeCycleHooks
import io.peekandpoke.funktor.core.lifecycle.AppStartFindings
import io.peekandpoke.funktor.messaging.api.EmailResult
import io.peekandpoke.ultra.log.Log
import io.peekandpoke.ultra.reflection.kType
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.seconds

/** Thrown for a failed try, so the retry policy schedules the next. Carries no detail that could hold a secret. */
class AuthMailFailedException(message: String) : RuntimeException(message)

/**
 * The background job behind [AuthMailJobQueue] (ULTRA-00391): one job per mail, run through the
 * [AuthMailPerformer]. A failed try logs one warning and is retried by [retryPolicy]; after the last the job is
 * archived as failed, every try with it. Nothing to send (null) archives it as done, with no output.
 */
class AuthMailJobHandler(
    backgroundJobs: Lazy<BackgroundJobs>,
    private val performer: AuthMailPerformer,
    private val log: Log,
) : BackgroundJobs.Handler<AuthMailJob, String?>(backgroundJobs, kType()) {

    companion object {
        /** The job type of auth mails. */
        const val JOB_TYPE = "funktor-auth-mail"

        /** Maintainer, 2026-12-10: "3 tries, 30 s apart". */
        val retryPolicy: BackgroundJobRetryPolicy.LinearDelay =
            BackgroundJobRetryPolicy.LinearDelay(delay = 30.seconds, maxTries = 3)
    }

    override val jobType: String = JOB_TYPE

    /** Queues [job] with the [retryPolicy]. */
    suspend fun enqueue(job: AuthMailJob) {
        queue(data = job, retryPolicy = retryPolicy)
    }

    override suspend fun execute(job: BackgroundJobQueued, data: AuthMailJob): String? {
        var notImplemented = false

        val result = try {
            performer.perform(data) ?: return null
        } catch (e: Throwable) {
            if (e is CancellationException || e is VirtualMachineError || e is AssertionError) throw e

            notImplemented = e is NotImplementedError
            EmailResult.ofError(e)
        }

        if (!result.success) {
            val tried = job.results.size + 1
            // No error detail: a provider's message may hold the address, a template's the link
            val message = "Sending the ${data.describe()} failed (try $tried of ${retryPolicy.maxTries})"

            // A stub that is not implemented is an operator's job: ERROR; a failing mail: WARNING
            if (notImplemented) log.error(message) else log.warning(message)

            throw AuthMailFailedException(message)
        }

        return result.messageId
    }
}

/**
 * The [AuthMailQueue] of funktor-all: queues each mail as an [AuthMailJobHandler] job. A class of its own, because
 * the handler must stay registered as itself: under another service type the jobs worker does not find it.
 */
class AuthMailJobQueue(private val handler: AuthMailJobHandler) : AuthMailQueue {
    override suspend fun enqueue(job: AuthMailJob) = handler.enqueue(job)
}

/**
 * Refuses to start when auth mails would be queued but never stored: without a stored jobs queue
 * ([BackgroundJobs.Queue.Null]) every auth mail is dropped without a trace (ULTRA-00391).
 */
class AuthMailJobsStartCheck(
    private val queue: BackgroundJobs.Queue,
    private val findings: AppStartFindings,
) : AppLifeCycleHooks.OnAppStarting {

    companion object {
        /** The source of the findings. */
        const val SOURCE = "Auth"

        /** No stored jobs queue. */
        const val NO_JOBS_QUEUE: String =
            "funktor auth sends its mails through background jobs, but the jobs queue is not stored " +
                    "(BackgroundJobs.Queue.Null), so every auth mail would be dropped. Configure cluster = " +
                    "{ useKarango() } or { useMonko() }, and launch the workers with launchWorkers { ... }."
    }

    override val executionOrder = AppLifeCycleHooks.ExecutionOrder.StartChecks

    override suspend fun onAppStarting(application: Application) = check()

    internal fun check() {
        if (queue is BackgroundJobs.Queue.Null) findings.error(SOURCE, NO_JOBS_QUEUE)
    }
}
