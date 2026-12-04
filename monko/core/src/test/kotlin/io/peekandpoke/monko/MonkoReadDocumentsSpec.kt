package io.peekandpoke.monko

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/**
 * How a Monko find reads its documents (ULTRA-00375): one at a time as they arrive, not all first; the wait for the
 * first one timed as the query, a wait for a later one as the iterator; the producer closed on error and cancellation.
 */
class MonkoReadDocumentsSpec : StringSpec() {

    /** One clock step: a measured block with nothing measured inside it takes exactly this long. */
    private val step = 1_000_000L

    private fun entry(): TickingQueryProfiler.Entry {
        val now = AtomicLong(0)

        return TickingQueryProfiler.Entry { now.getAndAdd(step) }
    }

    init {
        "a document is turned into its result before the next one is read" {
            val firstDone = CompletableDeferred<Unit>()

            // The second document is only emitted once the first one has been handled: reading all first never ends
            val documents = flow {
                emit("1")
                firstDone.await()
                emit("2")
            }

            val results = withTimeout(5_000) {
                entry().readDocuments(documents) { it.also { if (it == "1") firstDone.complete(Unit) } }
            }

            results shouldBe listOf("1", "2")
        }

        "the wait for the first document is the query, a wait for a later one the iterator, a buffered one untimed" {
            val entry = entry()
            val gate = CompletableDeferred<Unit>()

            // After the first document the reader has to wait once; the second and third then arrive together
            val documents = flow {
                emit("1")
                gate.await()
                emit("2")
                emit("3")
            }

            // One thread, so which document is already buffered is decided, not raced
            val results = Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { dispatcher ->
                withContext(dispatcher) {
                    withTimeout(5_000) {
                        entry.readDocuments(documents) { it.also { if (it == "1") gate.complete(Unit) } }
                    }
                }
            }

            results shouldBe listOf("1", "2", "3")
            entry.measureQuery.entriesNs shouldBe listOf(step)
            withClue("one wait for the second document; the third was already there") {
                entry.measureIterator.entriesNs shouldBe listOf(step)
            }
            entry.totalNs shouldBe 2 * step
        }

        "a failing read is thrown, and the documents are no longer read" {
            val closed = CompletableDeferred<Unit>()

            val documents = flow {
                try {
                    emit("1")
                    awaitCancellation()
                } finally {
                    closed.complete(Unit)
                }
            }

            val error = shouldThrow<IllegalStateException> {
                withTimeout(5_000) {
                    entry().readDocuments(documents) { error("cannot read $it") }
                }
            }

            error.message shouldBe "cannot read 1"
            closed.isCompleted shouldBe true
        }

        "an error of the database is thrown as it is" {
            val documents = flow {
                emit("1")
                throw IllegalArgumentException("lost connection")
            }

            val error = shouldThrow<IllegalArgumentException> { entry().readDocuments(documents) { it } }

            error.message shouldBe "lost connection"
        }

        "cancelled while reading, the documents are no longer read" {
            val closed = CompletableDeferred<Unit>()
            val firstDone = CompletableDeferred<Unit>()

            val documents = flow {
                try {
                    emit("1")
                    awaitCancellation()
                } finally {
                    closed.complete(Unit)
                }
            }

            coroutineScope {
                val reading = launch { entry().readDocuments(documents) { it.also { firstDone.complete(Unit) } } }

                withTimeout(5_000) { firstDone.await() }
                reading.cancelAndJoin()
            }

            closed.isCompleted shouldBe true
        }
    }
}
