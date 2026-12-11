package io.peekandpoke.ultra.reflection

import io.kotest.assertions.assertSoftly
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import kotlin.reflect.KClass
import kotlin.reflect.typeOf

open class BaseWithProp {
    open val baseProp: String = "base"
}

data class DerivedWithOwnAndInherited(
    val ownProp: Int,
    override val baseProp: String = "derived",
) : BaseWithProp()

data class StarBox<T>(val value: T, val maybe: T?)

data class StarNumBox<T : Number>(val value: T, val maybe: T?)

data class StarNullableNumBox<T : Number?>(val value: T)

data class StarComparableBox<T : Comparable<T>>(val value: T)

data class StarListBoundBox<A, B : List<A>>(val value: B)

class StarOuter<O> {
    inner class Inner(val outer: O)
}

class StarOuter2<A, B : Number> {
    inner class Middle<C> {
        inner class Inner<D>(val a: A, val b: B, val c: C, val d: D)
    }
}

interface StarMarker

open class StarBaseCls

data class StarTwoBounds<T>(val v: T) where T : StarMarker, T : StarBaseCls

data class StarTwoInterfaceBounds<T>(val v: T) where T : CharSequence, T : Comparable<T>

data class StarMutual<A : Comparable<B>, B : A>(val a: A, val b: B)

class ReifiedKTypeSpec : StringSpec({

    "Reifying a simple class" {

        data class Simple(val value: Int)

        val subject = ReifiedKType(kType<Simple>().type)

        assertSoftly {
            subject.ctorParams2Types[0].first.name shouldBe "value"
            subject.ctorParams2Types[0].second shouldBe TypeRef.Int.type
        }
    }

    "Reifying a class with one generic parameter" {

        data class Generic<T>(val value: T)

        val subject1 =
            ReifiedKType(kType<Generic<Int>>().type)
        val subject2 =
            ReifiedKType(kType<Generic<String>>().type)

        assertSoftly {
            subject1.ctorParams2Types[0].first.name shouldBe "value"
            subject1.ctorParams2Types[0].second shouldBe TypeRef.Int.type

            subject2.ctorParams2Types[0].first.name shouldBe "value"
            subject2.ctorParams2Types[0].second shouldBe TypeRef.String.type
        }
    }

    "Reifying a class with one generic parameter passed through" {

        data class Generic<T>(val value: T)

        val subject1 =
            ReifiedKType(kType<Generic<List<Int>>>().type)

        assertSoftly {
            subject1.ctorParams2Types[0].first.name shouldBe "value"
            subject1.ctorParams2Types[0].second shouldBe TypeRef.Int.list.type
        }
    }

    "Reifying a class with one generic parameter passing another generic class in" {

        data class Inner<X>(val inner: X)

        data class Generic<T>(val value: Inner<T>)

        val subject1 =
            ReifiedKType(kType<Generic<Int>>().type)

        assertSoftly {
            subject1.ctorParams2Types[0].first.name shouldBe "value"
            subject1.ctorParams2Types[0].second shouldBe kType<Inner<Int>>().type
        }
    }

    "allProperties includes inherited properties" {

        val subject = ReifiedKType(kType<DerivedWithOwnAndInherited>().type)

        val names = subject.allProperties.map { it.name }.toSet()

        assertSoftly {
            names.contains("ownProp") shouldBe true
            names.contains("baseProp") shouldBe true
        }
    }

    "allPropertiesToTypes reifies types for all properties including inherited" {

        val subject = ReifiedKType(kType<DerivedWithOwnAndInherited>().type)

        val map = subject.allPropertiesToTypes.associate { (prop, type) -> prop.name to type }

        assertSoftly {
            map["ownProp"] shouldBe typeOf<Int>()
            map["baseProp"] shouldBe typeOf<String>()
        }
    }

    "declaredProperties returns only directly declared properties" {

        val subject = ReifiedKType(kType<DerivedWithOwnAndInherited>().type)

        val names = subject.declaredProperties.map { it.name }.toSet()

        assertSoftly {
            names.contains("ownProp") shouldBe true
            names.contains("baseProp") shouldBe true
        }
    }

    "declaredPropertiesToTypes reifies types for declared properties" {

        val subject = ReifiedKType(kType<DerivedWithOwnAndInherited>().type)

        val map = subject.declaredPropertiesToTypes.associate { (prop, type) -> prop.name to type }

        assertSoftly {
            map["ownProp"] shouldBe typeOf<Int>()
            map["baseProp"] shouldBe typeOf<String>()
        }
    }

    "allProperties with generic class reifies generic type parameters" {

        data class GenericHolder<T>(val held: T, val label: String)

        val subject = ReifiedKType(kType<GenericHolder<Double>>().type)

        val map = subject.allPropertiesToTypes.associate { (prop, type) -> prop.name to type }

        assertSoftly {
            map["held"] shouldBe typeOf<Double>()
            map["label"] shouldBe typeOf<String>()
        }
    }

    "declaredProperties with generic class reifies generic type parameters" {

        data class GenericHolder<T>(val held: T, val label: String)

        val subject = ReifiedKType(kType<GenericHolder<Double>>().type)

        val map = subject.declaredPropertiesToTypes.associate { (prop, type) -> prop.name to type }

        assertSoftly {
            map["held"] shouldBe typeOf<Double>()
            map["label"] shouldBe typeOf<String>()
        }
    }

    "ctorParams2Types is empty when ctor is null" {

        // Thread has no primary constructor (only secondary constructors)
        val subject = ReifiedKType(kType<Thread>().type)

        subject.ctor shouldBe null
        subject.ctorParams2Types shouldHaveSize 0
    }

    "Star projections are passed through instead of being filled" {

        // Giving a star projection a type violates KTypeProjection's own contract, so these used
        // to throw "Star projection must have no type specified" and made the class unserializable.
        data class StarList(val values: List<*>)
        data class StarMap(val values: Map<String, *>)
        data class StarKClass(val cls: KClass<*>)

        assertSoftly {
            ReifiedKType(kType<StarList>().type).ctorParams2Types[0].second shouldBe typeOf<List<*>>()
            ReifiedKType(kType<StarMap>().type).ctorParams2Types[0].second shouldBe typeOf<Map<String, *>>()
            ReifiedKType(kType<StarKClass>().type).ctorParams2Types[0].second shouldBe
                    typeOf<KClass<*>>()
        }
    }

    "A nullable type parameter stays nullable after reification" {

        data class NullableHolder<T>(val value: T?)

        assertSoftly {
            ReifiedKType(kType<NullableHolder<Int>>().type).ctorParams2Types[0].second shouldBe
                    typeOf<Int?>()
            ReifiedKType(kType<NullableHolder<String>>().type).ctorParams2Types[0].second shouldBe
                    typeOf<String?>()
        }
    }

    "A nullable type parameter nested in a collection stays nullable" {

        data class NestedNullable<T>(val values: List<T?>)

        ReifiedKType(kType<NestedNullable<Int>>().type).ctorParams2Types[0].second shouldBe
                typeOf<List<Int?>>()
    }

    "A non-null type parameter is not made nullable" {

        data class NonNullHolder<T>(val value: T)

        ReifiedKType(kType<NonNullHolder<Int>>().type).ctorParams2Types[0].second shouldBe
                typeOf<Int>()
    }

    "A star-projected type parameter becomes its upper bound Any?" {

        val types = ReifiedKType(typeOf<StarBox<*>>()).ctorParams2Types.map { it.second }

        types shouldBe listOf(typeOf<Any?>(), typeOf<Any?>())
    }

    "A star-projected bounded type parameter becomes its bound, nullable at a T? use-site" {

        val types = ReifiedKType(typeOf<StarNumBox<*>>()).ctorParams2Types.map { it.second }

        types shouldBe listOf(typeOf<Number>(), typeOf<Number?>())
    }

    "A star-projected type parameter with a nullable bound stays nullable" {

        ReifiedKType(typeOf<StarNullableNumBox<*>>()).ctorParams2Types[0].second shouldBe typeOf<Number?>()
    }

    "A recursive bound ends in a star projection" {

        ReifiedKType(typeOf<StarComparableBox<*>>()).ctorParams2Types[0].second shouldBe
                typeOf<Comparable<*>>()
    }

    "A bound naming another type parameter is reified with that parameter's argument" {

        ReifiedKType(typeOf<StarListBoundBox<String, *>>()).ctorParams2Types[0].second shouldBe
                typeOf<List<String>>()
    }

    "A type parameter of an enclosing class resolves to the outer type's argument" {

        val (_, type) = ReifiedKType(typeOf<StarOuter<String>.Inner>()).declaredPropertiesToTypes.single()

        type shouldBe typeOf<String>()
    }

    "Type parameters of every enclosing class resolve through the inner chain, a star to its bound" {

        val types = ReifiedKType(typeOf<StarOuter2<String, *>.Middle<Int>.Inner<Long>>())
            .declaredPropertiesToTypes.associate { (prop, type) -> prop.name to type }

        types shouldBe mapOf(
            "a" to typeOf<String>(),
            "b" to typeOf<Number>(),
            "c" to typeOf<Int>(),
            "d" to typeOf<Long>(),
        )
    }

    "With several bounds the class bound is taken, as the JVM erases to it" {

        ReifiedKType(typeOf<StarTwoBounds<*>>()).ctorParams2Types[0].second shouldBe typeOf<StarBaseCls>()
    }

    "With several interface bounds the first is taken" {

        ReifiedKType(typeOf<StarTwoInterfaceBounds<*>>()).ctorParams2Types[0].second shouldBe
                typeOf<CharSequence>()
    }

    "A cycle closing through another parameter's bound ends in a star projection" {

        val types = ReifiedKType(typeOf<StarMutual<*, *>>()).ctorParams2Types.map { it.second }

        types shouldBe listOf(typeOf<Comparable<*>>(), typeOf<Comparable<*>>())
    }
})
