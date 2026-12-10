package io.peekandpoke.ultra.slumber

import kotlin.reflect.KType

/**
 * Base exception for all Slumber serialization/deserialization errors.
 *
 * Never thrown directly; only [AwakerException] and [SlumbererException] are raised. The cause carries the
 * failure underneath, e.g. what a constructor threw.
 *
 * Creating one does not walk the stack, as an optional parameter may catch it as control flow (P1C-4); [Codec]
 * records the stack trace once, when the exception leaves it.
 */
// TODO(scan): extends Throwable, not Exception -- `catch (e: Exception)` around a codec call does not
//  catch it (see funktor/cluster/.../BackgroundJobQueued.kt:36). Decision 18, batch F8.
open class SlumberException(message: String, cause: Throwable? = null) : Throwable(message, cause) {

    /** Does nothing: the trace is recorded once by [Codec], not on every creation. */
    override fun fillInStackTrace(): Throwable = this

    /** Records the current stack as this exception's trace, unless it already has one. */
    internal fun recordStackTraceOnce() {
        if (stackTrace.isEmpty()) {
            // Drop the frames of Thread.getStackTrace and of this method.
            stackTrace = Thread.currentThread().stackTrace.drop(2).toTypedArray()
        }
    }
}

/**
 * Thrown when deserialization fails.
 *
 * The message is one line, `Cannot read <path>: <reason>`. [path] names the failing position (`root.items[3].price`,
 * map keys quoted and capped), [expectedType] the declared type there when known, [reason] what was wrong. None of
 * them quotes the input, which may be a stored secret (ULTRA-00300); it is on [input].
 *
 * [logs] holds the diagnostics collected while awaking (capped); they are not part of the message.
 * [recoverable] is `false` for the redaction placeholder, a constructor that refused its arguments and the depth limit.
 * Slumber no longer reads it: since ULTRA-00340 decision 1 no default or nullable type absorbs any failure.
 */
class AwakerException(
    message: String,
    val logs: List<String>,
    val rootType: KType?,
    val input: Any?,
    val recoverable: Boolean = true,
    val path: String? = null,
    val expectedType: KType? = null,
    val reason: String? = null,
    cause: Throwable? = null,
) : SlumberException(message, cause)

/**
 * Thrown when serialization fails.
 *
 * The message is one line, `Cannot write <path>: <reason>`; [path] and [reason] are its parts.
 */
class SlumbererException(
    message: String,
    val input: Any?,
    val path: String? = null,
    val reason: String? = null,
    cause: Throwable? = null,
) : SlumberException(message, cause)
