package io.peekandpoke.funktor.auth.emails

import io.ktor.server.application.Application
import io.peekandpoke.funktor.auth.AuthSystem
import io.peekandpoke.funktor.auth.provider.EmailAndPasswordAuth
import io.peekandpoke.funktor.core.lifecycle.AppLifeCycleHooks
import io.peekandpoke.funktor.core.lifecycle.AppStartFindings
import io.peekandpoke.funktor.messaging.api.EmailResult
import kotlinx.serialization.SerialName
import java.security.MessageDigest

/**
 * One auth mail, sent by the background jobs worker instead of inside the request (ULTRA-00391).
 *
 * Carries no secret: the worker issues any token itself, so no raw token is stored in the queue or the job archive.
 * Ids are plain strings, for the job codec.
 */
sealed class AuthMailJob {
    /** The realm the mail belongs to. */
    abstract val realm: String

    /** What the logs call this mail, and whom it is for; never an address. */
    abstract fun describe(): String

    /**
     * The key under which one job of this mail waits in the queue, so repeating a request does not grow it
     * (ULTRA-00391); a running or retrying job no longer holds it. Null queues every job. A digest of the exact data:
     * a short hash would let two addresses share a key, and one drop the other's mail.
     */
    abstract fun waitingKey(): String?

    companion object {
        /** SHA-256 over the length-prefixed [parts]: no two different part lists give the same input. */
        internal fun digestOf(vararg parts: String): String {
            val input = parts.joinToString(separator = "") { "${it.length}:$it" }

            return MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
        }
    }

    /** The activation mail of a pending account; [marker] and [resends] are the slot the request reserved. */
    @SerialName("activation")
    data class Activation(override val realm: String, val user: String, val marker: String, val resends: Int) :
        AuthMailJob() {
        override fun describe() = "'Account Activation' email for user $user"

        /** None: the request reserved a slot for exactly this job, and the worker sends only the newest. */
        override fun waitingKey(): String? = null
    }

    /** The notice to the owner of an active account that someone signed up with its address. */
    @SerialName("sign-up-attempt")
    data class SignUpAttemptNotice(override val realm: String, val user: String) : AuthMailJob() {
        override fun describe() = "'Sign-up attempt' email for user $user"

        override fun waitingKey() = digestOf("sign-up-attempt", realm, user)
    }

    /** A password recovery asked for [address], known or not: the worker resolves the account. */
    @SerialName("password-recovery")
    data class PasswordRecovery(override val realm: String, val address: String) : AuthMailJob() {
        override fun describe() = "'Password Recovery' email in realm $realm"

        override fun waitingKey() = digestOf("password-recovery", realm, address)
    }

    /** The notice that the password of [user] changed. */
    @SerialName("password-changed")
    data class PasswordChanged(override val realm: String, val user: String) : AuthMailJob() {
        override fun describe() = "'Password Changed' email for user $user"

        override fun waitingKey() = digestOf("password-changed", realm, user)
    }
}

/** Sends one [AuthMailJob]: resolves the account, issues any token, renders and sends. */
fun interface AuthMailPerformer {

    /** Sends [job]: null when there is nothing to send (the account is gone or moved on); may also throw. */
    suspend fun perform(job: AuthMailJob): EmailResult?
}

/**
 * A queued auth mail for a realm without an email-and-password provider: a misconfiguration, or a node that does not
 * know the realm yet. Its own type, so the worker's log line, which names only the class, names the reason.
 */
class AuthMailRealmUnknownException(message: String) : IllegalStateException(message)

/** The [AuthMailPerformer] of funktor-auth: hands each job to the email-and-password provider of its realm. */
class AuthMailSender(
    authSystem: Lazy<AuthSystem>,
) : AuthMailPerformer {

    private val authSystem by authSystem

    override suspend fun perform(job: AuthMailJob): EmailResult? {
        val realm = authSystem.realms.firstOrNull { it.id.value == job.realm }
        val provider = realm?.providers?.filterIsInstance<EmailAndPasswordAuth>()?.firstOrNull()

        // A misconfiguration, or a node that does not know the realm yet: fail the try, so the job is retried and
        // ends archived as failed, not as done
        if (realm == null || provider == null) {
            throw AuthMailRealmUnknownException(
                "Cannot send the ${job.describe()}: no email-and-password provider in realm ${job.realm}"
            )
        }

        return provider.performMail(realm = realm, job = job)
    }
}

/**
 * Where auth mails are queued. funktor-all backs it with funktor-cluster background jobs; funktor-auth cannot, as
 * funktor-cluster depends on funktor-auth through funktor-inspect.
 */
fun interface AuthMailQueue {

    companion object {
        /** Nothing configured: refused at start by [AuthMailQueueStartCheck]. */
        val Unconfigured = AuthMailQueue { error("No AuthMailQueue is configured, so auth mails cannot be sent") }
    }

    /** Queues [job]; it is sent off the request path. */
    suspend fun enqueue(job: AuthMailJob)
}

/** True when a realm has an [EmailAndPasswordAuth] provider: only those send auth mails. */
fun AuthSystem.sendsAuthMails(): Boolean =
    realms.any { realm -> realm.providers.any { it is EmailAndPasswordAuth } }

/** Refuses to start without an [AuthMailQueue] when a realm sends auth mails (ULTRA-00391). */
class AuthMailQueueStartCheck(
    private val queue: AuthMailQueue,
    authSystem: Lazy<AuthSystem>,
    private val findings: AppStartFindings,
) : AppLifeCycleHooks.OnAppStarting {

    private val authSystem by authSystem

    companion object {
        /** The source of the findings. */
        const val SOURCE = "Auth"

        /** No queue. */
        const val NO_QUEUE: String =
            "funktor auth sends its mails through an AuthMailQueue, and none is configured, so no auth mail could " +
                    "be sent. funktor-all configures one on funktor-cluster background jobs; an app that wires " +
                    "funktorAuth by hand registers its own."
    }

    override val executionOrder = AppLifeCycleHooks.ExecutionOrder.StartChecks

    override suspend fun onAppStarting(application: Application) = check()

    internal fun check() {
        if (queue === AuthMailQueue.Unconfigured && authSystem.sendsAuthMails()) findings.error(SOURCE, NO_QUEUE)
    }
}
