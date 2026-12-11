package io.peekandpoke.funktor.auth

import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlin.coroutines.cancellation.CancellationException

/** What auth code lets through instead of answering it as a failure, one rule per path (ULTRA-00391). */
object AuthEscapes {

    /**
     * On the request path: a cancellation of the call (a timeout inside it is a failure like any other), a JVM in
     * trouble, a test's assertion. Any other `Error`, a `TODO()` stub's say, is a failure: else one kind of address
     * would get a 500.
     */
    fun onRequest(e: Throwable): Boolean =
        (e is CancellationException && e !is TimeoutCancellationException) ||
                e is VirtualMachineError || e is AssertionError

    /**
     * On the worker, sending a queued auth mail: only the worker's own cancellation and a JVM in trouble. Anything
     * else, an assertion or a foreign cancellation included, is a failed try: revoked, recorded, retried.
     */
    suspend fun onWorker(e: Throwable): Boolean =
        e is VirtualMachineError || !currentCoroutineContext().isActive
}
