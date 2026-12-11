package io.peekandpoke.ultra.slumber.adjudication

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.peekandpoke.ultra.common.slumber.Slumber
import io.peekandpoke.ultra.slumber.AdditionalSerialName
import io.peekandpoke.ultra.slumber.AwakerException
import io.peekandpoke.ultra.slumber.Codec
import io.peekandpoke.ultra.slumber.Polymorphic
import io.peekandpoke.ultra.slumber.SlumbererException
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

abstract class C5Unlisted {
    companion object : Polymorphic.Parent {
        override val defaultType: KClass<*> = C5UnlistedDefault::class
        override val childTypes: Set<KClass<*>> = setOf(C5UnlistedChild::class)
    }
}

data class C5UnlistedChild(val a: Int) : C5Unlisted()

data class C5UnlistedDefault(val b: Int) : C5Unlisted()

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
    companion object : Polymorphic.Parent {
        // Lists the leaf, which the root cannot otherwise see past the abstract, non-sealed Mid.
        override val childTypes: Set<KClass<*>> = setOf(Leaf::class, OpenLeaf::class)
    }

    abstract class Mid(val a: Int) : C5Tree()

    open class OpenMid(val a: Int) : C5Tree()

    data class OpenLeaf(val b: Int) : OpenMid(1)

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
    @Suppress("DEPRECATION")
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

/**
 * Step D of ULTRA-00340, cluster C-5. Each open defect is stated behind a [knownDefect] marker; the fixed ones
 * (batch F4) stay as regression tests, and where a decision chose a refusal the test states that refusal.
 */
class C5PolymorphismSpec : StringSpec({

    val codec = Codec.default

    // Scalar-shaped children are refused on write (decision 12) /////////////////////////////////////////////////

    "P1B-4 P1A-2b P2B-5 P3A-5 P3B-2: an enum child of a sealed interface is refused on write (decision 12)" {
        // Was written as the bare "Red", which the parent's awaker cannot read.
        shouldThrow<SlumbererException> { codec.slumber(C5KeyHolder(C5Color.Red)) }.message shouldEqualStrictly
                "Cannot write root.k: C5Color is an enum under a polymorphic parent; it would be written without a " +
                "discriminator, so it cannot be written"
    }

    "P1B-4 P3A-5: an enum child under a nullable field is refused on write, not silently lost (decision 12)" {
        shouldThrow<SlumbererException> { codec.slumber(C5NullableKeyHolder(C5Color.Red)) }
        codec.slumber(C5NullableKeyHolder(null)) shouldEqualStrictly mapOf("k" to null)
    }

    "P1B-4 C1 P2B-5: a value-class child of a sealed interface is refused on write (decision 12)" {
        // The matrix pins the root case: "A value class child of a sealed parent ... [C1]".
        shouldThrow<SlumbererException> { codec.slumber(C5KeyHolder(C5Id("u1"))) }.message shouldContain
                "C5Id is a value class under a polymorphic parent"
    }

    "P1B-4: a bare scalar stored before is an error under the parent, nullable or not" {
        shouldThrow<AwakerException> { codec.awake(C5KeyHolder::class, mapOf("k" to "Red")) }
        shouldThrow<AwakerException> { codec.awake(C5NullableKeyHolder::class, mapOf("k" to "Red")) }
    }

    "P3B-2c: a sealed child that is also an Iterable round-trips in a field" {
        // Fixed in F5 (decision 46; was a bare list, total and the discriminator gone).
        val holder = C5ThingHolder(C5Page(listOf(1, 2), 40))
        codec.awake(C5ThingHolder::class, codec.slumber(holder)) shouldEqualStrictly holder
    }

    // The discriminator name is resolved the same way on write and read ///////////////////////////////////////

    "E1 P3A-4 P3B-3a: a field typed as a companion-less intermediate under a custom discriminator round-trips" {
        val holder = C5MiddleHolder(C5Root.Leaf("a"))

        codec.awake(C5RootHolder::class, codec.slumber(C5RootHolder(C5Root.Leaf("a")))) shouldEqualStrictly
                C5RootHolder(C5Root.Leaf("a"))

        codec.slumber(holder) shouldEqualStrictly mapOf("m" to mapOf("kind" to C5Root.Leaf::class.qualifiedName, "v" to "a"))
        codec.awake(C5MiddleHolder::class, codec.slumber(holder)) shouldEqualStrictly holder
    }

    "P3B-3b P3A-4: a child of two parents with different discriminators is an error (decision 13)" {
        val message = shouldThrow<IllegalStateException> { codec.slumber(C5PlainSideHolder(C5Both(1))) }.message

        message shouldContain "${C5PlainSide::class.qualifiedName} reads '_type'"
        message shouldContain "${C5KindSide::class.qualifiedName} reads 'kind'"

        // Reading through either parent is refused the same way.
        shouldThrow<IllegalStateException> {
            codec.awake(C5PlainSideHolder::class, mapOf("p" to mapOf("_type" to C5Both::class.qualifiedName, "v" to 1)))
        }
    }

    "P3B-3c: nested Parent companions with different discriminators are an error (decision 13)" {
        val message = shouldThrow<IllegalStateException> { codec.slumber(C5TopHolder(C5Top.Leaf(1))) }.message

        message shouldContain "${C5Top.Mid::class.qualifiedName} reads 'sub'"
        message shouldContain "${C5Top::class.qualifiedName} reads 'kind'"

        // Was two stored shapes for one value: a field wrote {sub}, a root-declared slumber {sub, kind}.
        shouldThrow<IllegalStateException> { codec.slumber(typeOf<C5Top>(), C5Top.Leaf(1)) }
        shouldThrow<IllegalStateException> { codec.awake(C5TopHolder::class, mapOf("t" to mapOf("kind" to "x"))) }
    }

    // Children the parent cannot reach, the parent slumberer //////////////////////////////////////////////////

    "E3 P3A-3 P3B-4a: a leaf the sealed root cannot reach is refused on write, never written with a null identifier" {
        // The matrix pins the unregistered-child case: "An unregistered child is refused on write ... [E3]".
        // getChildren cannot see past the abstract, non-sealed Open, so the root could not read the leaf back.
        shouldThrow<IllegalStateException> { codec.slumber(typeOf<C5Sealed>(), C5Sealed.Leaf(1)) }.message shouldContain
                "cannot be read back through its parent ${C5Sealed::class.qualifiedName}"

        shouldThrow<IllegalStateException> { codec.slumber(C5Sealed.Leaf(1)) }
    }

    "P3A-3 P3B-4a: a leaf under an abstract open intermediate is refused in a field too" {
        shouldThrow<IllegalStateException> { codec.slumber(C5SealedHolder(C5Sealed.Leaf(1))) }

        // Stored before, the leaf's identifier is unknown to the root: a clear error naming the discriminator.
        shouldThrow<AwakerException> {
            codec.awake(C5SealedHolder::class, mapOf("s" to mapOf("x" to 1, "_type" to C5Sealed.Leaf::class.qualifiedName)))
        }.message shouldContain "the discriminator '_type' holds an unknown identifier"
    }

    // Instantiable parents, defaultType, childTypes: errors, never a stack overflow ////////////////////////////

    "E2 P3A-2 P3B-9a: an instance of an instantiable Polymorphic.Parent is refused on write, no overflow" {
        shouldThrow<SlumbererException> { codec.slumber(C5Open(1)) }.message shouldEqualStrictly
                "Cannot write root: C5Open is a polymorphic parent; only its children can be written"

        codec.slumber(typeOf<C5Open>(), C5OpenChild(2)) shouldEqualStrictly
                mapOf("_type" to C5OpenChild::class.qualifiedName, "m" to 2)
    }

    "P3A-7a P3B-9b P3C-5: defaultType equal to the parent is an error when the codec is built (decision 45)" {
        shouldThrow<IllegalStateException> {
            codec.awake(C5SelfDefault::class, mapOf("_type" to "nope"))
        }.message shouldContain "The defaultType ${C5SelfDefault::class.qualifiedName} of"
    }

    "P3A-8a P3B-9c E11: childTypes listing the parent itself is an error when the codec is built" {
        shouldThrow<IllegalStateException> {
            codec.awake(C5SelfListed::class, mapOf("_type" to C5SelfListedChild::class.qualifiedName, "m" to 1))
        }.message shouldContain "which is not a proper subclass of it"
    }

    "P3A-7b P3B-14: a defaultType outside the hierarchy is an error when the codec is built (decision 45)" {
        // Was returned as a C5ForeignDefault through an unchecked cast.
        shouldThrow<IllegalStateException> {
            codec.awake(typeOf<C5ForeignDefault>(), mapOf("s" to "y"))
        }.message shouldContain "The defaultType ${C5Stranger::class.qualifiedName} of"
    }

    "m4 (strict gate round 1): a defaultType that is not among the children is an error when the codec is built" {
        // Was: read as the default, then refused on write.
        shouldThrow<IllegalStateException> {
            codec.awake(typeOf<C5Unlisted>(), mapOf("b" to 1))
        }.message shouldContain "The defaultType ${C5UnlistedDefault::class.qualifiedName} of " +
                "${C5Unlisted::class.qualifiedName} is not among its children"
    }

    // Identifiers, properties and shapes ///////////////////////////////////////////////////////////////////////

    "E4 P3A-6 P3B-6a: two children with the same identifier are an error when the codec is built" {
        // Was: the A document awoke as B.
        shouldThrow<IllegalStateException> {
            codec.awake(C5Dup::class, mapOf("_type" to "x", "n" to 1))
        }.message shouldContain "share the identifier 'x'"
    }

    "E4 P3B-6b: an alias equal to a sibling's primary identifier is an error when the codec is built" {
        shouldThrow<IllegalStateException> {
            codec.awake(C5Alias::class, mapOf("_type" to "A", "n" to 1))
        }.message shouldContain "share the identifier 'A'"
    }

    "E7 P3A-11 P3B-7: a property named like the discriminator is an error when the codec is built (decision 45)" {
        // Was: the qualified class name overwrote the property, Custom(type = "<fqcn>").
        shouldThrow<IllegalStateException> { codec.slumber(C5Shape.Custom("hex", 6)) }.message shouldContain
                "has a property 'type', the name of its discriminator"

        shouldThrow<IllegalStateException> {
            codec.awake(C5Shape::class, mapOf("type" to "hex", "sides" to 6))
        }.message shouldContain "has a property 'type', the name of its discriminator"
    }

    "P1B-5 P2B-12 P3A-9a P3B-5 P3C-4: a non-data sealed child is awakable" {
        val id = C5Plain.Leaf::class.qualifiedName

        codec.slumber(C5Plain.Leaf(1)) shouldEqualStrictly mapOf("_type" to id, "x" to 1)
        // Was a raw IllegalStateException "no known way to awake" (a 500 in funktor-rest).
        (codec.awake(C5Plain::class, mapOf("x" to 1, "_type" to id)) as C5Plain.Leaf).x shouldEqualStrictly 1
    }

    "P3A-9b: a sealed child with only a secondary constructor is refused on write, as outside a hierarchy" {
        // Was written as its identifier alone.
        shouldThrow<IllegalStateException> { codec.slumber(C5Secondary.Leaf(1)) }.message shouldContain
                "There is no known way to slumber"
    }

    "P3B-11: a root slumber declared as a non-final child writes the runtime class" {
        codec.slumber(typeOf<C5Tree.Mid>(), C5Tree.Leaf(2)) shouldEqualStrictly codec.slumber(C5Tree.Leaf(2))
        codec.slumber(C5Tree.Leaf(2)) shouldEqualStrictly mapOf("_type" to C5Tree.Leaf::class.qualifiedName, "b" to 2)
        // A concrete open child declared, a subclass given: the subclass is written, not the declared class.
        codec.slumber(typeOf<C5Tree.OpenMid>(), C5Tree.OpenLeaf(3)) shouldEqualStrictly
                mapOf("_type" to C5Tree.OpenLeaf::class.qualifiedName, "b" to 3)
    }

    "P3B-15: the discriminator is the first key, as kotlinx's streaming decoder wants it" {
        (codec.slumber(C5Root.Leaf("a")) as Map<*, *>).keys.first() shouldEqualStrictly "kind"
        (codec.slumber(typeOf<C5Root>(), C5Root.Leaf("a")) as Map<*, *>).keys.first() shouldEqualStrictly "kind"
    }

    "E9 P3A-12: an unknown identifier names the discriminator in the error, never the value" {
        val e = shouldThrow<AwakerException> {
            codec.awake(C5Root::class, mapOf("kind" to "nope-secret"))
        }

        e.message shouldEqualStrictly "Cannot read root: the discriminator 'kind' holds an unknown identifier " +
                "(known identifiers: '${C5Root.Leaf::class.qualifiedName}')"
        e.message shouldNotContain "nope-secret"
        e.unknownDiscriminator shouldEqualStrictly true
    }

    "P3B-16 P2A-14 P2B-10: a plain object writes its @Slumber.Field properties, as a sealed object does" {
        codec.slumber(C5PlainObject) shouldEqualStrictly mapOf("x" to 1)
        // It still reads back as the singleton.
        codec.awake(C5PlainObject::class, mapOf("x" to 1)) shouldEqualStrictly C5PlainObject

        // The same object under a sealed parent keeps the field too:
        (codec.slumber(C5WithObject.O) as Map<*, *>)["x"] shouldEqualStrictly 1
    }

    // indexedSubClasses ////////////////////////////////////////////////////////////////////////////////////////

    "E10 P3A-10a P3B-12 P3C-3: indexedSubClasses() on a non-companion Parent fails loudly (decision 16)" {
        @Suppress("DEPRECATION")
        shouldThrow<IllegalStateException> { C5TopLevelParent.indexedSubClasses() }.message shouldContain
                "needs a companion object"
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

        children.size shouldEqualStrictly children.distinct().size
        children.toSet() shouldEqualStrictly setOf(
            ParentWithKlassIndex.Sub1.Deeper1::class,
            ParentWithKlassIndex.Sub1.Deeper2::class,
            ParentWithKlassIndex.Sub2::class,
        )
    }

    // Pinned, for a decision or as evidence /////////////////////////////////////////////////////////////////////

    "P3B-13 (decision 2): the discriminator must be a String" {
        // Was coerced through StringAwaker: 1 selected @SerialName("1"), true selected "true".
        val notString = shouldThrow<AwakerException> { codec.awake(C5Num::class, mapOf("_type" to 1)) }
        notString.message shouldEqualStrictly "Cannot read root: the discriminator '_type' must be a String, got Int"
        // It lists no identifier, so it is not marked.
        notString.unknownDiscriminator shouldEqualStrictly false
        shouldThrow<AwakerException> { codec.awake(C5Num::class, mapOf("_type" to true)) }
        codec.awake(C5Num::class, mapOf("_type" to "1")) shouldEqualStrictly C5Num.One()
    }

    "P3B-10 E8 pin (decision 14): a bare @SerialName outside any hierarchy writes a _type nobody reads" {
        codec.slumber(C5User("x")) shouldEqualStrictly mapOf("name" to "x", "_type" to "c5user")
        codec.awake(C5User::class, mapOf("name" to "x")) shouldEqualStrictly C5User("x")
    }

    "P3B-18 pin: 'A' is not an identifier of BaseWithDefaultType (its spec now sends the real one)" {
        PolymorphicParentUtil.getIdentifiersToChildClasses(BaseWithDefaultType::class).keys.contains("A") shouldEqualStrictly
                false
    }
})
