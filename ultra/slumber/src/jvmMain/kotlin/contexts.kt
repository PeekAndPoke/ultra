package io.peekandpoke.ultra.slumber

import io.peekandpoke.ultra.common.TypedAttributes
import java.lang.reflect.InvocationTargetException
import java.math.BigInteger
import kotlin.reflect.KClass
import kotlin.reflect.KFunction
import kotlin.reflect.KParameter
import kotlin.reflect.KType

// The single context implementation of each direction (ULTRA-00340 F2, decision 44: one logical path). One small
// object per step; the path is a parent-linked chain rendered only when an error or a log line needs it (P1C-2).

/** One step of a path: a field, a list index, or a map entry's key or value. */
internal enum class StepKind { FIELD, INDEX, MAP_KEY, MAP_VALUE }

/** A position in the data: the parent position, the step from it, and the number of steps from the root. */
internal class PathNode(val parent: PathNode?, val kind: StepKind, val step: Any?, val depth: Int) {

    companion object {
        /** A map key longer than this is cut in a rendered path. */
        const val MAX_KEY_CHARS = 64

        /** A rendered path longer than this keeps its head and tail only. */
        private const val MAX_PATH_CHARS = 300
        private const val HEAD_CHARS = 100
        private const val TAIL_CHARS = 180

        private val identifier = Regex("[A-Za-z_$][A-Za-z0-9_$]*")

        /** Renders [node] as `root.a[3]["key"]`, every step bounded and escaped. */
        fun render(node: PathNode?): String {
            val steps = ArrayList<String>()
            var cur = node
            while (cur != null) {
                steps.add(cur.rendered())
                cur = cur.parent
            }
            steps.reverse()

            val total = 4 + steps.sumOf { it.length }
            if (total <= MAX_PATH_CHARS) return "root" + steps.joinToString("")

            // Too long: keep the head and the tail, whole steps only.
            val head = StringBuilder("root")
            var i = 0
            while (i < steps.size && head.length + steps[i].length <= HEAD_CHARS) head.append(steps[i++])

            val tail = ArrayList<String>()
            var tailLength = 0
            var j = steps.size - 1
            while (j >= i && tailLength + steps[j].length <= TAIL_CHARS) {
                tail.add(steps[j])
                tailLength += steps[j--].length
            }
            tail.reverse()

            return "$head...(${j - i + 1} more)..." + tail.joinToString("")
        }

        /** A key as it appears in a path: quoted and escaped, cut after [MAX_KEY_CHARS]. Never a structure's text. */
        fun quoteKey(key: Any?): String {
            val text = when (key) {
                null -> return "null"
                is String -> key
                is Number, is Boolean, is Char, is Enum<*> -> key.toString()
                else -> return "<${key::class.simpleName ?: "object"}>"
            }

            val sb = StringBuilder(minOf(text.length, MAX_KEY_CHARS) + 8).append('"')
            cutAt(text, MAX_KEY_CHARS).forEach { c ->
                when {
                    c == '"' -> sb.append("\\\"")
                    c == '\\' -> sb.append("\\\\")
                    c == '\n' -> sb.append("\\n")
                    c == '\r' -> sb.append("\\r")
                    c == '\t' -> sb.append("\\t")
                    isUnsafeChar(c) -> sb.append('?')
                    else -> sb.append(c)
                }
            }
            if (text.length > MAX_KEY_CHARS) sb.append("...")

            return sb.append('"').toString()
        }
    }

    /** This step alone: `.name`, `[3]`, `["key"]` for a map value, `[key "key"]` for a map key. */
    fun rendered(): String = when (kind) {
        StepKind.FIELD -> {
            val name = step.toString()
            if (name.length <= MAX_KEY_CHARS && identifier.matches(name)) ".$name" else "[${quoteKey(name)}]"
        }

        StepKind.INDEX -> "[$step]"
        StepKind.MAP_VALUE -> "[${quoteKey(step)}]"
        StepKind.MAP_KEY -> "[key ${quoteKey(step)}]"
    }
}

/** The diagnostics of one awake call, shared by all of its contexts; at most [MAX_LOGS] lines are kept. */
internal class Diagnostics {

    companion object {
        const val MAX_LOGS = 100
    }

    private val lines = ArrayList<String>()
    private var dropped = 0

    /** Adds the line of [provider], or only counts it once [MAX_LOGS] are kept. */
    fun add(provider: () -> String) {
        if (lines.size < MAX_LOGS) lines.add(provider()) else dropped++
    }

    /** A copy of the kept lines, plus one line naming how many were dropped. */
    fun snapshot(): List<String> = when (dropped) {
        0 -> lines.toList()
        else -> lines.plus("  - ... $dropped more")
    }
}

/** The short name of a type for a message: `List<Int>`, `String?`. */
internal fun KType.shortName(): String {
    val name = (classifier as? KClass<*>)?.simpleName ?: classifier?.toString() ?: "*"
    val args = when (arguments.isEmpty()) {
        true -> ""
        false -> arguments.joinToString(", ", "<", ">") { it.type?.shortName() ?: "*" }
    }

    return name + args + if (isMarkedNullable) "?" else ""
}

/** What [input] is, for a message, without its value: `null`, `String`, `Map`, `List`, `Long`. */
internal fun kindOf(input: Any?): String = when (input) {
    null -> "null"
    is String -> "String"
    is Map<*, *> -> "Map"
    is Iterable<*> -> "List"
    else -> when {
        input::class.java.isArray -> "List"
        else -> input::class.simpleName ?: "object"
    }
}

/** A message part from a throwable's own message: one line, at most 200 characters; `reject` filters it. */
internal fun oneLine(text: String?): String? = text
    ?.lineSequence()?.firstOrNull()
    ?.let { if (it.length > 200) cutAt(it, 200) + "..." else it }

/**
 * True for a character a message must not carry raw: a control (C0, DEL, C1), a format character (bidi marks,
 * embeddings, overrides and isolates, zero-width characters, the BOM) and the line and paragraph separators.
 */
internal fun isUnsafeChar(c: Char): Boolean = when (Character.getType(c).toByte()) {
    Character.CONTROL, Character.FORMAT, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR -> true
    else -> false
}

/** [text] with every [isUnsafeChar] replaced by `?`. */
internal fun safeText(text: String): String = when (text.any(::isUnsafeChar)) {
    true -> text.map { if (isUnsafeChar(it)) '?' else it }.joinToString("")
    false -> text
}

/** [text] cut to at most [max] characters, never between the two halves of a surrogate pair. */
internal fun cutAt(text: String, max: Int): String = when {
    text.length <= max -> text
    text[max - 1].isHighSurrogate() -> text.substring(0, max - 1)
    else -> text.substring(0, max)
}

/** The [Awaker.Context] every [Codec] call uses: path, depth budget and capped diagnostics. */
internal class AwakerContext private constructor(
    override val codec: Codec,
    override val rootType: KType?,
    override val attributes: TypedAttributes,
    override val maxDepth: Int,
    private val node: PathNode?,
    private val diagnostics: Diagnostics,
    private val quiet: Boolean = false,
) : Awaker.Context {

    companion object {
        /** A fresh context at the root of one awake call. */
        fun root(codec: Codec, rootType: KType?): AwakerContext = AwakerContext(
            codec = codec,
            rootType = rootType,
            attributes = codec.attributes,
            maxDepth = codec.config.maxDepth,
            node = null,
            diagnostics = Diagnostics(),
        )
    }

    /** Why the awaker at this position returned null, if it said so; read by [reject]. */
    internal var note: String? = null

    override val depth: Int get() = node?.depth ?: 0

    override val path: String get() = PathNode.render(node)

    override val logs: List<String> get() = diagnostics.snapshot()

    override fun stepInto(step: String): Awaker.Context = child(StepKind.FIELD, step)

    override fun stepIntoIndex(index: Int): Awaker.Context = child(StepKind.INDEX, index)

    override fun stepIntoMapKey(key: Any?): Awaker.Context = child(StepKind.MAP_KEY, key)

    override fun stepIntoMapValue(key: Any?): Awaker.Context = child(StepKind.MAP_VALUE, key)

    override fun log(provider: () -> String) {
        if (!quiet) diagnostics.add { "  - '$path': ${safeText(provider())}" }
    }

    /** This position, with no log lines written below it. */
    fun quiet(): AwakerContext = AwakerContext(codec, rootType, attributes, maxDepth, node, diagnostics, quiet = true)

    override fun reject(
        input: Any?,
        expectedType: KType?,
        reason: String?,
        cause: Throwable?,
        recoverable: Boolean,
    ): Nothing {
        val why = safeText(reason ?: note ?: defaultReason(input, expectedType))
        val where = path

        throw AwakerException(
            message = "Cannot read $where: $why",
            logs = logs,
            rootType = rootType,
            input = input,
            recoverable = recoverable,
            path = where,
            expectedType = expectedType,
            reason = why,
            cause = cause,
        )
    }

    private fun child(kind: StepKind, step: Any?): AwakerContext {
        val next = AwakerContext(
            codec = codec,
            rootType = rootType,
            attributes = attributes,
            maxDepth = maxDepth,
            node = PathNode(node, kind, step, depth + 1),
            diagnostics = diagnostics,
            quiet = quiet,
        )

        if (next.depth > maxDepth) {
            next.reject(input = null, expectedType = null, reason = depthReason(maxDepth), recoverable = false)
        }

        return next
    }
}

/** The [Slumberer.Context] every [Codec] call uses: path and depth budget. */
internal class SlumbererContext private constructor(
    override val codec: Codec,
    override val attributes: TypedAttributes,
    override val maxDepth: Int,
    private val node: PathNode?,
) : Slumberer.Context {

    companion object {
        /** A fresh context at the root of one slumber call. */
        fun root(codec: Codec): SlumbererContext = SlumbererContext(
            codec = codec,
            attributes = codec.attributes,
            maxDepth = codec.config.maxDepth,
            node = null,
        )
    }

    override val depth: Int get() = node?.depth ?: 0

    override val path: String get() = PathNode.render(node)

    override fun stepInto(step: String): Slumberer.Context = child(StepKind.FIELD, step)

    override fun stepIntoIndex(index: Int): Slumberer.Context = child(StepKind.INDEX, index)

    override fun stepIntoMapKey(key: Any?): Slumberer.Context = child(StepKind.MAP_KEY, key)

    override fun stepIntoMapValue(key: Any?): Slumberer.Context = child(StepKind.MAP_VALUE, key)

    private fun child(kind: StepKind, step: Any?): SlumbererContext {
        val next = SlumbererContext(
            codec = codec,
            attributes = attributes,
            maxDepth = maxDepth,
            node = PathNode(node, kind, step, depth + 1),
        )

        if (next.depth > maxDepth) {
            // A cycle in the object graph ends here too (P1A-F1).
            next.reject(input = null, reason = depthReason(maxDepth))
        }

        return next
    }
}

/**
 * True when no container in [data] is enclosed by more than [steps] containers, counted from the current position:
 * `JsonUtil`'s rule (decision 56). Scalars are not counted. Maps, collections and arrays are walked; other
 * iterables are not read.
 */
internal fun fitsDepth(data: Any?, steps: Int): Boolean = when (data) {
    is Map<*, *> -> steps >= 0 && data.values.all { fitsDepth(it, steps - 1) }
    is Collection<*> -> steps >= 0 && data.all { fitsDepth(it, steps - 1) }
    is Array<*> -> steps >= 0 && data.all { fitsDepth(it, steps - 1) }
    else -> true
}

/** The reason an integer beyond the Long range is refused on awake (ULTRA-00340 decision 54). */
internal const val BIG_INTEGER_REASON = "an integer beyond the Long range is not read"

/** True for a [BigInteger] beyond the Long range (decision 54). */
internal fun isBeyondLong(data: Any?): Boolean = data is BigInteger && data.bitLength() > 63

/** A map step on the way to a refused value; an index is an [Int]. */
private class MapValueStep(val key: Any?)

/**
 * Refuses an integer beyond the Long range in [data] with a non-recoverable [AwakerException] at its own path
 * (decision 54). For free-form values (`Any`, `JsonElement`), which are not stepped into; call it after the depth
 * check. One depth-first search carries the path; contexts are built only for a hit.
 */
internal fun Awaker.Context.refuseBigIntegers(data: Any?) {
    val path = ArrayList<Any>()

    if (!findBeyondLong(data, path)) return

    var at: Awaker.Context = this
    path.forEach { step ->
        at = if (step is MapValueStep) at.stepIntoMapValue(step.key) else at.stepIntoIndex(step as Int)
    }

    at.reject(input = null, expectedType = null, reason = BIG_INTEGER_REASON, recoverable = false)
}

/** True when [data] is or holds an integer beyond the Long range; [path] then leads to the first one. */
private fun findBeyondLong(data: Any?, path: MutableList<Any>): Boolean {
    fun visit(step: Any, value: Any?): Boolean {
        path.add(step)
        if (findBeyondLong(value, path)) return true
        path.removeAt(path.size - 1)
        return false
    }

    return when (data) {
        is BigInteger -> isBeyondLong(data)
        is Map<*, *> -> data.entries.any { (key, value) -> visit(MapValueStep(key), value) }
        is Collection<*> -> data.withIndex().any { (index, value) -> visit(index, value) }
        is Array<*> -> data.withIndex().any { (index, value) -> visit(index, value) }
        else -> false
    }
}

/** The reason of the depth limit, in both directions. */
internal fun depthReason(maxDepth: Int) = "nested deeper than $maxDepth levels (SlumberConfig.maxDepth)"

/** The reason when an awaker returned null for [input] and said nothing more. */
internal fun defaultReason(input: Any?, expectedType: KType?): String = when (expectedType) {
    null -> "missing or of the wrong type, got ${kindOf(input)}"
    else -> "expected ${expectedType.shortName()}, got ${kindOf(input)}"
}

/** This position, writing no log lines below it; for a secret's subtree. Other contexts are returned as they are. */
internal fun Awaker.Context.withoutLogs(): Awaker.Context = (this as? AwakerContext)?.quiet() ?: this

/**
 * Leaves [reason] for the [Awaker.Context.reject] of this position, when the awaker returns null: e.g. the missing
 * fields of a data class. Only the built-in context keeps it.
 */
internal fun Awaker.Context.noteReason(reason: String) {
    (this as? AwakerContext)?.note = reason
}

/**
 * Calls [ctor] with [args]; a failure is a non-recoverable [AwakerException] at this path, the failure as its cause
 * (P2A-7, decision 18). A `require`/`check` message is the reason (decision 42); other failures name only their
 * class. A [SlumberException] or a JVM [Error] thrown inside the constructor passes unchanged.
 */
internal fun Awaker.Context.callConstructor(
    ctor: KFunction<*>,
    args: Map<KParameter, Any?>,
    input: Any?,
    expectedType: KType?,
): Any? {
    val failure = try {
        return ctor.callBy(args)
    } catch (e: InvocationTargetException) {
        e.targetException ?: e
    } catch (e: IllegalArgumentException) {
        // Thrown by reflection itself (an argument type mismatch): its message names JVM types, so a fixed reason.
        reject(
            input = input,
            expectedType = expectedType,
            reason = "an argument does not fit its constructor parameter",
            cause = e,
            recoverable = false,
        )
    }

    if (failure is SlumberException || failure is Error) throw failure

    val reason = when (failure) {
        is IllegalArgumentException, is IllegalStateException ->
            oneLine(failure.message) ?: "refused by its constructor (${failure::class.simpleName})"

        else -> "its constructor threw ${failure::class.simpleName}"
    }

    reject(input = input, expectedType = expectedType, reason = reason, cause = failure, recoverable = false)
}
