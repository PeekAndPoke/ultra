package io.peekandpoke.ultra.slumber.adjudication

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.peekandpoke.ultra.common.slumber.Slumber
import io.peekandpoke.ultra.reflection.ReifiedKType
import io.peekandpoke.ultra.slumber.AwakerException
import io.peekandpoke.ultra.slumber.Codec
import io.peekandpoke.ultra.slumber.awake
import io.peekandpoke.ultra.slumber.matrix.shouldEqualStrictly
import java.lang.constant.Constable
import java.lang.constant.ConstantDesc
import java.math.BigDecimal
import kotlin.reflect.typeOf

// ULTRA-00340 step D, cluster C-3: a generic data class reads nullability from the declared T, and
// ReifiedKType maps a star projection to non-null Any instead of the upper bound (fixed in ULTRA-00383).

data class C3Box<T>(val v: T)

@Suppress("UNCHECKED_CAST")
data class C3DefaultBox<T>(val v: T = "default" as T)

data class C3Outer(val box: C3Box<String?> = C3Box("default"))

data class C3NumBox<T : Number>(val v: T)

data class C3StarHolder(val box: C3Box<*>)

data class C3NumStarHolder(val box: C3NumBox<*>)

data class C3NullableStarHolder(val box: C3Box<*>?)

@JvmInline
value class C3W<T>(val v: T)

data class C3WStarHolder(val w: C3W<*>?)

data class C3ComparableStarHolder(val c: C2Comparable<*>)

data class C3CharSequenceBox<T : CharSequence>(val v: T)

data class C3MidHolder(val main: C5Tree.Mid? = null)

interface C3Theme

data class C3ThemeHolder(val theme: C3Theme?)

data class C3NullableCharSequence(val v: CharSequence?)

data class C3OptionalCharSequence(val v: CharSequence = "default")

interface C3Payload

data class C3PayloadImpl(val x: Int) : C3Payload

data class C3Env<T : C3Payload>(val p: T?)

data class C3Page<T : C3Payload>(val items: List<T>)

data class C3NumList<T : Number>(val v: List<T>)

object C3ThemeImpl : C3Theme

data class C3ThemeDefault(val t: C3Theme = C3ThemeImpl)

data class C3ThemeStrict(val t: C3Theme)

data class C3ThemeOuter(val x: C3ThemeStrict? = null)

data class C3NullableNum<T : Number>(val v: T?)

@Suppress("UNCHECKED_CAST")
data class C3OptionalNum<T : Number>(val v: T = 1 as T)

open class C3Base<U> {
    @Slumber.Field
    val u: U? = null
}

class C3Sub : C3Base<String>()

/** Step D of ULTRA-00340, cluster C-3. Each test states the correct behaviour behind a [knownDefect] marker. */
class C3GenericNullabilitySpec : StringSpec({

    val codec = Codec.default

    "P1A-4 P2A-1 P7A-2: C3Box<String?> awakes an explicit null" {
        knownDefect("P1A-4", AwakerException::class) {
            codec.awake(typeOf<C3Box<String?>>(), mapOf("v" to null)) shouldEqualStrictly C3Box<String?>(null)
        }
    }

    "P1A-4 P2A-1 P2B-4: the KClass overload (C3Box<Any?>) awakes an explicit null" {
        knownDefect("P1A-4", AwakerException::class) {
            codec.awake(C3Box::class, mapOf("v" to null)) shouldEqualStrictly C3Box(null)
        }
    }

    "P2B-4: Pair<String, Int?> with a null second round-trips" {
        val type = typeOf<Pair<String, Int?>>()
        val pair: Pair<String, Int?> = "a" to null

        codec.slumber(type, pair) shouldEqualStrictly mapOf("first" to "a", "second" to null)

        knownDefect("P2B-4", AwakerException::class) {
            codec.awake(type, codec.slumber(type, pair)) shouldEqualStrictly pair
        }
    }

    "P2B-4: under an optional field the generic null does not turn into the default" {
        knownDefect("P2B-4") {
            codec.awake(C3Outer::class, mapOf("box" to mapOf("v" to null))) shouldEqualStrictly
                    C3Outer(C3Box(null))
        }
    }

    "P7A-2: a stored null in a T field with a default awakes to null, not the default" {
        knownDefect("P7A-2") {
            codec.awake(typeOf<C3DefaultBox<String?>>(), mapOf("v" to null)) shouldEqualStrictly
                    C3DefaultBox<String?>(null)
        }
    }

    "P7A-3a P7B-6 P2A-1: C3Box<*> awakes an explicit null (the bound of T is Any?)" {
        // The ReifiedKType half (P7A-3a) is fixed in ULTRA-00383: T reifies to its bound Any?.
        ReifiedKType(typeOf<C3Box<*>>()).ctorParams2Types.single().second shouldEqualStrictly typeOf<Any?>()

        // What remains is P1A-4: DataClassAwaker reads the declared nullability of T, not the reified type.
        knownDefect("P1A-4", AwakerException::class) {
            codec.awake(typeOf<C3Box<*>>(), mapOf("v" to null)) shouldEqualStrictly C3Box(null)
        }
        knownDefect("P1A-4", AwakerException::class) {
            codec.awake(typeOf<C3StarHolder>(), mapOf("box" to mapOf("v" to null))) shouldEqualStrictly
                    C3StarHolder(C3Box(null))
        }
    }

    "P7A-3b P7C-8 P7B-6: C3NumBox<*> refuses a non-Number with an AwakerException" {
        shouldThrow<AwakerException> { codec.awake(typeOf<C3NumBox<*>>(), mapOf("v" to "x")) }
        shouldThrow<AwakerException> {
            codec.awake(typeOf<C3NumStarHolder>(), mapOf("box" to mapOf("v" to mapOf("a" to 1))))
        }
        // The bound is Number, so a Number still awakes.
        codec.awake(typeOf<C3NumBox<*>>(), mapOf("v" to 1)) shouldEqualStrictly C3NumBox(1)
        // The KClass overload approximates T by its bound (Number) and already refuses cleanly.
        shouldThrow<AwakerException> { codec.awake(C3NumBox::class, mapOf("v" to "x")) }
    }

    "P7A-3c refuted: an inherited property of C3Base<U> reifies to the argument of the subclass" {
        val (_, type) = ReifiedKType(typeOf<C3Sub>()).allPropertiesToTypes.single()

        type.toString() shouldEqualStrictly "kotlin.String?"
    }

    "R1-5 (ULTRA-00383): a nullable holder of C3Box<*> keeps a stored box with a null inside" {
        // Until P1A-4 the inner null is refused and the nullable field silently turns null.
        knownDefect("P1A-4") {
            codec.awake(typeOf<C3NullableStarHolder>(), mapOf("box" to mapOf("v" to null))) shouldEqualStrictly
                    C3NullableStarHolder(C3Box(null))
        }
    }

    "R1-5 (ULTRA-00383): a null stored for a nullable value class W<*>? awakes to null, not W(null)" {
        knownDefect("D2") {
            codec.awake(typeOf<C3WStarHolder>(), mapOf("w" to null)) shouldEqualStrictly C3WStarHolder(null)
        }
    }

    "R1-1 (ULTRA-00383): a star-projected type whose bound has no codec of its own round-trips" {
        val holder = C3ComparableStarHolder(C2Comparable("x"))
        val stored = codec.slumber(typeOf<C3ComparableStarHolder>(), holder)

        stored shouldEqualStrictly mapOf("c" to mapOf("v" to "x"))
        codec.awake(typeOf<C3ComparableStarHolder>(), stored) shouldEqualStrictly holder

        codec.awake(typeOf<C3CharSequenceBox<*>>(), mapOf("v" to "x")) shouldEqualStrictly C3CharSequenceBox("x")
    }

    "R1-1 (ULTRA-00383): a value that is not an instance of the bound is refused" {
        shouldThrow<AwakerException> {
            codec.awake(typeOf<C3ComparableStarHolder>(), mapOf("c" to mapOf("v" to mapOf("a" to 1))))
        }
        shouldThrow<AwakerException> {
            codec.awake(typeOf<C3CharSequenceBox<*>>(), mapOf("v" to 1))
        }
    }

    "R2-1 (ULTRA-00383): an abstract class or plain interface without a codec still fails loudly" {
        shouldThrow<IllegalStateException> {
            codec.awake(typeOf<C3MidHolder>(), mapOf("main" to mapOf("a" to 1)))
        }
        shouldThrow<IllegalStateException> {
            codec.awake(typeOf<C3ThemeHolder>(), mapOf("theme" to mapOf("x" to 1)))
        }
    }

    "R2-2 (ULTRA-00383): a present value that is not an instance is refused in a nullable or optional slot" {
        shouldThrow<AwakerException> { codec.awake(typeOf<C3NullableCharSequence>(), mapOf("v" to 1)) }
        shouldThrow<AwakerException> { codec.awake(typeOf<C3OptionalCharSequence>(), mapOf("v" to 1)) }
        shouldThrow<AwakerException> { codec.awake(typeOf<CharSequence?>(), 1) }
        // An absent or null value still takes the null or the default.
        codec.awake(typeOf<C3NullableCharSequence>(), mapOf("v" to null)) shouldEqualStrictly C3NullableCharSequence(null)
        codec.awake(typeOf<C3OptionalCharSequence>(), emptyMap<String, Any>()) shouldEqualStrictly
                C3OptionalCharSequence()
    }

    "R2-5 (ULTRA-00383): at the top level a non-instance is refused and a null is refused only when non-null" {
        shouldThrow<AwakerException> { codec.awake(typeOf<CharSequence>(), 1) }
        shouldThrow<AwakerException> { codec.awake(typeOf<CharSequence>(), null) }
        codec.awake(typeOf<CharSequence?>(), null) shouldEqualStrictly null
        codec.awake(typeOf<CharSequence>(), "a") shouldEqualStrictly "a"
    }

    "R3-1 (ULTRA-00383, decision 49): a stored null under a bound without a codec reads as null" {
        codec.awake(typeOf<C3Env<*>>(), mapOf("p" to null)) shouldEqualStrictly C3Env(null)
        codec.awake(typeOf<C3Page<*>>(), mapOf("items" to emptyList<Any>())) shouldEqualStrictly
                C3Page<C3PayloadImpl>(emptyList())
    }

    "R3-1 (ULTRA-00383, decision 49): a present value under a bound without a codec fails loudly" {
        shouldThrow<IllegalStateException> { codec.awake(typeOf<C3Env<*>>(), mapOf("p" to mapOf("x" to 1))) }
        shouldThrow<IllegalStateException> {
            codec.awake(typeOf<C3Page<*>>(), mapOf("items" to listOf(mapOf("x" to 1))))
        }
        // A non-null slot keeps the NonNull error for a null.
        shouldThrow<AwakerException> {
            codec.awake(typeOf<C3Page<*>>(), mapOf("items" to listOf(null)))
        }
    }

    "R3-2 (ULTRA-00383): a star-projected element type refuses a value that is not of its bound" {
        shouldThrow<AwakerException> { codec.awake(typeOf<C3NumList<*>>(), mapOf("v" to listOf("x"))) }
    }

    "R3-4 (ULTRA-00383): Constable reads a scalar; ConstantDesc is sealed and never reaches the fallback" {
        codec.awake(typeOf<Constable>(), "x") shouldEqualStrictly "x"
        shouldThrow<AwakerException> { codec.awake(typeOf<Constable>(), listOf(1)) }

        // Pinned: the polymorphic branch claims the sealed ConstantDesc and finds no discriminator.
        ConstantDesc::class.isSealed shouldEqualStrictly true
        shouldThrow<AwakerException> { codec.awake(typeOf<ConstantDesc>(), "x") }
    }

    "R3-5 (ULTRA-00383): a concrete class implementing Comparable does not get the instance check" {
        shouldThrow<IllegalStateException> { codec.awake(typeOf<BigDecimal>(), BigDecimal.ONE) }
    }

    "R3-5 (ULTRA-00383): a list element or map value that is not an instance is refused" {
        shouldThrow<AwakerException> { codec.awake(typeOf<List<CharSequence>>(), listOf(1)) }
        shouldThrow<AwakerException> { codec.awake(typeOf<Map<String, CharSequence>>(), mapOf("a" to 1)) }
        codec.awake(typeOf<List<CharSequence>>(), listOf("a")) shouldEqualStrictly listOf("a")
        codec.awake(typeOf<Map<String, CharSequence>>(), mapOf("a" to "b")) shouldEqualStrictly mapOf("a" to "b")
    }

    "M5 (ULTRA-00383): a stored null for a non-null field of a type without a codec is refused, also under an optional" {
        // Today: the NonNull error is recoverable, so the default or the optional ancestor's null is taken.
        knownDefect("decision 1") {
            shouldThrow<AwakerException> { codec.awake(typeOf<C3ThemeDefault>(), mapOf("t" to null)) }
        }
        knownDefect("decision 1") {
            shouldThrow<AwakerException> { codec.awake(typeOf<C3ThemeOuter>(), mapOf("x" to mapOf("t" to null))) }
        }
    }

    "M5 (ULTRA-00383): a value not of a concrete-codec bound is refused in a nullable or optional field" {
        // Today: the optional or nullable path reads the bound's awaker unwrapped, which returns null for "x".
        knownDefect("decision 1") {
            shouldThrow<AwakerException> { codec.awake(typeOf<C3NullableNum<*>>(), mapOf("v" to "x")) }
        }
        knownDefect("decision 1") {
            shouldThrow<AwakerException> { codec.awake(typeOf<C3OptionalNum<*>>(), mapOf("v" to "x")) }
        }
    }
})
