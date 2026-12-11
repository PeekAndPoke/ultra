package io.peekandpoke.funktor

import io.ktor.server.application.Application
import io.peekandpoke.funktor.auth.AuthEscapes
import io.peekandpoke.funktor.auth.AuthSystem
import io.peekandpoke.funktor.auth.emails.AuthMailJob
import io.peekandpoke.funktor.auth.emails.AuthMailPerformer
import io.peekandpoke.funktor.auth.emails.AuthMailQueue
import io.peekandpoke.funktor.auth.emails.sendsAuthMails
import io.peekandpoke.funktor.cluster.backgroundjobs.BackgroundJobs
import io.peekandpoke.funktor.cluster.backgroundjobs.domain.BackgroundJobQueued
import io.peekandpoke.funktor.cluster.backgroundjobs.domain.BackgroundJobRetryPolicy
import io.peekandpoke.funktor.core.lifecycle.AppLifeCycleHooks
import io.peekandpoke.funktor.core.lifecycle.AppStartFindings
import io.peekandpoke.funktor.messaging.api.EmailResult
import io.peekandpoke.ultra.log.Log
import io.peekandpoke.ultra.reflection.kType
import kotlin.time.Duration.Companion.seconds

/** Thrown for a failed try, so the retry policy schedules the next. Carries no detail that could hold a secret. */
internal class AuthMailFailedException(message: String) : RuntimeException(message)

/**
 * The background job behind [AuthMailJobQueue] (ULTRA-00391): one job per mail, run through the
 * [AuthMailPerformer]. A failed try logs one warning and is retried by [retryPolicy]; after the last the job is
 * archived as failed, every try with it. Nothing to send archives it as done, with [NOTHING_TO_SEND].
 */
class AuthMailJobHandler(
    backgroundJobs: Lazy<BackgroundJobs>,
    private val performer: AuthMailPerformer,
    private val log: Log,
) : BackgroundJobs.Handler<AuthMailJob, String?>(backgroundJobs, kType()) {

    companion object {
        /** The job type of auth mails. */
        const val JOB_TYPE = "funktor-auth-mail"

        /** The output of a job with nothing left to send: the account is gone or moved on. */
        const val NOTHING_TO_SEND = "nothing to send"

        /** Maintainer, 2026-12-10: "3 tries, 30 s apart". */
        val retryPolicy: BackgroundJobRetryPolicy.LinearDelay =
            BackgroundJobRetryPolicy.LinearDelay(delay = 30.seconds, maxTries = 3)
    }

    override val jobType: String = JOB_TYPE

    /** Queues [job] with the [retryPolicy]; one waiting job per [AuthMailJob.waitingKey]. */
    suspend fun enqueue(job: AuthMailJob) {
        when (val key = job.waitingKey()) {
            null -> queue(data = job, retryPolicy = retryPolicy)
            else -> queueIfNotWaiting(data = job, key = key, retryPolicy = retryPolicy)
        }
    }

    override suspend fun execute(job: BackgroundJobQueued, data: AuthMailJob): String? {
        var thrown: Throwable? = null

        val result = try {
            performer.perform(data) ?: return NOTHING_TO_SEND
        } catch (e: Throwable) {
            // Only the worker's own stop escapes: an assertion or a foreign cancellation is a failed try like any other
            if (AuthEscapes.onWorker(e)) throw e

            thrown = e
            EmailResult.ofError(e)
        }

        if (!result.success) {
            val tried = job.results.size + 1
            val notImplemented = thrown is NotImplementedError
            // The class of a throw, no message: a provider's message may hold the address, a template's the link
            val cause = thrown?.let { ": ${it::class.simpleName}" } ?: ""
            val message = "Sending the ${data.describe()} failed (try $tried of ${retryPolicy.maxTries})$cause"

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
 * ([BackgroundJobs.Queue.Null]) every auth mail is dropped without a trace (ULTRA-00391). Only when a realm sends
 * auth mails, and the registered [AuthMailQueue] is the [AuthMailJobQueue].
 */
class AuthMailJobsStartCheck(
    private val queue: BackgroundJobs.Queue,
    private val mailQueue: AuthMailQueue,
    authSystem: Lazy<AuthSystem>,
    private val findings: AppStartFindings,
) : AppLifeCycleHooks.OnAppStarting {

    private val authSystem by authSystem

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
        // An app that routes auth mails elsewhere (its own AuthMailQueue) does not need the jobs queue
        if (mailQueue !is AuthMailJobQueue) return

        if (queue is BackgroundJobs.Queue.Null && authSystem.sendsAuthMails()) findings.error(SOURCE, NO_JOBS_QUEUE)
    }
}
