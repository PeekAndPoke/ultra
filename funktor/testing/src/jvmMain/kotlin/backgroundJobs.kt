package io.peekandpoke.funktor.testing

import io.peekandpoke.funktor.cluster.backgroundjobs.BackgroundJobs
import io.peekandpoke.funktor.cluster.backgroundjobs.domain.BackgroundJobQueued
import io.peekandpoke.funktor.cluster.workers.WorkersRunner
import io.peekandpoke.ultra.datetime.Kronos
import io.peekandpoke.ultra.kontainer.Kontainer

/**
 * Runs the queued background jobs now, as the worker would, until none is due (ULTRA-00391). A job never tried is
 * made due first (a queued job waits a moment before it is due); a retry waits for its delay: [makeQueuedJobsDue]
 * runs it at once.
 */
suspend fun Kontainer.runQueuedJobs() {
    makeWaitingJobsDue { it.results.isEmpty() }
    get(BackgroundJobs::class).runQueuedJobs { WorkersRunner.State.Running }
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
