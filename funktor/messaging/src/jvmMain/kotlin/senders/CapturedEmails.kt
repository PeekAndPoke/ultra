package io.peekandpoke.funktor.messaging.senders

import io.peekandpoke.funktor.messaging.Email
import kotlinx.coroutines.CompletableDeferred
import java.util.concurrent.atomic.AtomicInteger

/**
 * Everything the app "sent" while running in test mode — the oracle for email-driven tests.
 *
 * In test mode `funktorMessaging` swaps the app's provider for a [CapturingEmailSender] writing here,
 * so a test can assert that a mail was sent AT ALL, to whom, and — the part that matters — follow the
 * token inside it, exactly as a user clicking the link would. Nothing registers a sender for this; it
 * is simply what test mode does.
 *
 * The persisted copy of a mail cannot serve as that oracle: `EmailStoring.withAnonymizedContent`,
 * which every auth mail uses, strips every link before storing. That is the right thing to keep in a
 * database and useless as a test oracle, so capture happens at the sender, before storage and before
 * any provider is involved.
 *
 * **This class must never gain a constructor dependency.** That is what keeps it a GLOBAL singleton:
 * kontainer demotes a singleton to `SemiDynamic` — one instance per kontainer, i.e. per request — as
 * soon as it transitively injects a dynamic service. Holding the state here rather than on the sender
 * is precisely what makes the sender's own scope irrelevant: however many sender instances get built,
 * they all write to this one object, which is the one a test can reach.
 */
class CapturedEmails {

    companion object {
        /**
         * Drop-oldest bound, so a suite that never calls [clear] cannot accumulate without limit.
         *
         * Not a licence to enable capture in a long-lived process: what this retains is full mail
         * bodies, which for auth mail means live password-reset tokens sitting in heap — precisely
         * the material `EmailStoring.withAnonymizedContent` scrubs before anything is persisted.
         */
        const val MAX_CAPTURED: Int = 1000
    }

    private val lock = Any()
    private val mails = ArrayDeque<Email>()
    private var counter = 0

    /** Open while null; sends wait on it while set (see [parkSends]). */
    private var gate: CompletableDeferred<Unit>? = null
    private val waiting = AtomicInteger(0)

    /** Recipients whose sends fail, and whether by a throw; see [failSendsTo]. */
    private val failing = mutableMapOf<String, Boolean>()

    /** How many sends are waiting for [releaseSends] right now. */
    val parkedSends: Int get() = waiting.get()

    /**
     * Holds every send until [releaseSends]: a request that answers while its mail is parked did not wait for the
     * mail, which is how a test proves a send is off the request path (ULTRA-00391).
     */
    fun parkSends() {
        synchronized(lock) {
            if (gate == null) gate = CompletableDeferred()
        }
    }

    /** Lets the parked sends, and every later one, through. */
    fun releaseSends() {
        synchronized(lock) {
            gate?.complete(Unit)
            gate = null
        }
    }

    /**
     * Makes every send to one of [addresses] fail, as a provider would: nothing is recorded, the result is failed, or
     * with [throwing] the send throws. Until [stopFailingSends] or [clear].
     */
    fun failSendsTo(vararg addresses: String, throwing: Boolean = false) {
        synchronized(lock) { addresses.forEach { failing[it] = throwing } }
    }

    /** Lets every send through again. */
    fun stopFailingSends() {
        synchronized(lock) { failing.clear() }
    }

    /** How a send of [email] is to fail: null when it is not, else whether by a throw; see [failSendsTo]. */
    internal fun failureFor(email: Email): Boolean? = synchronized(lock) {
        (email.destination.toAddresses + email.destination.ccAddresses + email.destination.bccAddresses)
            .firstNotNullOfOrNull { failing[it] }
    }

    /** Returns at once unless sends are parked; then waits for [releaseSends]. */
    internal suspend fun awaitRelease() {
        val parked = synchronized(lock) { gate } ?: return

        waiting.incrementAndGet()
        try {
            parked.await()
        } finally {
            waiting.decrementAndGet()
        }
    }

    /** Snapshot of the captured mails, oldest first. */
    val captured: List<Email> get() = synchronized(lock) { mails.toList() }

    /**
      * Records [email] and returns its sequence number. Called from whatever thread ktor is handling
      * a request on, so the counter lives under the same lock as the deque.
      */
    fun record(email: Email): Int = synchronized(lock) {
        mails.addLast(email)
        while (mails.size > MAX_CAPTURED) {
            mails.removeFirst()
        }
        ++counter
    }

    /** Forgets everything. One instance is shared by a whole spec, so call this before asserting. */
    fun clear() {
        synchronized(lock) {
            mails.clear()
            failing.clear()
        }
    }

    /** All captured mails with [address] among their to/cc/bcc recipients, oldest first. */
    fun capturedTo(address: String): List<Email> = captured.filter {
        address in (it.destination.toAddresses + it.destination.ccAddresses + it.destination.bccAddresses)
    }

    /** The most recently captured mail to [address], or `null` if there is none. */
    fun lastTo(address: String): Email? = capturedTo(address).lastOrNull()
}
