package io.peekandpoke.ultra.slumber.builtin.polymorphism

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.peekandpoke.ultra.slumber.AwakerException
import io.peekandpoke.ultra.slumber.Codec
import io.peekandpoke.ultra.slumber.Polymorphic
import io.peekandpoke.ultra.slumber.awake
import io.peekandpoke.ultra.slumber.slumber
import kotlinx.serialization.SerialName
import kotlin.reflect.KClass
import kotlin.reflect.typeOf

// ULTRA-00340 batch F4: hierarchy checks at resolution, and documents in the shapes the previous release wrote.

open class ResStranger

open class ResWrongChildTypes {
    companion object : Polymorphic.Parent {
        override val childTypes: Set<KClass<*>> = setOf(ResStranger::class)
    }
}

sealed class ResRoot {
    companion object : Polymorphic.Parent {
        override val discriminator = "kind"
        override val defaultType: KClass<*> = Fallback::class
        override val childTypes: Set<KClass<*>> = emptySet()
    }

    sealed class Left : ResRoot()

    @SerialName("fallback")
    data class Fallback(val v: Int = 0) : Left()

    @SerialName("leaf")
    data class Leaf(val v: Int) : Left()

    sealed class Right : ResRoot()

    @SerialName("other")
    data class Other(val v: Int) : Right()
}

data class ResLeftHolder(val l: ResRoot.Left)

data class ResRightHolder(val r: ResRoot.Right)

class PolymorphicResolutionSpec : StringSpec({

    val codec = Codec.default

    "childTypes listing a class that is not a subclass is an error when the codec is built (E11)" {
        // Was dropped silently.
        shouldThrow<IllegalStateException> {
            PolymorphicParentUtil.getChildren(ResWrongChildTypes::class)
        }.message shouldContain "list ${ResStranger::class.qualifiedName}, which is not a proper subclass of it"
    }

    "An intermediate sealed class reads the root's discriminator and the root's default when it is below it" {
        codec.awake(ResLeftHolder::class, mapOf("l" to mapOf("kind" to "leaf", "v" to 1))) shouldBe
                ResLeftHolder(ResRoot.Leaf(1))
        // P3B-14: the default was not inherited, so the same document read through the root and failed through Left.
        codec.awake(ResLeftHolder::class, mapOf("l" to mapOf("kind" to "nope", "v" to 2))) shouldBe
                ResLeftHolder(ResRoot.Fallback(2))
        codec.awake(typeOf<ResRoot>(), mapOf("v" to 3)) shouldBe ResRoot.Fallback(3)
    }

    "An intermediate the root's default is not below has no default" {
        shouldThrow<AwakerException> {
            codec.awake(ResRightHolder::class, mapOf("r" to mapOf("kind" to "nope", "v" to 2)))
        }.message shouldBe "Cannot read root.r: the discriminator 'kind' holds an unknown identifier " +
                "(known identifiers: 'other')"
    }

    "An intermediate reads only its own children, not a sibling branch's (ULTRA-00154)" {
        shouldThrow<AwakerException> {
            codec.awake(ResRightHolder::class, mapOf("r" to mapOf("kind" to "leaf", "v" to 1)))
        }
    }

    // Documents as the previous release wrote them /////////////////////////////////////////////////////////////

    "A document with the discriminator as the LAST key, as written before F4, still reads" {
        codec.awake(SealedInterface::class, linkedMapOf("text" to "x", "_type" to "A")) shouldBe SealedInterface.A("x")
    }

    "The discriminator is now written as the first key" {
        (codec.slumber(SealedInterface.A("x")) as Map<*, *>).keys.toList() shouldBe listOf("_type", "text")
        (codec.slumber(typeOf<SealedInterface>(), SealedInterface.A("x")) as Map<*, *>).keys.toList() shouldBe
                listOf("_type", "text")
    }

    "A field typed as an intermediate written before F4 (root discriminator, last key) reads (ULTRA-00154)" {
        codec.awake(ResLeftHolder::class, mapOf("l" to linkedMapOf("v" to 1, "kind" to "leaf"))) shouldBe
                ResLeftHolder(ResRoot.Leaf(1))
    }

    "A hierarchy written before F4 keeps its written shape, apart from the key order" {
        codec.slumber(ResLeftHolder(ResRoot.Leaf(1))) shouldBe mapOf("l" to mapOf("v" to 1, "kind" to "leaf"))
        codec.slumber(typeOf<ResRoot>(), ResRoot.Other(2)) shouldBe mapOf("v" to 2, "kind" to "other")
    }
})
