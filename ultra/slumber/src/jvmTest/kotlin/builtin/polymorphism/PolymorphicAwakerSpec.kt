package io.peekandpoke.ultra.slumber.builtin.polymorphism

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.peekandpoke.ultra.reflection.kListType
import io.peekandpoke.ultra.reflection.kType
import io.peekandpoke.ultra.slumber.AwakerException
import io.peekandpoke.ultra.slumber.Codec
import io.peekandpoke.ultra.slumber.awake

class PolymorphicAwakerSpec : StringSpec({

    //  pure sealed class and pure sealed children  ////////////////////////////////////////////////////////////////////

    "Awaking a sealed class (PureBase.A) without using Polymorphic.Child" {

        val codec = Codec.default

        val result = codec.awake(
            PureSealedClass::class,
            mapOf(
                "_type" to PureSealedClass.A::class.qualifiedName,
                "text" to "hello"
            )
        )

        result shouldBe PureSealedClass.A("hello")
    }

    "Awaking a sealed class (PureBase.B) without using Polymorphic.Child" {

        val codec = Codec.default

        val result = codec.awake(
            PureSealedClass::class,
            mapOf(
                "_type" to PureSealedClass.B::class.qualifiedName,
                "number" to "100"
            )
        )

        result shouldBe PureSealedClass.B(100)
    }

    // Both were null before ULTRA-00340 decision 1 (a): a present value is an error, nullable or not.
    "Awaking a nullable sealed class with '_type' missing in the data is an error naming the discriminator" {

        val codec = Codec.default

        val error = shouldThrow<AwakerException> {
            codec.awake(
                kType<PureSealedClass>().nullable.type,
                mapOf<String, Any>()
            )
        }

        error.message shouldBe "Cannot read root: the discriminator '_type' is missing (known identifiers: " +
                "'${PureSealedClass.A::class.qualifiedName}', '${PureSealedClass.B::class.qualifiedName}')"
        error.unknownDiscriminator shouldBe true
    }

    "Awaking a nullable sealed class with an unknown type is an error naming the discriminator" {

        val codec = Codec.default

        shouldThrow<AwakerException> {
            codec.awake(
                kType<PureSealedClass>().nullable.type,
                mapOf(
                    "_type" to "UNKNOWN"
                )
            )
        }.message shouldBe "Cannot read root: the discriminator '_type' holds an unknown identifier (known " +
                "identifiers: '${PureSealedClass.A::class.qualifiedName}', '${PureSealedClass.B::class.qualifiedName}')"
    }

    "Awaking a nullable sealed class from null gives null" {

        Codec.default.awake(kType<PureSealedClass>().nullable.type, null) shouldBe null
    }

    //  Sealed parent with custom discriminator  ///////////////////////////////////////////////////////////////////////

    "Awaking children with a custom discriminator name" {

        val codec = Codec.default

        val result = codec.awake(
            kListType<CustomDiscriminator>().type,
            listOf(
                mapOf(
                    "_" to CustomDiscriminator.A.identifier,
                    "text" to "hello"
                ),
                mapOf(
                    "_" to CustomDiscriminator.B.identifier,
                    "number" to 100
                )
            )
        )

        result shouldBe listOf(
            CustomDiscriminator.A("hello"),
            CustomDiscriminator.B(100)
        )
    }

    //  Sealed parent with 'defaultType' configured  ///////////////////////////////////////////////////////////////////

    "Awaking a sealed class with '_type' missing and 'defaultType' configured must awake the default" {

        val codec = Codec.default

        val result = codec.awake(
            BaseWithDefaultType::class,
            mapOf(
                "text" to "hello"
            )
        )

        result shouldBe BaseWithDefaultType.A("hello")
    }

    "Awaking a sealed class with unknown '_type' and 'defaultType' configured must awake the default" {

        val codec = Codec.default

        val result = codec.awake(
            BaseWithDefaultType::class,
            mapOf(
                "_type" to "UNKNOWN",
                "text" to "hello"
            )
        )

        result shouldBe BaseWithDefaultType.A("hello")
    }

    // P3B-18: this sent "A", which is no identifier of A, and passed through the default instead.
    "Awaking a sealed class with 'defaultType' and '_type' (BaseWithDefaultType.A) must work" {

        val codec = Codec.default

        val result = codec.awake(
            BaseWithDefaultType::class,
            mapOf(
                "_type" to BaseWithDefaultType.A::class.qualifiedName,
                "text" to "hello"
            )
        )

        result shouldBe BaseWithDefaultType.A("hello")
    }

    "Awaking a sealed class with 'defaultType' and '_type' (BaseWithDefaultType.B) must work" {

        val codec = Codec.default

        val result = codec.awake(
            BaseWithDefaultType::class,
            mapOf(
                "_type" to "Child_B",
                "number" to "100"
            )
        )

        result shouldBe BaseWithDefaultType.B(100)
    }

    //  Pure sealed class with annotated children  /////////////////////////////////////////////////////////////////////

    "Awaking a sealed class (AnnotedChildrenBase.A) using Polymorphic.Child" {

        val codec = Codec.default

        val result = codec.awake(
            AnnotatedChildrenBase::class,
            mapOf(
                "_type" to "Child_A",
                "text" to "hello"
            )
        )

        result shouldBe AnnotatedChildrenBase.A("hello")
    }

    "Awaking a sealed class (AnnotedChildrenBase.B) using Polymorphic.Child" {

        val codec = Codec.default

        val result = codec.awake(
            AnnotatedChildrenBase::class,
            mapOf(
                "_type" to "Child_B",
                "number" to "100"
            )
        )

        result shouldBe AnnotatedChildrenBase.B(100)
    }

    //  Non sealed base class annotated with Polymorphic.Parent  ///////////////////////////////////////////////////////

    "Directly Awaking a non sealed class (AnnotatedBase.A) where the parent is annotated with Polymorphic.Parent" {

        val codec = Codec.default

        val result = codec.awake(
            AnnotatedBase::class,
            mapOf(
                "_type" to AnnotatedBase.A::class.qualifiedName,
                "text" to "hello"
            )
        )

        result shouldBe AnnotatedBase.A("hello")
    }

    "Directly Awaking a non sealed class (AnnotatedBase.B) where the parent is annotated with Polymorphic.Parent" {

        val codec = Codec.default

        val result = codec.awake(
            AnnotatedBase::class,
            mapOf(
                "_type" to "Child_B",
                "number" to "100"
            )
        )

        result shouldBe AnnotatedBase.B(100)
    }

    "Directly Awaking a polymorphic annotated with @SerialName" {

        val codec = Codec.default

        val result = codec.awake(
            ChildrenUsingAnnotation::class,
            mapOf(
                "_type" to "Sub2",
                "text" to "Sub2-value",
            ),
        )

        result shouldBe ChildrenUsingAnnotation.Sub2("Sub2-value")
    }

    "Directly Awaking a polymorphic using @SerialName and @AdditionalSerialName" {

        val codec = Codec.default

        val result = codec.awake(
            kType<ChildrenUsingAnnotation>().list.type,
            listOf(
                mapOf(
                    "_type" to "Sub3",
                    "num" to 100,
                ),
                mapOf(
                    "_type" to "Sub3-Additional",
                    "num" to 200,
                ),
                mapOf(
                    "_type" to "Sub3-Additional-2",
                    "num" to 300,
                ),
            )
        )

        result shouldBe listOf(
            ChildrenUsingAnnotation.Sub3(100),
            ChildrenUsingAnnotation.Sub3(200),
            ChildrenUsingAnnotation.Sub3(300),
        )
    }

    // Deeper class hierarchies  ///////////////////////////////////////////////////////////////////////////////////////

    "Awaking children of deeper sealed class hierarchies" {

        val codec = Codec.default

        val result = codec.awake(
            kType<SealedRoot>().list.type,
            listOf(
                mapOf(
                    "_type" to SealedRoot.NestedA.DeeperA::class.qualifiedName,
                    "text" to "DeeperA"
                ),
                mapOf(
                    "_type" to SealedRoot.NestedA.DeeperB::class.qualifiedName,
                    "text" to "DeeperB"
                ),
                mapOf(
                    "_type" to SealedRoot.NestedB::class.qualifiedName,
                    "text" to "NestedB"
                )
            )
        )

        result shouldBe listOf(
            SealedRoot.NestedA.DeeperA("DeeperA"),
            SealedRoot.NestedA.DeeperB("DeeperB"),
            SealedRoot.NestedB("NestedB")
        )
    }

    //  Using ClassIndex  //////////////////////////////////////////////////////////////////////////////////////////////

    "Awaking children using ClassIndex - childTypes using indexSubClasses must be correct" {

        ParentWithKlassIndex.childTypes shouldBe setOf(
            ParentWithKlassIndex.Sub1::class,
            ParentWithKlassIndex.Sub1.Deeper1::class,
            ParentWithKlassIndex.Sub1.Deeper2::class,
            ParentWithKlassIndex.Sub2::class,
        )
    }

    "Awaking children of deeper hierarchies using ClassIndex" {

        val codec = Codec.default

        val result = codec.awake(
            kType<ParentWithKlassIndex>().list.type,
            listOf(
                mapOf(
                    "_type" to ParentWithKlassIndex.Sub1.Deeper1::class.qualifiedName,
                    "text" to "Deeper1"
                ),
                mapOf(
                    "_type" to ParentWithKlassIndex.Sub1.Deeper2::class.qualifiedName,
                    "text" to "Deeper2"
                ),
                mapOf(
                    "_type" to ParentWithKlassIndex.Sub2::class.qualifiedName,
                    "text" to "Sub2"
                )
            )
        )

        result shouldBe listOf(
            ParentWithKlassIndex.Sub1.Deeper1("Deeper1"),
            ParentWithKlassIndex.Sub1.Deeper2("Deeper2"),
            ParentWithKlassIndex.Sub2("Sub2")
        )
    }

    "Awaking children of deeper hierarchies using ClassIndex and @SerialName Annotations" {

        val codec = Codec.default

        val result = codec.awake(
            kType<ChildrenUsingAnnotation>().list.type,
            listOf(
                mapOf(
                    "_type" to "Sub.Deeper1",
                    "text" to "Deeper1"
                ),
                mapOf(
                    "_type" to "Sub.Deeper2",
                    "text" to "Deeper2"
                ),
                mapOf(
                    "_type" to "Sub2",
                    "text" to "Sub2"
                )
            )
        )

        result shouldBe listOf(
            ChildrenUsingAnnotation.Sub.Deeper1("Deeper1"),
            ChildrenUsingAnnotation.Sub.Deeper2("Deeper2"),
            ChildrenUsingAnnotation.Sub2("Sub2")
        )
    }

    //  Complex examples  //////////////////////////////////////////////////////////////////////////////////////////////

    "Awaking a data class that contains polymorphics - one" {

        data class DataClass(
            val single: AnnotatedChildrenBase,
            val list: List<AnnotatedChildrenBase>,
            val map: Map<String, AnnotatedChildrenBase>,
        )

        val codec = Codec.default

        println(PureSealedClass.B::class.qualifiedName)

        val result = codec.awake(
            DataClass::class,
            mapOf(
                "single" to mapOf("_type" to "Child_B", "number" to 100),
                "list" to listOf(
                    mapOf("_type" to "Child_A", "text" to "hello"),
                    mapOf("_type" to "Child_B", "number" to 200)
                ),
                "map" to mapOf(
                    "A" to mapOf(
                        "_type" to "Child_A", "text" to "again"
                    )
                )
            )
        )

        result shouldBe DataClass(
            single = AnnotatedChildrenBase.B(100),
            list = listOf(
                AnnotatedChildrenBase.A("hello"),
                AnnotatedChildrenBase.B(200)
            ),
            map = mapOf(
                "A" to AnnotatedChildrenBase.A("again")
            )
        )
    }

    "Awaking a data class that contains polymorphics - two" {

        data class DataClass(val lists: List<List<AnnotatedChildrenBase>>)

        val codec = Codec.default

        val result = codec.awake(
            DataClass::class,
            mapOf(
                "lists" to listOf(
                    listOf(
                        mapOf("_type" to "Child_A", "text" to "hello"),
                        mapOf("_type" to "Child_B", "number" to 100)
                    ),
                    listOf(
                        mapOf("_type" to "Child_B", "number" to 200),
                        mapOf("_type" to "Child_A", "text" to "again")
                    )
                )
            )
        )

        result shouldBe DataClass(
            lists = listOf(
                listOf(
                    AnnotatedChildrenBase.A("hello"),
                    AnnotatedChildrenBase.B(100)
                ),
                listOf(
                    AnnotatedChildrenBase.B(200),
                    AnnotatedChildrenBase.A("again")
                )
            )
        )
    }
})
