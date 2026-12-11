package io.peekandpoke.ultra.slumber

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.peekandpoke.ultra.common.TypedAttributes
import java.util.SortedMap
import java.util.SortedSet
import java.util.TreeMap
import kotlin.reflect.KType
import kotlin.reflect.typeOf

object CdSingleton

/** A data class that is a List (a Collection, not only an Iterable). */
data class CdPage(val items: List<String>, val total: Int) : List<String> by items

/** A data class that is a Map. */
data class CdBag(val m: Map<String, Int>, val total: Int) : Map<String, Int> by m

data class CdUnitBox(val u: Unit)

enum class CdBodyEnum {
    Plain,
    WithBody {
        override fun label() = "body"
    };

    open fun label() = name
}

data class CdBodyBox(val e: CdBodyEnum)

@Suppress("unused")
class CdOpaque(val x: Int)

/** An Int module that forgets `wrapIfNonNull`: a null element reads as null. */
private object CdUnwrappedIntModule : SlumberModule {
    override fun getAwaker(type: KType, attributes: TypedAttributes): Awaker? = when (type.classifier) {
        Int::class -> object : Awaker {
            override fun awake(data: Any?, context: Awaker.Context): Any? = data as? Int
        }

        else -> null
    }

    override fun getSlumberer(type: KType, attributes: TypedAttributes): Slumberer? = null
}

/** ULTRA-00340 batch F5: collections and dispatch. */
class CollectionsDispatchSpec : StringSpec({

    val codec = Codec.default

    "F5: a null element of a primitive array is an AwakerException at its index, whatever the module" {
        val custom = Codec(SlumberConfig.default.prependModules(CdUnwrappedIntModule))

        val e = shouldThrow<AwakerException> { custom.awake(typeOf<IntArray>(), listOf(1, null)) }
        e.path shouldBe "root[1]"
        e.message shouldBe "Cannot read root[1]: null cannot be stored in a int array"
    }

    "P1A-2, decision 46: a data class that is a List or a Map is written and read as a data class" {
        codec.slumber(CdPage(listOf("a"), 7)) shouldBe mapOf("items" to listOf("a"), "total" to 7)
        codec.awake(typeOf<CdPage>(), codec.slumber(CdPage(listOf("a"), 7))) shouldBe CdPage(listOf("a"), 7)
        codec.slumber(CdBag(mapOf("a" to 1), 7)) shouldBe mapOf("m" to mapOf("a" to 1), "total" to 7)
    }

    "C3: a sorted set refuses elements that are not Comparable at their index" {
        val e = shouldThrow<AwakerException> { codec.awake(typeOf<SortedSet<Any>>(), listOf(mapOf("a" to 1))) }
        e.path shouldBe "root[0]"
    }

    "C3: a sorted map keeps its order and refuses keys that are not Comparable" {
        val sorted = codec.awake(typeOf<SortedMap<String, Int>>(), mapOf("b" to 2, "a" to 1)) as Map<*, *>
        (sorted is TreeMap<*, *>) shouldBe true
        sorted.keys.toList() shouldBe listOf("a", "b")

        shouldThrow<AwakerException> { codec.awake(typeOf<SortedMap<Any, Int>>(), mapOf(listOf(1) to 1)) }
            .path shouldBe "root[key <SingletonList>]"
    }

    "D7, decision 2 (d): an object singleton reads only from a map" {
        codec.awake(typeOf<CdSingleton>(), mapOf("x" to 1)) shouldBe CdSingleton
        shouldThrow<AwakerException> { codec.awake(typeOf<CdSingleton>(), "garbage") }
        shouldThrow<AwakerException> { codec.awake(typeOf<CdSingleton?>(), 1) }
    }

    "C6: a Unit field round-trips; Unit reads a null and a map, nothing else" {
        codec.slumber(CdUnitBox(Unit)) shouldBe mapOf("u" to null)
        codec.awake(typeOf<CdUnitBox>(), mapOf("u" to null)) shouldBe CdUnitBox(Unit)
        codec.awake(typeOf<Unit>(), emptyMap<String, Any>()) shouldBe Unit
        codec.awake(typeOf<Unit?>(), null) shouldBe null
        shouldThrow<AwakerException> { codec.awake(typeOf<Unit>(), "abc") }
    }

    "C2: an enum entry with a body is written by name in every position" {
        codec.slumber(CdBodyBox(CdBodyEnum.WithBody)) shouldBe mapOf("e" to "WithBody")
        codec.slumber(listOf(CdBodyEnum.WithBody, CdBodyEnum.Plain)) shouldBe listOf("WithBody", "Plain")
        codec.awake(typeOf<CdBodyBox>(), mapOf("e" to "WithBody")) shouldBe CdBodyBox(CdBodyEnum.WithBody)
    }

    "C7: a bare Any() is refused on write with its path" {
        shouldThrow<SlumbererException> { codec.slumber(mapOf("a" to Any())) }.message shouldBe
                "Cannot write root[\"a\"]: a bare Any has no written form"
    }

    "decision 46: a class without a codec is still refused with the 'no known way' error" {
        shouldThrow<IllegalStateException> { codec.slumber(CdOpaque(1)) }.message shouldBe
                "There is no known way to slumber the type 'io.peekandpoke.ultra.slumber.CdOpaque'"
    }

    "F1, F2, P4A-7: star projections read as Any?" {
        codec.awake(typeOf<Map<*, *>>(), mapOf(2 to null)) shouldBe mapOf(2 to null)
        codec.awake(typeOf<Map<String, *>>(), mapOf("a" to listOf(1))) shouldBe mapOf("a" to listOf(1))
    }
})
