package io.peekandpoke.funktor.testing

import io.peekandpoke.funktor.cluster.backgroundjobs.BackgroundJobs
import io.peekandpoke.funktor.cluster.backgroundjobs.domain.BackgroundJobExecutionResult
import io.peekandpoke.funktor.cluster.backgroundjobs.domain.BackgroundJobQueued
import io.peekandpoke.funktor.cluster.workers.WorkersRunner
import io.peekandpoke.ultra.datetime.Kronos
import io.peekandpoke.ultra.kontainer.Kontainer
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** What one [runQueuedJobs] did: the jobs that were due, as they ended up. */
data class QueuedJobsRun(val jobs: List<Job>) {

    companion object {
        /** How far ahead [runQueuedJobs] pulls a job never tried. */
        val pullForward: Duration = 5.seconds
    }

    /** A job that was due: [archived] when done for good, else still queued (a retry, or never claimed). */
    data class Job(
        val type: String,
        val data: Any?,
        val results: List<BackgroundJobExecutionResult>,
        val archived: Boolean,
    ) {
        /** Its last try failed, or it was not tried at all. */
        val failed: Boolean get() = results.lastOrNull() !is BackgroundJobExecutionResult.Success

        override fun toString() =
            "$type ${if (archived) "archived" else "still queued"} after ${results.size} tries: $data"
    }

    /** The jobs whose last try failed, or that were never claimed. */
    val failed: List<Job> get() = jobs.filter { it.failed }
}

/** The newest archived jobs [runQueuedJobs] reads to find what it archived. */
private const val ARCHIVE_PAGE = 200

/**
 * Runs the queued background jobs now, as the worker would, until none is due (ULTRA-00391), and answers what ran. A
 * job never tried and due within [QueuedJobsRun.pullForward] is made due first (a queued job waits a moment before
 * it is due); a job queued for later, and a retry, wait for their time: [makeQueuedJobsDue] runs them at once. A
 * failed try or a job never claimed is in the answer only: see [runQueuedJobsStrictly].
 *
 * Do not launch the workers (`launchWorkers { }`) in a test that uses this: they would claim the jobs in a race with
 * this call.
 */
suspend fun Kontainer.runQueuedJobs(): QueuedJobsRun {
    val soon = Kronos.systemUtc.instantNow().plus(QueuedJobsRun.pullForward)
    makeWaitingJobsDue { it.results.isEmpty() && it.dueAt <= soon }

    val jobs = get(BackgroundJobs::class)
    val now = Kronos.systemUtc.instantNow()
    val due = get(BackgroundJobs.Queue::class).listAll().toList()
        .filter { it.resolve().state == BackgroundJobQueued.State.WAITING && it.resolve().dueAt <= now }

    jobs.runQueuedJobs { WorkersRunner.State.Running }

    val stillQueued = due.associate { it._id to jobs.getQueuedJob(it._id)?.resolve() }

    // The archive keeps no queue id: a job is found again by its type, creation time and data. Newest first, and only
    // the newest page: what this run archived is in it, a long-lived archive is not read whole. Page 0 is the first
    // page on both backends.
    val archived = when {
        stillQueued.values.any { it == null } ->
            jobs.listArchivedJobs(page = 0, epp = maxOf(ARCHIVE_PAGE, due.size * 2)).toList().map { it.resolve() }

        else -> emptyList()
    }

    return QueuedJobsRun(
        due.map { queued ->
            val before = queued.resolve()

            stillQueued[queued._id]
                ?.let { QueuedJobsRun.Job(it.type, it.data, it.results, archived = false) }
                ?: archived
                    .firstOrNull { it.type == before.type && it.createdAt == before.createdAt && it.data == before.data }
                    ?.let { QueuedJobsRun.Job(it.type, it.data, it.results, archived = true) }
                ?: QueuedJobsRun.Job(before.type, before.data, before.results, archived = false)
        }
    )
}

/**
 * As [runQueuedJobs], but fails when a due job's last try failed or it was never claimed, naming every such job and
 * listing the queue as it was left.
 */
suspend fun Kontainer.runQueuedJobsStrictly(): QueuedJobsRun = runQueuedJobs().also { run ->
    if (run.failed.isNotEmpty()) {
        val left = get(BackgroundJobs::class).listQueuedJobs().toList().map { it.resolve() }
            .joinToString("; ") { "${it.type} ${it.state} after ${it.results.size} tries, due ${it.dueAt}: ${it.data}" }

        throw AssertionError(
            "Background jobs failed or were not run: ${run.failed.joinToString("; ")}. Still queued: [$left]"
        )
    }
}

/** Makes every waiting background job due now, retries included. */
suspend fun Kontainer.makeQueuedJobsDue() {
    makeWaitingJobsDue { true }
}

private suspend fun Kontainer.makeWaitingJobsDue(which: (BackgroundJobQueued) -> Boolean) {
    val queue = get(BackgroundJobs.Queue::class)
    val now = Kronos.systemUtc.instantNow()

    queue.listAll().toList()
        .filter { it.resolve().state == BackgroundJobQueued.State.WAITING && which(it.resolve()) }
        .forEach { job -> queue.modify(job) { it.copy(dueAt = now) } }
}

/**
 * The queued and archived background jobs whose stored form contains [text] anywhere (data, results, errors), as
 * `queued:<id>` or `archived:<id>`. For proving that a secret never reaches a job, e.g. a mailed token.
 */
suspend fun Kontainer.backgroundJobsContaining(text: String): List<String> {
    val jobs = get(BackgroundJobs::class)

    val queued = jobs.listQueuedJobs().toList()
        .filter { it.resolve().toString().contains(text) }
        .map { "queued:${it._id}" }

    val archived = jobs.listArchivedJobs().toList()
        .filter { it.resolve().toString().contains(text) }
        .map { "archived:${it._id}" }

    return queued + archived
}
