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

        /** What a body 400 says when a polymorphic discriminator is missing or names no known type. */
        private const val UNKNOWN_DISCRIMINATOR = "the type discriminator is missing or unknown"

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
     * [awake]s a REQUEST BODY: a client's bad value is a [CouldNotConvertException] (a 400), a server bug stays a 500.
     *
     * Slumber refuses with an [AwakerException]; the arms below, in order:
     * - [AwakerException.constructorFailure] whose cause is not an [IllegalArgumentException] or
     *   [IllegalStateException]: a constructor's bug. The cause is rethrown, a 500 (ULTRA-00053).
     * - a path through a map: [MAP_FAILURE], with a fresh cause, as the path holds a raw key.
     * - a cause that is an [IllegalArgumentException] or [IllegalStateException]: [REJECTED_VALUE_REASON] for the
     *   client, the text for the log.
     * - [AwakerException.unknownDiscriminator]: [UNKNOWN_DISCRIMINATOR] for the client, as Slumber's line lists the
     *   known identifiers, which may be class names.
     * - anything else: Slumber's one line, a path and fixed words.
     *
     * The answer never shows a value, a package or the input; the log and a superuser's trace keep the cause.
     *
     * The rethrown cause reaches `ApiStatusPages` bare: a constructor throwing a `NotFoundException` or a
     * `HasClientMessage` is answered as such. Known residual: a constructor failure inside a `Redacted` loses its
     * marker, as the redacted rejection carries no cause (P2C-4), so it is a 400 with Slumber's line.
     */
    private fun awakeBody(asType: KType, data: Any?): Any? {
        try {
            return awake(asType, data)
        } catch (e: AwakerException) {
            // An IllegalArgumentException or IllegalStateException cause is a refused value: a constructor's
            // `require`/`check`, reflection's argument mismatch in `callConstructor`, or CollectionAwaker's sink
            // refusing an element. CollectionAwaker and MapAwaker also refuse client data with a ClassCastException
            // or NullPointerException cause, so the cause type alone does not tell a server bug: the marker does.
            val cause = e.cause
            val refused = cause is IllegalArgumentException || cause is IllegalStateException

            // A constructor that threw anything else is a bug in the server's code, not the client's value.
            if (e.constructorFailure && !refused && cause != null) {
                throw cause
            }

            // A path through a map holds a raw key: the answer and the log say fixed words, the cause is a fresh
            // exception without it. Wins over the arms below, whose log line would show the path.
            if (e.isThroughMap()) {
                throw bodyRejected(asType, MAP_FAILURE, IllegalArgumentException(MAP_FAILURE))
            }

            // The reason may quote the caller's value: the log keeps it, the answer says fixed words (ULTRA-00053).
            if (refused) {
                throw bodyRejected(asType, e.reason ?: e.safeAwakerMessage(), e, clientReason = REJECTED_VALUE_REASON)
            }

            if (e.unknownDiscriminator) {
                throw bodyRejected(asType, e.safeAwakerMessage(), e, clientReason = UNKNOWN_DISCRIMINATOR)
            }

            // Otherwise Slumber's one line: a path and fixed words, never the input (ULTRA-00300). The cause keeps
            // the diagnostics for the log and a superuser's trace.
            throw bodyRejected(asType, e.safeAwakerMessage(), e)
        } catch (e: Throwable) {
            // For a custom awaker that lets a constructor's InvocationTargetException out; Slumber's own do not.
            val rejected = e.rejectedValueCause() ?: throw e

            // An app's `require` text may interpolate the caller's value, so it goes to the log and the superuser's
            // trace only; the answer says why in fixed words (ULTRA-00053 round 1, reopens ULTRA-00292 NIT 1.6).
            throw bodyRejected(asType, rejected.message, rejected, clientReason = REJECTED_VALUE_REASON)
        }
    }

    /** The first line of Slumber's message, `Cannot read <path>: <reason>`, capped. */
    private fun AwakerException.safeAwakerMessage(): String = message.orEmpty().lineSequence().first().take(300)

    /**
     * True when the failing path went through a map: Slumber quotes a map's raw key there (`["key"]`,
     * `[key "key"]`). An unusual field name is quoted the same way and counts too. The message is read only without
     * a path, as its reason may hold anything.
     */
    private fun AwakerException.isThroughMap(): Boolean =
        (path ?: message.orEmpty()).let { "[\"" in it || "[key \"" in it }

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

    /**
     * Walks the cause chain for a constructor-thrown `require`/`check` failure wrapped in an
     * [InvocationTargetException]: the fallback for a custom awaker that calls a constructor itself.
     */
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
