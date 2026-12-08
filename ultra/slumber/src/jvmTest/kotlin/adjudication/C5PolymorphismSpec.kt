package io.peekandpoke.ultra.slumber.adjudication

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.throwables.shouldThrowAny
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.string.shouldContain
import io.peekandpoke.ultra.common.slumber.Slumber
import io.peekandpoke.ultra.slumber.AdditionalSerialName
import io.peekandpoke.ultra.slumber.AwakerException
import io.peekandpoke.ultra.slumber.Codec
import io.peekandpoke.ultra.slumber.Polymorphic
import io.peekandpoke.ultra.slumber.awake
import io.peekandpoke.ultra.slumber.builtin.polymorphism.BaseWithDefaultType
import io.peekandpoke.ultra.slumber.builtin.polymorphism.ParentWithKlassIndex
import io.peekandpoke.ultra.slumber.builtin.polymorphism.PolymorphicParentUtil
import io.peekandpoke.ultra.slumber.indexedSubClasses
import io.peekandpoke.ultra.slumber.matrix.shouldEqualStrictly
import io.peekandpoke.ultra.slumber.slumber
import kotlinx.serialization.SerialName
import kotlin.reflect.KClass
import kotlin.reflect.typeOf

// ULTRA-00340 step D, cluster C-5: polymorphism.

// Scalar-shaped children (P1B-4) //////////////////////////////////////////////////////////////////////////////

sealed interface C5Key

enum class C5Color : C5Key { Red }

@JvmInline
value class C5Id(val v: String) : C5Key

data class C5KeyHolder(val k: C5Key)

data class C5NullableKeyHolder(val k: C5Key?)

sealed class C5Thing

data class C5Page(val items: List<Int>, val total: Int) : C5Thing(), Iterable<Int> by items

data class C5ThingHolder(val t: C5Thing)

// Discriminator name (E1) /////////////////////////////////////////////////////////////////////////////////////

sealed class C5Root {
    companion object : Polymorphic.Parent {
        override val discriminator = "kind"
        override val childTypes: Set<KClass<*>> = emptySet()
    }

    sealed class Middle : C5Root()

    data class Leaf(val v: String) : Middle()
}

data class C5RootHolder(val r: C5Root)

data class C5MiddleHolder(val m: C5Root.Middle)

sealed interface C5PlainSide

sealed interface C5KindSide {
    companion object : Polymorphic.Parent {
        override val discriminator = "kind"
        override val childTypes: Set<KClass<*>> = emptySet()
    }
}

data class C5Both(val v: Int) : C5PlainSide, C5KindSide

data class C5PlainSideHolder(val p: C5PlainSide)

sealed class C5Top {
    companion object : Polymorphic.Parent {
        override val discriminator = "kind"
        override val childTypes: Set<KClass<*>> = emptySet()
    }

    sealed class Mid : C5Top() {
        companion object : Polymorphic.Parent {
            override val discriminator = "sub"
            override val childTypes: Set<KClass<*>> = emptySet()
        }
    }

    data class Leaf(val v: Int) : Mid()
}

data class C5TopHolder(val t: C5Top)

// Parent slumberer, open parents, defaultType (E2, E3) ////////////////////////////////////////////////////////

sealed class C5Sealed {
    abstract class Open : C5Sealed()

    data class Leaf(val x: Int) : Open()
}

data class C5SealedHolder(val s: C5Sealed)

open class C5Open(val n: Int = 0) {
    companion object : Polymorphic.Parent {
        override val childTypes: Set<KClass<*>> = setOf(C5OpenChild::class)
    }
}

data class C5OpenChild(val m: Int) : C5Open()

open class C5SelfDefault {
    companion object : Polymorphic.Parent {
        override val defaultType: KClass<*> = C5SelfDefault::class
        override val childTypes: Set<KClass<*>> = setOf(C5SelfDefaultChild::class)
    }
}

data class C5SelfDefaultChild(val m: Int) : C5SelfDefault()

open class C5SelfListed {
    companion object : Polymorphic.Parent {
        override val childTypes: Set<KClass<*>> = setOf(C5SelfListed::class, C5SelfListedChild::class)
    }
}

data class C5SelfListedChild(val m: Int) : C5SelfListed()

data class C5Stranger(val s: String)

sealed class C5ForeignDefault {
    companion object : Polymorphic.Parent {
        override val defaultType: KClass<*> = C5Stranger::class
        override val childTypes: Set<KClass<*>> = emptySet()
    }

    data class A(val a: Int) : C5ForeignDefault()
}

// Identifiers, properties, shapes (E4, E7, P3B-5, P3B-11) /////////////////////////////////////////////////////

sealed class C5Dup {
    @SerialName("x")
    data class A(val n: Int) : C5Dup()

    @SerialName("x")
    data class B(val n: Int) : C5Dup()
}

sealed class C5Alias {
    @SerialName("A")
    data class A(val n: Int) : C5Alias()

    @SerialName("B")
    @AdditionalSerialName("A")
    data class B(val n: Int) : C5Alias()
}

sealed class C5Shape {
    companion object : Polymorphic.Parent {
        override val discriminator = "type"
        override val childTypes: Set<KClass<*>> = emptySet()
    }

    data class Custom(val type: String, val sides: Int) : C5Shape()
}

sealed class C5Plain {
    class Leaf(val x: Int) : C5Plain()
}

sealed class C5Secondary {
    class Leaf : C5Secondary {
        val x: Int

        constructor(x: Int) : super() {
            this.x = x
        }
    }
}

sealed class C5Tree {
    abstract class Mid(val a: Int) : C5Tree()

    data class Leaf(val b: Int) : Mid(1)
}

sealed class C5Num {
    @SerialName("1")
    data class One(val a: Int = 0) : C5Num()

    @SerialName("true")
    data class Yes(val a: Int = 0) : C5Num()
}

@SerialName("c5user")
data class C5User(val name: String)

object C5PlainObject {
    @Slumber.Field
    val x = 1
}

sealed class C5WithObject {
    object O : C5WithObject() {
        @Slumber.Field
        val x = 1
    }
}

// indexedSubClasses (E10) /////////////////////////////////////////////////////////////////////////////////////

object C5TopLevelParent : Polymorphic.Parent {
    override val childTypes: Set<KClass<*>> get() = indexedSubClasses()
}

open class C5Flaky {
    companion object : Polymorphic.Parent {
        var calls = 0

        // The first resolution sees an empty child set, as after a swallowed indexedSubClasses() failure.
        override val childTypes: Set<KClass<*>>
            get() = if (calls++ == 0) emptySet() else setOf(C5FlakyChild::class)
    }
}

data class C5FlakyChild(val n: Int) : C5Flaky()

/** Step D of ULTRA-00340, cluster C-5. Each test states the correct behaviour behind a [knownDefect] marker. */
class C5PolymorphismSpec : StringSpec({

    val codec = Codec.default

    // Scalar-shaped children lose the discriminator ///////////////////////////////////////////////////////////

    "P1B-4 P1A-2b P2B-5 P3A-5 P3B-2: an enum child of a sealed interface round-trips in a field" {
        knownDefect("P1B-4", AwakerException::class) {
            codec.awake(C5KeyHolder::class, codec.slumber(C5KeyHolder(C5Color.Red))) shouldEqualStrictly
                    C5KeyHolder(C5Color.Red)
        }

        // Today:
        codec.slumber(C5KeyHolder(C5Color.Red)) shouldEqualStrictly mapOf("k" to "Red")
    }

    "P1B-4 P3A-5: an enum child under a nullable field is not silently lost" {
        knownDefect("P1B-4") {
            codec.awake(C5NullableKeyHolder::class, codec.slumber(C5NullableKeyHolder(C5Color.Red))) shouldEqualStrictly
                    C5NullableKeyHolder(C5Color.Red)
        }
    }

    "P1B-4 C1 P2B-5: a value-class child of a sealed interface round-trips in a field" {
        // The matrix pins the root case: "A value class child of a sealed parent ... [C1]".
        knownDefect("P1B-4/C1", AwakerException::class) {
            codec.awake(C5KeyHolder::class, codec.slumber(C5KeyHolder(C5Id("u1")))) shouldEqualStrictly
                    C5KeyHolder(C5Id("u1"))
        }

        // Today:
        codec.slumber(C5KeyHolder(C5Id("u1"))) shouldEqualStrictly mapOf("k" to "u1")
    }

    "P3B-2c: a sealed child that is also an Iterable round-trips in a field" {
        knownDefect("P3B-2", AwakerException::class) {
            val holder = C5ThingHolder(C5Page(listOf(1, 2), 40))
            codec.awake(C5ThingHolder::class, codec.slumber(holder)) shouldEqualStrictly holder
        }

        // Today: written as a bare list: total and the discriminator are both gone.
        codec.slumber(C5ThingHolder(C5Page(listOf(1, 2), 40))) shouldEqualStrictly mapOf("t" to listOf(1, 2))
    }

    // The discriminator name is resolved differently on write and read ///////////////////////////////////////

    "E1 P3A-4 P3B-3a: a field typed as a companion-less intermediate under a custom discriminator round-trips" {
        val holder = C5MiddleHolder(C5Root.Leaf("a"))
        // Through the root it works; through Middle the awaker looks for "_type" while "kind" was written.
        codec.awake(C5RootHolder::class, codec.slumber(C5RootHolder(C5Root.Leaf("a")))) shouldEqualStrictly
                C5RootHolder(C5Root.Leaf("a"))

        knownDefect("E1/P3B-3", AwakerException::class) {
            codec.awake(C5MiddleHolder::class, codec.slumber(holder)) shouldEqualStrictly holder
        }
    }

    "P3B-3b P3A-4: a child of two parents, one with a custom discriminator, round-trips through the other" {
        knownDefect("P3B-3", AwakerException::class) {
            codec.awake(C5PlainSideHolder::class, codec.slumber(C5PlainSideHolder(C5Both(1)))) shouldEqualStrictly
                    C5PlainSideHolder(C5Both(1))
        }

        // Today:
        codec.slumber(C5Both(1)) shouldEqualStrictly mapOf("v" to 1, "kind" to C5Both::class.qualifiedName)
    }

    "P3B-3c: nested Parent companions with different discriminators round-trip through the root" {
        val id = C5Top.Leaf::class.qualifiedName

        knownDefect("P3B-3", AwakerException::class) {
            codec.awake(C5TopHolder::class, codec.slumber(C5TopHolder(C5Top.Leaf(1)))) shouldEqualStrictly
                    C5TopHolder(C5Top.Leaf(1))
        }

        // Today: a field writes only the nearest companion's name; a root-declared slumber writes both.
        codec.slumber(C5TopHolder(C5Top.Leaf(1))) shouldEqualStrictly mapOf("t" to mapOf("v" to 1, "sub" to id))
        codec.slumber(typeOf<C5Top>(), C5Top.Leaf(1)) shouldEqualStrictly mapOf("v" to 1, "sub" to id, "kind" to id)
    }

    // The parent slumberer overwrites the identifier with null ///////////////////////////////////////////////

    "E3 P3A-3 P3B-4a: a leaf under an abstract open intermediate keeps its identifier when slumbered as the root" {
        // The matrix pins the unregistered-child case: "An unregistered child slumbered as its parent ... [E3]".
        val id = C5Sealed.Leaf::class.qualifiedName
        codec.slumber(C5Sealed.Leaf(1)) shouldEqualStrictly mapOf("x" to 1, "_type" to id)

        knownDefect("E3/P3B-4") {
            codec.slumber(typeOf<C5Sealed>(), C5Sealed.Leaf(1)) shouldEqualStrictly mapOf("x" to 1, "_type" to id)
        }
    }

    "P3A-3 P3B-4a: a leaf under an abstract open intermediate round-trips through the sealed root" {
        // getChildren does not descend into a non-sealed abstract intermediate, so the leaf is not in the allow-list.
        knownDefect("P3A-3", AwakerException::class) {
            val holder = C5SealedHolder(C5Sealed.Leaf(1))
            codec.awake(C5SealedHolder::class, codec.slumber(holder)) shouldEqualStrictly holder
        }
    }

    // Instantiable parents, defaultType, childTypes ////////////////////////////////////////////////////////////

    "E2 P3A-2 P3B-9a: slumbering an instance of an instantiable Polymorphic.Parent does not overflow" {
        knownDefect("E2/P3B-9", StackOverflowError::class) {
            (codec.slumber(C5Open(1)) as Map<*, *>)["n"] shouldEqualStrictly 1
        }
    }

    "P3A-7a P3B-9b P3C-5: defaultType equal to the parent does not overflow on an unknown identifier" {
        knownDefect("P3C-5", StackOverflowError::class) {
            try {
                codec.awake(C5SelfDefault::class, mapOf("_type" to "nope"))
            } catch (_: AwakerException) {
                // a clean refusal is fine
            }
        }
    }

    "P3A-8a P3B-9c E11: childTypes listing the parent itself does not overflow" {
        knownDefect("P3A-8", StackOverflowError::class) {
            codec.awake(C5SelfListed::class, mapOf("_type" to C5SelfListedChild::class.qualifiedName, "m" to 1))
        }
    }

    "P3A-7b P3B-14: a defaultType outside the hierarchy is not returned as the parent" {
        knownDefect("P3B-14") {
            val result: Any? = try {
                codec.awake(typeOf<C5ForeignDefault>(), mapOf("s" to "y"))
            } catch (_: AwakerException) {
                null
            }
            (result is C5Stranger) shouldEqualStrictly false
        }
    }

    // Identifiers, properties and shapes ///////////////////////////////////////////////////////////////////////

    "E4 P3A-6 P3B-6a: two children with the same identifier do not silently swap types" {
        // Today the A document awakes as B.
        knownDefect("E4/P3B-6") {
            val result = runCatching { codec.awake(C5Dup::class, codec.slumber(C5Dup.A(1))) }.getOrNull()
            (result is C5Dup.B) shouldEqualStrictly false
        }
    }

    "E4 P3B-6b: an alias equal to a sibling's primary identifier does not capture the sibling" {
        knownDefect("E4/P3B-6") {
            val result = runCatching { codec.awake(C5Alias::class, codec.slumber(C5Alias.A(1))) }.getOrNull()
            (result is C5Alias.B) shouldEqualStrictly false
        }
    }

    "E7 P3A-11 P3B-7: the discriminator does not silently overwrite a property of the same name" {
        val id = C5Shape.Custom::class.qualifiedName

        knownDefect("E7/P3B-7") {
            // a clean refusal is fine; a successful awake must give the value back
            val result = runCatching { codec.awake(C5Shape::class, codec.slumber(C5Shape.Custom("hex", 6))) }
            if (result.isSuccess) result.getOrNull() shouldEqualStrictly C5Shape.Custom("hex", 6)
        }

        // Today:
        codec.slumber(C5Shape.Custom("hex", 6)) shouldEqualStrictly mapOf("type" to id, "sides" to 6)
    }

    "P1B-5 P2B-12 P3A-9a P3B-5 P3C-4: a non-data sealed child is awakable, or refused on both sides" {
        val id = C5Plain.Leaf::class.qualifiedName

        // Today the awake throws a raw IllegalStateException "no known way to awake", which funktor-rest maps to a 500.
        knownDefect("P3B-5", IllegalStateException::class) {
            try {
                (codec.awake(C5Plain::class, mapOf("x" to 1, "_type" to id)) as C5Plain.Leaf).x shouldEqualStrictly 1
            } catch (_: AwakerException) {
                // a clean refusal is fine
            }
        }

        // Today:
        codec.slumber(C5Plain.Leaf(1)) shouldEqualStrictly mapOf("x" to 1, "_type" to id)
    }

    "P3A-9b: a sealed child with only a secondary constructor does not slumber to its identifier alone" {
        val id = C5Secondary.Leaf::class.qualifiedName

        knownDefect("P3A-9") {
            val result = runCatching { codec.slumber(C5Secondary.Leaf(1)) }.getOrNull()
            (result == mapOf("_type" to id)) shouldEqualStrictly false
        }
    }

    "P3B-11: a root slumber declared as a non-final child writes the runtime class" {
        knownDefect("P3B-11") {
            codec.slumber(typeOf<C5Tree.Mid>(), C5Tree.Leaf(2)) shouldEqualStrictly codec.slumber(C5Tree.Leaf(2))
        }
    }

    "P3B-15: the discriminator is the first key, as kotlinx's streaming decoder wants it" {
        knownDefect("P3B-15") {
            (codec.slumber(C5Both(1)) as Map<*, *>).keys.first() shouldEqualStrictly "kind"
        }
    }

    "E9 P3A-12: an unknown identifier names the discriminator in the error" {
        knownDefect("E9/P3A-12") {
            shouldThrow<AwakerException> {
                codec.awake(C5Root::class, mapOf("kind" to "nope"))
            }.message shouldContain "kind"
        }
    }

    "P3B-16 P2A-14 P2B-10: a plain object writes its @Slumber.Field properties, as a sealed object does" {
        knownDefect("P3B-16") {
            codec.slumber(C5PlainObject) shouldEqualStrictly mapOf("x" to 1)
        }

        // Today the same object under a sealed parent keeps the field:
        (codec.slumber(C5WithObject.O) as Map<*, *>)["x"] shouldEqualStrictly 1
    }

    // indexedSubClasses ////////////////////////////////////////////////////////////////////////////////////////

    "E10 P3A-10a P3B-12 P3C-3: indexedSubClasses() on a non-companion Parent fails loudly" {
        knownDefect("E10/P3B-12") {
            shouldThrowAny { C5TopLevelParent.indexedSubClasses() }
        }
    }

    "P3C-3 pin: an empty child set seen at first resolution stays for the life of the Lookup" {
        val input = mapOf("_type" to C5FlakyChild::class.qualifiedName, "n" to 1)

        shouldThrow<AwakerException> { codec.awake(C5Flaky::class, input) }
        // childTypes would now return the child, but the awaker built from the empty set is cached
        shouldThrow<AwakerException> { codec.awake(C5Flaky::class, input) }
        C5Flaky.calls shouldEqualStrictly 1
    }

    "E5 P3A-8b: getChildren returns each child once" {
        val children = PolymorphicParentUtil.getChildren(ParentWithKlassIndex::class)

        knownDefect("E5/P3A-8") {
            children.size shouldEqualStrictly children.distinct().size
        }
    }

    // Pinned today, for a decision or as evidence ///////////////////////////////////////////////////////////////

    "P3B-13 pin (decision): the discriminator value is coerced through StringAwaker" {
        codec.awake(C5Num::class, mapOf("_type" to 1)) shouldEqualStrictly C5Num.One()
        codec.awake(C5Num::class, mapOf("_type" to true)) shouldEqualStrictly C5Num.Yes()
    }

    "P3B-10 E8 pin (decision): a bare @SerialName outside any hierarchy writes a _type nobody reads" {
        codec.slumber(C5User("x")) shouldEqualStrictly mapOf("name" to "x", "_type" to "c5user")
        codec.awake(C5User::class, mapOf("name" to "x")) shouldEqualStrictly C5User("x")
    }

    "P3B-18 pin: the spec 'defaultType and _type (BaseWithDefaultType.A)' passes through the default, not the identifier" {
        PolymorphicParentUtil.getIdentifiersToChildClasses(BaseWithDefaultType::class).keys.contains("A") shouldEqualStrictly
                false
    }

    "P3A-7b P3B-14 evidence: the foreign defaultType comes back through an unchecked cast" {
        val result: Any? = codec.awake(typeOf<C5ForeignDefault>(), mapOf("s" to "y"))
        result shouldEqualStrictly C5Stranger("y")
    }
})
