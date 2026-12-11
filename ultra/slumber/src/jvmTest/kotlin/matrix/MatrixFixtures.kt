package io.peekandpoke.ultra.slumber.matrix

import io.peekandpoke.ultra.common.model.Redacted
import io.peekandpoke.ultra.datetime.MpInstant
import io.peekandpoke.ultra.datetime.MpLocalDate
import io.peekandpoke.ultra.datetime.MpLocalDateTime
import io.peekandpoke.ultra.datetime.MpLocalTime
import io.peekandpoke.ultra.datetime.MpLocalTimeSlot
import io.peekandpoke.ultra.datetime.MpTimezone
import io.peekandpoke.ultra.datetime.MpZonedDateTime
import io.peekandpoke.ultra.slumber.AwakerException
import io.peekandpoke.ultra.slumber.Polymorphic
import io.peekandpoke.ultra.slumber.SlumbererException
import kotlinx.serialization.SerialName
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.reflect.KClass
import kotlin.reflect.KType
import kotlin.reflect.typeOf
import java.io.Serializable
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.Date
import java.lang.reflect.Array as JavaArray
import kotlinx.datetime.LocalDate as KxLocalDate
import kotlinx.datetime.LocalDateTime as KxLocalDateTime

// Fixtures of the step A characterization matrix (ULTRA-00340). Value classes and sealed children must be
// top-level, so they live here; the rows are in RoundTripMatrixSpec.kt.

/** A container whose payload the matrix compares; lets one comparison see through every fixture below. */
interface MxHasV {
    val v: Any?
}

enum class MxEnum { Alpha, Beta }

/** An enum whose second constant has a body, i.e. compiles to a subclass of the enum (C2). */
enum class MxBodyEnum {
    Plain,
    WithBody {
        override fun label() = "body"
    };

    open fun label() = name
}

object MxObject

data class MxPoint(val x: Int, val y: Int)

/** A class with a no-arg primary constructor that is not a data class. Equal to any other instance. */
class MxNoArg {
    override fun equals(other: Any?) = other is MxNoArg
    override fun hashCode() = 1
    override fun toString() = "MxNoArg"
}

sealed interface MxShape

@SerialName("circle")
data class MxCircle(val r: Int) : MxShape

@JvmInline
value class MxVc(val v: String)

/** The "in data class" column: a generic holder, awoken through its full type. */
data class MxBox<T>(override val v: T) : MxHasV

/** The "default" column: an absent `v` takes the matrix sample of the row named [key]. */
data class MxDefault<T>(val key: String, override val v: T = matrixDefault(key)) : MxHasV

/** The "nullable default" column: as [MxDefault], but `v` is nullable (D1, fixed in F3). */
data class MxNullDefault<T>(val key: String, override val v: T? = matrixDefault(key)) : MxHasV

/** The "under a sealed parent" column: one concrete child per row, its identifier the row name. */
sealed interface MxParent : MxHasV

/** A generic sealed parent: its child is awoken with the parent's type argument (E6, ULTRA-00340 F4). */
sealed interface MxGenericParent<T> : MxHasV

@SerialName("Generic")
data class MxGenericChild<T>(override val v: T) : MxGenericParent<T>

/** A generic child of a NON-generic parent: its T cannot be bound, the parent's awaker refuses (decision 10). */
sealed interface MxUnbindableParent

@SerialName("Unbindable")
data class MxUnbindableChild<T>(val v: T) : MxUnbindableParent

@SerialName("Boolean") data class MxBooleanChild(override val v: Boolean) : MxParent
@SerialName("Byte") data class MxByteChild(override val v: Byte) : MxParent
@SerialName("Short") data class MxShortChild(override val v: Short) : MxParent
@SerialName("Int") data class MxIntChild(override val v: Int) : MxParent
@SerialName("Long") data class MxLongChild(override val v: Long) : MxParent
@SerialName("Float") data class MxFloatChild(override val v: Float) : MxParent
@SerialName("Double") data class MxDoubleChild(override val v: Double) : MxParent
@SerialName("Char") data class MxCharChild(override val v: Char) : MxParent
@SerialName("String") data class MxStringChild(override val v: String) : MxParent
@SerialName("Number") data class MxNumberChild(override val v: Number) : MxParent
@SerialName("Any") data class MxAnyChild(override val v: Any) : MxParent
@SerialName("Serializable") data class MxSerializableChild(override val v: Serializable) : MxParent
@SerialName("Unit") data class MxUnitChild(override val v: Unit) : MxParent
@SerialName("JsonElement") data class MxJsonElementChild(override val v: JsonElement) : MxParent
@SerialName("JsonObject") data class MxJsonObjectChild(override val v: JsonObject) : MxParent
@SerialName("JsonArray") data class MxJsonArrayChild(override val v: JsonArray) : MxParent
@SerialName("JsonPrimitive") data class MxJsonPrimitiveChild(override val v: JsonPrimitive) : MxParent
@SerialName("JsonNull") data class MxJsonNullChild(override val v: JsonNull) : MxParent
@SerialName("List") data class MxListChild(override val v: List<Int>) : MxParent
@SerialName("Iterable") data class MxIterableChild(override val v: Iterable<Int>) : MxParent
@SerialName("Set") data class MxSetChild(override val v: Set<String>) : MxParent
@SerialName("Map") data class MxMapChild(override val v: Map<String, Int>) : MxParent
@SerialName("Array") data class MxArrayChild(override val v: Array<String>) : MxParent
@SerialName("BooleanArray") data class MxBooleanArrayChild(override val v: BooleanArray) : MxParent
@SerialName("ByteArray") data class MxByteArrayChild(override val v: ByteArray) : MxParent
@SerialName("CharArray") data class MxCharArrayChild(override val v: CharArray) : MxParent
@SerialName("ShortArray") data class MxShortArrayChild(override val v: ShortArray) : MxParent
@SerialName("IntArray") data class MxIntArrayChild(override val v: IntArray) : MxParent
@SerialName("LongArray") data class MxLongArrayChild(override val v: LongArray) : MxParent
@SerialName("FloatArray") data class MxFloatArrayChild(override val v: FloatArray) : MxParent
@SerialName("DoubleArray") data class MxDoubleArrayChild(override val v: DoubleArray) : MxParent
@SerialName("Enum") data class MxEnumChild(override val v: MxEnum) : MxParent
@SerialName("EnumWithBody") data class MxBodyEnumChild(override val v: MxBodyEnum) : MxParent
@SerialName("Object") data class MxObjectChild(override val v: MxObject) : MxParent
@SerialName("DataClass") data class MxPointChild(override val v: MxPoint) : MxParent
@SerialName("NoArgClass") data class MxNoArgChild(override val v: MxNoArg) : MxParent
@SerialName("SealedParent") data class MxShapeChild(override val v: MxShape) : MxParent
@SerialName("ValueClass") data class MxVcChild(override val v: MxVc) : MxParent
@SerialName("Redacted") data class MxRedactedChild(override val v: Redacted<String>) : MxParent
@SerialName("j.u.Date") data class MxDateChild(override val v: Date) : MxParent
@SerialName("j.t.LocalDate") data class MxJtLocalDateChild(override val v: LocalDate) : MxParent
@SerialName("j.t.LocalDateTime") data class MxJtLocalDateTimeChild(override val v: LocalDateTime) : MxParent
@SerialName("j.t.LocalTime") data class MxJtLocalTimeChild(override val v: LocalTime) : MxParent
@SerialName("j.t.Instant") data class MxJtInstantChild(override val v: Instant) : MxParent
@SerialName("j.t.ZonedDateTime") data class MxJtZonedDateTimeChild(override val v: ZonedDateTime) : MxParent
@SerialName("j.t.ZoneId") data class MxJtZoneIdChild(override val v: ZoneId) : MxParent
@SerialName("j.t.ZoneOffset") data class MxJtZoneOffsetChild(override val v: ZoneOffset) : MxParent
@SerialName("kx.LocalDate") data class MxKxLocalDateChild(override val v: KxLocalDate) : MxParent
@SerialName("kx.LocalDateTime") data class MxKxLocalDateTimeChild(override val v: KxLocalDateTime) : MxParent
@SerialName("MpInstant") data class MxMpInstantChild(override val v: MpInstant) : MxParent
@SerialName("MpLocalDate") data class MxMpLocalDateChild(override val v: MpLocalDate) : MxParent
@SerialName("MpLocalDateTime") data class MxMpLocalDateTimeChild(override val v: MpLocalDateTime) : MxParent
@SerialName("MpLocalTime") data class MxMpLocalTimeChild(override val v: MpLocalTime) : MxParent
@SerialName("MpLocalTimeSlot") data class MxMpLocalTimeSlotChild(override val v: MpLocalTimeSlot) : MxParent
@SerialName("MpZonedDateTime") data class MxMpZonedDateTimeChild(override val v: MpZonedDateTime) : MxParent
@SerialName("MpTimezone") data class MxMpTimezoneChild(override val v: MpTimezone) : MxParent

// The matrix model //////////////////////////////////////////////////////////////////////////////////////////

/** One expected or observed outcome: a value, or a throwable of exactly this class. */
sealed interface Res {
    data class Is(val value: Any?) : Res
    data class Throws(val type: KClass<out Throwable>) : Res
}

/** Maps the value of an [Res.Is]; a throw stays a throw. */
fun Res.map(block: (Any?) -> Any?): Res = when (this) {
    is Res.Is -> Res.Is(block(value))
    else -> this
}

/** Marks [Cell.awakeInput] as "the expected slumbered value". */
data object FromSlumber

/** Marks an awoken value as "the row's sample itself". */
data object SameAsValue

/** What slumbering the input gives, and what awaking [awakeInput] gives. */
data class Cell(val slumber: Res, val awake: Res, val awakeInput: Any? = FromSlumber)

/** A clean round trip: the input slumbers to [slumbered], which awakes to [awoken]. */
fun rt(slumbered: Any?, awoken: Any? = SameAsValue) = Cell(Res.Is(slumbered), Res.Is(awoken))

/** Slumbering gives [slumbered]; awaking it throws [type]. */
fun awakeThrows(slumbered: Any?, type: KClass<out Throwable>) = Cell(Res.Is(slumbered), Res.Throws(type))

/** The columns of the matrix. [ids] marks a finding that holds for every row of the column. */
enum class Dim(val label: String, val ids: String = "") {
    Root("non-null"),
    Nullable("nullable"),
    NullIntoNullable("null as nullable"),
    NullIntoNonNull("null as non-null"),
    Default("default"),
    NullableDefault("nullable default"),
    InList("in List"),
    InMapValue("in Map value"),
    AsMapKey("as Map key"),
    InDataClass("in data class"),
    UnderSealed("under sealed parent"),
}

/**
 * A per-row deviation from the composed expectation of [dim], marked with finding [ids]: a [fixed] cell, or a
 * [transform] of the composed one. With neither, the pin only marks the cell.
 */
class Pin(val dim: Dim, val ids: String, val fixed: Cell? = null, val transform: ((Cell) -> Cell)? = null)

/** Marks the cell in column [dim] with [ids]; the composed expectation holds. */
fun mark(dim: Dim, ids: String) = Pin(dim, ids)

/** Replaces the cell in column [dim] with [cell]. */
fun pin(dim: Dim, ids: String, cell: Cell) = Pin(dim, ids, fixed = cell)

/** In column [dim] slumbering throws [type]; awaking the composed slumbered value still gives the composed result. */
fun slumberThrows(dim: Dim, ids: String, type: KClass<out Throwable>) = Pin(dim, ids) { composed ->
    Cell(
        slumber = Res.Throws(type),
        awake = composed.awake,
        awakeInput = when (composed.awakeInput) {
            FromSlumber -> (composed.slumber as Res.Is).value
            else -> composed.awakeInput
        },
    )
}

/** The plan of one cell: slumber [input] as [type], then awake [Cell.awakeInput] as [type]. */
class Plan(val type: KType, val input: Any?, val expected: Cell)

/** One builtin type of the matrix. Build with [mxRow]. */
class MatrixRow(
    val name: String,
    val value: Any?,
    val base: Cell,
    val types: Map<Dim, KType>,
    val child: (Any?) -> MxParent,
    val ids: String,
    val pins: List<Pin>,
) {
    /** The finding ids of a cell: the row's, the column's and the pin's. */
    fun idsOf(dim: Dim): String = listOf(ids, dim.ids, pins.filter { it.dim == dim }.joinToString(",") { it.ids })
        .filter { it.isNotBlank() }
        .joinToString(",")

    /** The plan of the cell in column [dim]; a [Pin] replaces or transforms the composed expectation. */
    fun plan(dim: Dim): Plan {
        val (input, composed) = compose(dim)
        val pin = pins.firstOrNull { it.dim == dim && (it.fixed != null || it.transform != null) }
        val expected = pin?.fixed ?: pin?.transform?.invoke(composed()) ?: composed()

        return Plan(type = types.getValue(dim), input = input, expected = expected)
    }

    private fun Cell.wrap(slumberSide: (Any?) -> Any?, awakeSide: (Any?) -> Any?) = Cell(
        slumber = slumber.map(slumberSide),
        awake = awake.map(awakeSide),
        awakeInput = if (awakeInput == FromSlumber) FromSlumber else slumberSide(awakeInput),
    )

    /** The input of column [dim], and its expectation composed from [base]; lazy, as a pin may replace it. */
    private fun compose(dim: Dim): Pair<Any?, () -> Cell> = when (dim) {
        Dim.Root, Dim.Nullable -> value to { base }

        Dim.NullIntoNullable -> null to { Cell(Res.Is(null), Res.Is(null), awakeInput = null) }

        Dim.NullIntoNonNull -> null to {
            Cell(Res.Throws(SlumbererException::class), Res.Throws(AwakerException::class), awakeInput = null)
        }

        Dim.Default -> MxDefault(name, value) to {
            Cell(
                slumber = base.slumber.map { mapOf("key" to name, "v" to it) },
                awake = Res.Is(MxDefault(name, value)),
                awakeInput = mapOf("key" to name),
            )
        }

        Dim.NullableDefault -> MxNullDefault(name, value) to {
            Cell(
                slumber = base.slumber.map { mapOf("key" to name, "v" to it) },
                // An absent key takes the default (decision 9, F3; was null, D1).
                awake = Res.Is(MxNullDefault(name, value)),
                awakeInput = mapOf("key" to name),
            )
        }

        Dim.InList -> listOf(value) to { base.wrap({ listOf(it) }, { listOf(it) }) }

        Dim.InMapValue -> mapOf("k" to value) to { base.wrap({ mapOf("k" to it) }, { mapOf("k" to it) }) }

        // A scalar key is written as its text (P4A-2, F5).
        Dim.AsMapKey -> mapOf(value to "k") to { base.wrap({ mapOf(keyText(it) to "k") }, { mapOf(it to "k") }) }

        Dim.InDataClass -> MxBox(value) to { base.wrap({ mapOf("v" to it) }, { MxBox(it) }) }

        Dim.UnderSealed -> child(value) to { base.wrap({ mapOf("v" to it, "_type" to name) }, { child(it) }) }
    }
}

/** The JSON object key a slumbered scalar key is written as. */
private fun keyText(key: Any?): Any? = when (key) {
    is Number, is Boolean, is Char -> key.toString()
    else -> key
}

/** Builds a [MatrixRow] for [T]; [child] is the row's concrete [MxParent] child. */
inline fun <reified T> mxRow(
    name: String,
    value: T,
    base: Cell,
    noinline child: (T) -> MxParent,
    ids: String = "",
    pins: List<Pin> = emptyList(),
): MatrixRow {
    @Suppress("UNCHECKED_CAST")
    val anyChild: (Any?) -> MxParent = { child(it as T) }

    return MatrixRow(
        name = name,
        value = value,
        base = base.copy(awake = base.awake.map { if (it == SameAsValue) value else it }),
        types = mapOf(
            Dim.Root to typeOf<T>(),
            Dim.Nullable to typeOf<T?>(),
            Dim.NullIntoNullable to typeOf<T?>(),
            Dim.NullIntoNonNull to typeOf<T>(),
            Dim.Default to typeOf<MxDefault<T>>(),
            Dim.NullableDefault to typeOf<MxNullDefault<T>>(),
            Dim.InList to typeOf<List<T>>(),
            Dim.InMapValue to typeOf<Map<String, T>>(),
            Dim.AsMapKey to typeOf<Map<T, String>>(),
            Dim.InDataClass to typeOf<MxBox<T>>(),
            Dim.UnderSealed to typeOf<MxParent>(),
        ),
        child = anyChild,
        ids = ids,
        pins = pins,
    )
}

/** Runs [block] and records its value or the class of what it threw, an [Error] included. */
fun attempt(block: () -> Any?): Pair<Res, Throwable?> = try {
    Res.Is(block()) to null
} catch (e: Throwable) {
    Res.Throws(e::class) to e
}

/**
 * A comparable form: arrays become their class name plus elements, matrix containers their class plus
 * payload, collections are normalized element-wise. kotlinx JSON elements are tagged with their class:
 * `JsonObject` equals a plain Map and `JsonArray` a plain List of the same content, so without the tag a codec
 * returning a plain Map or List would pass.
 */
fun normalize(x: Any?): Any? = when {
    x == null -> null
    x is JsonElement -> listOf(x::class.simpleName, x)
    x is MxDefault<*> -> listOf("MxDefault", x.key, normalize(x.v))
    x is MxNullDefault<*> -> listOf("MxNullDefault", x.key, normalize(x.v))
    x is MxHasV -> listOf(x::class.simpleName, normalize(x.v))
    x is Map<*, *> -> x.entries.associate { normalize(it.key) to normalize(it.value) }
    x is Set<*> -> x.map { normalize(it) }.toSet()
    x is List<*> -> x.map { normalize(it) }
    x::class.java.isArray ->
        listOf(x::class.java.name) + (0 until JavaArray.getLength(x)).map { normalize(JavaArray.get(x, it)) }
    else -> x
}

private val matrixSamples: Map<String, Any?> by lazy { matrixRows.associate { it.name to it.value } }

/** The sample of the matrix row named [key]: the default of [MxDefault] and [MxNullDefault]. */
fun <T> matrixDefault(key: String): T {
    @Suppress("UNCHECKED_CAST")
    return matrixSamples.getValue(key) as T
}

// Fixtures of the pins beyond the matrix ////////////////////////////////////////////////////////////////////

/** A sealed parent whose child is a value class (C1). */
sealed interface MxVcParent

@JvmInline
value class MxVcLeaf(val v: String) : MxVcParent

/** A value class over a nullable inner (D2). */
@JvmInline
value class MxVcNullable(val v: String?)

data class MxVcNullableHolder(val x: MxVcNullable?)

/**
 * Plain Kotlin equality, no kotest matcher: kotest's structural diff treats numbers of different types as equal
 * (`42L` and `42.0`, `7.toByte()` and `7`), which would let a changed number type pass. Found by mutant M08.
 */
infix fun Any?.shouldEqualStrictly(expected: Any?) {
    if (this != expected) {
        throw AssertionError("expected <${describe(expected)}> but was <${describe(this)}>")
    }
}

private fun describe(x: Any?): String = when (x) {
    null -> "null"
    is Map<*, *> -> x.entries.joinToString(", ", "{", "}") { "${describe(it.key)}=${describe(it.value)}" }
    is Collection<*> -> x.joinToString(", ", "${x::class.simpleName}[", "]") { describe(it) }
    else -> "$x (${x::class.simpleName})"
}

/** A non-sealed parent that registers only one of its two children (E3). */
abstract class MxOpenParent {
    companion object : Polymorphic.Parent {
        override val childTypes: Set<KClass<*>> get() = setOf(MxRegisteredChild::class)
    }
}

@SerialName("registered")
data class MxRegisteredChild(val n: Int) : MxOpenParent()

@SerialName("unregistered")
data class MxUnregisteredChild(val n: Int) : MxOpenParent()
