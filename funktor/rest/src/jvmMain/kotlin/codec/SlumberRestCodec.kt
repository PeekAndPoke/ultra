package io.peekandpoke.funktor.rest.codec

import io.peekandpoke.funktor.core.broker.CouldNotConvertException
import io.peekandpoke.ultra.slumber.AwakerException
import io.peekandpoke.ultra.slumber.Codec
import io.peekandpoke.ultra.slumber.JsonUtil.toJsonElement
import io.peekandpoke.ultra.slumber.JsonUtil.unwrap
import io.peekandpoke.ultra.slumber.SlumberConfig
import io.peekandpoke.ultra.slumber.slumber
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import java.lang.reflect.InvocationTargetException
import kotlin.reflect.KClass
import kotlin.reflect.KType
import kotlin.reflect.typeOf

/**
 * Slumber codec for api routes
 */
class SlumberRestCodec(
    config: SlumberConfig,
) : RestCodec, Codec(config) {

    companion object {
        /** What a body 400 says when a constructor's `require`/`check` refused a value; its own text is not shown. */
        const val REJECTED_VALUE_REASON = "a value does not satisfy its type's constraints"

        /** What a body 400 says, and its cause, when the failing path went through a map: the path holds a raw key. */
        private const val MAP_FAILURE = "a value inside a map is missing or of the wrong type"

        /** The offset kotlinx names in a parse error: digits only, the one part of its message kept. */
        private val OFFSET = Regex("""at offset (\d+)""")

        /**
         * Text layer only. Slumber does every bit of the mapping; this turns its plain tree into JSON
         * and back, which is all the Jackson `ObjectMapper` here ever did.
         *
         * Two Jackson settings did not need carrying over. `FAIL_ON_UNKNOWN_PROPERTIES = false` was
         * moot because the body was always read into a `Map<String, Any?>`, which accepts anything —
         * tolerance for unknown fields comes from Slumber's awakers, not from the parser. And
         * `maxStringLength(50_000_000)`, raised to get past Jackson's 20 MB default, has no kotlinx
         * counterpart: kotlinx imposes no such limit, so the ceiling that needed lifting is gone.
         *
         * **One behaviour DID change, deliberately: non-finite doubles now fail.** kotlinx defaults
         * `allowSpecialFloatingPointValues = false`, so a `NaN` or `Infinity` in a response raises
         * rather than being written out. Jackson emitted a bare `NaN`, which is not valid JSON — the
         * browser's `JSON.parse` rejected it, so the old behaviour was also broken, just at the
         * consumer. Failing here is the better half of a bad pair: it happens at the source, names the
         * field, and produces a server-side stack trace instead of an opaque client-side parse error.
         * A `NaN` reaching a response is a division by zero upstream; fix that rather than this.
         */
        private val json = Json

        private val prettyJson = Json { prettyPrint = true }
    }

    private val stringKType: KType = typeOf<String>()
    private val stringKTypeNullable: KType = typeOf<String?>()

    override fun serialize(content: Any?): String? = render(json, slumber(content))

    override fun serializePretty(content: Any?): String? = render(prettyJson, slumber(content))

    override fun serialize(asType: KType, content: Any?): String? = render(json, slumber(asType, content))

    override fun serializePretty(asType: KType, content: Any?): String? =
        render(prettyJson, slumber(asType, content))

    private fun render(with: Json, slumbered: Any?): String = try {
        with.encodeToString(JsonElement.serializer(), slumbered.toJsonElement())
    } catch (e: SerializationException) {
        // kotlinx's own message for this is "Unexpected special floating-point value NaN", which names
        // neither the field nor the fix. Point at both. The offending paths are listed rather than the
        // whole tree so the message stays bounded, and only non-finite doubles are echoed — never
        // arbitrary values, which could be secrets.
        val offenders = findNonFinite(slumbered).take(10)

        if (offenders.isEmpty()) throw e

        throw SerializationException(
            "Response contains non-finite number(s) at: ${offenders.joinToString()}. " +
                    "JSON has no NaN or Infinity, so these cannot be sent. This is a division by zero " +
                    "or an empty-collection average upstream — fix the computation, or map it to null " +
                    "before returning.",
            e,
        )
    }

    /** Paths of every non-finite double in a slumbered tree; empty when there are none. */
    private fun findNonFinite(node: Any?, path: String = "$"): List<String> = when (node) {
        is Double -> if (node.isFinite()) emptyList() else listOf("$path=$node")
        is Float -> if (node.isFinite()) emptyList() else listOf("$path=$node")
        is Map<*, *> -> node.entries.flatMap { (k, v) -> findNonFinite(v, "$path.$k") }
        is Iterable<*> -> node.flatMapIndexed { i, v -> findNonFinite(v, "$path[$i]") }
        else -> emptyList()
    }

    override fun deserialize(asType: KType, content: Any?): Any? {
        return when (content) {
            null -> null
            is String -> when {
                asType == stringKType || asType == stringKTypeNullable -> content

                else -> {
                    // Was `readValue<Map<String, Any?>>`, which assumed the body is a JSON OBJECT and
                    // threw for a top-level array or scalar. Unwrapping any element is strictly more
                    // permissive: Slumber's awaker for `asType` still decides what is acceptable.
                    awakeBody(asType, parseBody(asType, content))
                }
            }

            else -> awakeBody(asType, content)
        }
    }

    /**
     * [awake]s a REQUEST BODY, translating a rejected value into a 400 instead of a 500.
     *
     * Slumber's own rejection, an [AwakerException] (a missing, null or wrong-typed value), becomes a
     * [CouldNotConvertException] whose message is [safeAwakerMessage], the first line of Slumber's message.
     *
     * A `@JvmInline value class` (or any type with an `init { require(...) }`) is constructed
     * reflectively while awaking, so a violated invariant arrives wrapped in an
     * [InvocationTargetException] — which is neither an `AwakerException` (so slumber's
     * [awake] does not handle it) nor a [CouldNotConvertException] (so the status-page mapping
     * would report it as an internal server error and log it as an internal error).
     *
     * The body is CLIENT-supplied, so a rejected value is a client error. This mirrors what
     * `IncomingValueClassConverter` already does on the URI-param path, where the same failure
     * is normalized to a fail-closed 404.
     *
     * Beyond that, deliberately narrow: only a failure thrown from a CONSTRUCTOR
     * ([InvocationTargetException]) whose cause is an [IllegalArgumentException] /
     * [IllegalStateException] — i.e. a `require`/`check` in an `init` block — is translated.
     * Anything else keeps propagating, so a genuine server-side bug still surfaces as a 500. The constructor's own
     * text never reaches the answer, which says [REJECTED_VALUE_REASON] instead.
     */
    private fun awakeBody(asType: KType, data: Any?): Any? {
        try {
            return awake(asType, data)
        } catch (e: AwakerException) {
            // A path through a map holds a raw key: the answer and the log say fixed words, the cause is a fresh
            // exception without it.
            if (e.isThroughMap()) {
                throw bodyRejected(asType, MAP_FAILURE, IllegalArgumentException(MAP_FAILURE))
            }

            // A constructor's `require`/`check` refused the value (Slumber's reason is its text, which may quote the
            // caller's value): the log keeps the text, the answer says fixed words (ULTRA-00053).
            val refused = e.cause
            if (refused is IllegalArgumentException || refused is IllegalStateException) {
                throw bodyRejected(asType, e.reason ?: e.safeAwakerMessage(), e, clientReason = REJECTED_VALUE_REASON)
            }

            // Otherwise Slumber's one line: a path and fixed words, never the input (ULTRA-00300). The cause keeps
            // the diagnostics for the log and a superuser's trace.
            throw bodyRejected(asType, e.safeAwakerMessage(), e)
        } catch (e: Throwable) {
            val rejected = e.rejectedValueCause() ?: throw e

            // An app's `require` text may interpolate the caller's value, so it goes to the log and the superuser's
            // trace only; the answer says why in fixed words (ULTRA-00053 round 1, reopens ULTRA-00292 NIT 1.6).
            throw bodyRejected(asType, rejected.message, rejected, clientReason = REJECTED_VALUE_REASON)
        }
    }

    /** The first line of Slumber's message, `Cannot read <path>: <reason>`, capped. */
    private fun AwakerException.safeAwakerMessage(): String = message.orEmpty().lineSequence().first().take(300)

    /**
     * True when the failing path, or a path in the collected log lines, went through a map: Slumber quotes a map's
     * raw key there (`["key"]`, `[key "key"]`). An unusual field name is quoted the same way and counts too.
     */
    private fun AwakerException.isThroughMap(): Boolean =
        (listOfNotNull(path, message) + logs).any { "[\"" in it || "[key \"" in it }

    /**
     * The body as a plain tree; text that is not JSON is a client error. kotlinx's message quotes the body ("JSON
     * input: ..."), a password with it, so none of its text is kept: the chained cause, which the 400 logs with its
     * trace, says fixed words and at most the offset kotlinx names.
     */
    private fun parseBody(asType: KType, content: String): Any? = try {
        json.parseToJsonElement(content).unwrap()
    } catch (e: SerializationException) {
        val offset = OFFSET.find(e.message.orEmpty())?.groupValues?.get(1)
        val fixed = SerializationException("Malformed JSON" + (offset?.let { " at offset $it" } ?: ""))

        throw bodyRejected(asType, "the body is not valid JSON", fixed)
    }

    /**
     * A rejected body. The message names the full type and [reason], for the log and a superuser's trace. The answer
     * shows the simple type name and [clientReason], which must never carry a value: Slumber's path, or fixed words.
     */
    private fun bodyRejected(
        asType: KType,
        reason: String?,
        cause: Throwable,
        clientReason: String? = reason,
    ): CouldNotConvertException {
        val simpleName = (asType.classifier as? KClass<*>)?.simpleName ?: "the expected type"

        return CouldNotConvertException(
            message = "Could not convert request body to '$asType': $reason",
            cause = cause,
            clientMessage = "Could not convert request body to '$simpleName': $clientReason",
        )
    }

    /** Walks the cause chain for a constructor-thrown `require`/`check` failure. */
    private fun Throwable.rejectedValueCause(): Throwable? {
        var current: Throwable? = this

        while (current != null) {
            val cause = current.cause

            if (current is InvocationTargetException &&
                (cause is IllegalArgumentException || cause is IllegalStateException)
            ) {
                return cause
            }

            current = cause.takeIf { it !== current }
        }

        return null
    }
}
