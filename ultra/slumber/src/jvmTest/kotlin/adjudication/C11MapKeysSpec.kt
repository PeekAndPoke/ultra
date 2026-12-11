package io.peekandpoke.ultra.slumber.adjudication

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.peekandpoke.ultra.common.TypedAttributes
import io.peekandpoke.ultra.datetime.MpLocalTime
import io.peekandpoke.ultra.slumber.Awaker
import io.peekandpoke.ultra.slumber.AwakerException
import io.peekandpoke.ultra.slumber.Codec
import io.peekandpoke.ultra.slumber.SlumberConfig
import io.peekandpoke.ultra.slumber.SlumberModule
import io.peekandpoke.ultra.slumber.Slumberer
import io.peekandpoke.ultra.slumber.SlumbererException
import io.peekandpoke.ultra.slumber.JsonUtil.toJsonElement
import io.peekandpoke.ultra.slumber.awake
import io.peekandpoke.ultra.slumber.matrix.shouldEqualStrictly
import io.peekandpoke.ultra.slumber.slumber
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.LocalTime
import kotlin.reflect.KType
import kotlin.reflect.typeOf

// ULTRA-00340 step D, cluster C-11: map keys.

data class C11Point(val x: Int)

data class C11Stats(
    val perYear: Map<Int, Int>,
    val perId: Map<Long, String>,
    val flags: Map<Boolean, String>,
    val initials: Map<Char, String>,
)

/**
 * Step D of ULTRA-00340, cluster C-11. The REST (`SlumberRestCodec.serialize`) and Monko (`Document(slumbered)` through
 * the driver's codec registry) legs were probed once outside this module and deleted; see the ledger.
 */
/** An app codec that writes and reads an MpLocalTime as the digits "HHMM", text only. */
object C11HhMmModule : SlumberModule {
    private val hhmm = Regex("[0-9]{4}")

    private val awaker = object : Awaker {
        override fun awake(data: Any?, context: Awaker.Context): Any? = (data as? String)
            ?.takeIf { hhmm.matches(it) }
            ?.let { MpLocalTime.of(it.take(2).toInt(), it.drop(2).toInt(), 0, 0) }
    }

    private val slumberer = object : Slumberer {
        override fun slumber(data: Any?, context: Slumberer.Context): Any? =
            (data as? MpLocalTime)?.let { "%02d%02d".format(it.hour, it.minute) }
    }

    override fun getAwaker(type: KType, attributes: TypedAttributes): Awaker? =
        awaker.takeIf { type.classifier == MpLocalTime::class }

    override fun getSlumberer(type: KType, attributes: TypedAttributes): Slumberer? =
        slumberer.takeIf { type.classifier == MpLocalTime::class }
}

@JvmInline
value class C11Time(val time: MpLocalTime)

@JvmInline
value class C11Slot(val time: C11Time)

@JvmInline
value class C11Opening(val time: LocalTime)

/** A time key whose `init` has a bug: ten o'clock throws a NullPointerException. */
@JvmInline
value class C11Buggy(val time: MpLocalTime) {
    init {
        if (time.hour == 10) throw NullPointerException("unlucky")
    }
}

class C11MapKeysSpec : StringSpec({

    val codec = Codec.default

    val stats = C11Stats(
        perYear = mapOf(2026 to 1),
        perId = mapOf(9L to "nine"),
        flags = mapOf(true to "yes"),
        initials = mapOf('a' to "alpha"),
    )

    "P4A-2 P4B-2 P6A-1 P6B-1 P7B-3: a slumbered map with non-String scalar keys renders as JSON" {
        // Fixed in F5: scalar keys are written as their text (was their runtime type, which JSON refused).
        codec.slumber(stats).toJsonElement() shouldEqualStrictly JsonObject(
            mapOf(
                "perYear" to JsonObject(mapOf("2026" to JsonPrimitive(1))),
                "perId" to JsonObject(mapOf("9" to JsonPrimitive("nine"))),
                "flags" to JsonObject(mapOf("true" to JsonPrimitive("yes"))),
                "initials" to JsonObject(mapOf("a" to JsonPrimitive("alpha"))),
            )
        )
        codec.awake(typeOf<C11Stats>(), codec.slumber(stats)) shouldEqualStrictly stats
    }

    "P4A-2 P7B-3: the string-keyed shape the REST read side accepts awakes" {
        // The direction that works: what a kotlinx client sends, and what any JSON store holds.
        codec.awake(
            typeOf<C11Stats>(),
            mapOf(
                "perYear" to mapOf("2026" to 1),
                "perId" to mapOf("9" to "nine"),
                "flags" to mapOf("true" to "yes"),
                "initials" to mapOf("a" to "alpha"),
            ),
        ) shouldEqualStrictly stats
    }

    "P6A-1 pin: a null map key fails in JsonUtil with an IllegalArgumentException (F2; was a raw NPE)" {
        shouldThrow<IllegalArgumentException> { mapOf(null to "a").toJsonElement() }.message shouldEqualStrictly
                "Cannot convert a map key of type null to a JSON object key"
    }

    "P6A-1 decision 46: a null map key is refused on write" {
        shouldThrow<SlumbererException> {
            codec.slumber(typeOf<Map<String?, Int>>(), mapOf(null to 1))
        }.message shouldEqualStrictly
                "Cannot write root[key null]: a map key must not be null"
    }

    "P4B-2 decision 20: a key that writes as a map or a list is refused on write, naming its type" {
        shouldThrow<SlumbererException> { codec.slumber(mapOf(C11Point(1) to "a")) }.message shouldEqualStrictly
                "Cannot write root[key <C11Point>]: a key of type C11Point must write as a string, a number or a Boolean"
        shouldThrow<SlumbererException> { codec.slumber(mapOf(listOf(1) to "a")) }
    }

    "decision 40 (a): Double and Float keys read NaN and the infinities, as they are written" {
        val doubles = mapOf(Double.NaN to 1, Double.POSITIVE_INFINITY to 2, Double.NEGATIVE_INFINITY to 3, 1.5 to 4)
        val floats = mapOf(Float.NaN to 1, Float.POSITIVE_INFINITY to 2, Float.NEGATIVE_INFINITY to 3)

        codec.slumber(typeOf<Map<Double, Int>>(), doubles) shouldEqualStrictly
                mapOf("NaN" to 1, "Infinity" to 2, "-Infinity" to 3, "1.5" to 4)
        codec.awake(typeOf<Map<Double, Int>>(), codec.slumber(typeOf<Map<Double, Int>>(), doubles)) shouldEqualStrictly
                doubles
        codec.awake(typeOf<Map<Float, Int>>(), codec.slumber(typeOf<Map<Float, Int>>(), floats)) shouldEqualStrictly
                floats
        // Values read the text too since decision 59.
        codec.awake(typeOf<Map<String, Double>>(), mapOf("a" to "-Infinity")) shouldEqualStrictly
                mapOf("a" to Double.NEGATIVE_INFINITY)
    }

    "decision 58: MpLocalTime and LocalTime keys read the integer text they are written as, only as keys" {
        val mp = mapOf(MpLocalTime.of(10, 20, 30, 123) to "a", MpLocalTime.of(0, 0, 0, 0) to "b")
        val jt = mapOf(LocalTime.of(10, 20, 30) to "a", LocalTime.MIDNIGHT to "b")

        codec.slumber(typeOf<Map<MpLocalTime, String>>(), mp) shouldEqualStrictly mapOf("37230123" to "a", "0" to "b")
        codec.slumber(typeOf<Map<LocalTime, String>>(), jt) shouldEqualStrictly mapOf("37230" to "a", "0" to "b")

        codec.awake(typeOf<Map<MpLocalTime, String>>(), mapOf("37230123" to "a", "0" to "b")) shouldEqualStrictly mp
        codec.awake(typeOf<Map<LocalTime, String>>(), mapOf("37230" to "a", "0" to "b")) shouldEqualStrictly jt

        // Only the text they write: no sign, no leading zero, no padding, no fraction; and never as a value.
        listOf("037230", "+37230", "-1", " 37230", "37230.0", "1e3", "").forEach { text ->
            shouldThrow<AwakerException> { codec.awake(typeOf<Map<LocalTime, String>>(), mapOf(text to "a")) }
            shouldThrow<AwakerException> { codec.awake(typeOf<Map<MpLocalTime, String>>(), mapOf(text to "a")) }
        }
        shouldThrow<AwakerException> { codec.awake(typeOf<LocalTime>(), "37230") }

        // A value class over a time key, at any depth, reads the same text.
        val wrapped = mapOf(C11Slot(C11Time(MpLocalTime.of(10, 20, 30, 123))) to "a")
        val written = codec.slumber(typeOf<Map<C11Slot, String>>(), wrapped)
        written shouldEqualStrictly mapOf("37230123" to "a")
        codec.awake(typeOf<Map<C11Slot, String>>(), written) shouldEqualStrictly wrapped
        codec.awake(typeOf<Map<C11Opening, String>>(), mapOf("37230" to "b")) shouldEqualStrictly
                mapOf(C11Opening(LocalTime.of(10, 20, 30)) to "b")

        // An app codec that reads the digits as text gets the text when it refuses the number (strict round 5).
        val app = Codec(SlumberConfig.default.prependModules(C11HhMmModule))
        val opening = mapOf(MpLocalTime.of(10, 30, 0, 0) to "open")
        val appWritten = app.slumber(typeOf<Map<MpLocalTime, String>>(), opening)
        appWritten shouldEqualStrictly mapOf("1030" to "open")
        app.awake(typeOf<Map<MpLocalTime, String>>(), appWritten) shouldEqualStrictly opening
        shouldThrow<AwakerException> { app.awake(typeOf<Map<MpLocalTime, String>>(), mapOf("37230123" to "x")) }
        shouldThrow<AwakerException> { codec.awake(typeOf<MpLocalTime>(), "37230123") }
    }

    "a time key whose constructor throws is not retried as text: the failure keeps its constructor marker" {
        val error = shouldThrow<AwakerException> {
            codec.awake(typeOf<Map<C11Buggy, String>>(), mapOf("37230123" to "a"))
        }

        error.constructorFailure shouldEqualStrictly true
        (error.cause is NullPointerException) shouldEqualStrictly true
    }
})
