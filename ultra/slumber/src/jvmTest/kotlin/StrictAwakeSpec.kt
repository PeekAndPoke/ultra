package io.peekandpoke.ultra.slumber

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.peekandpoke.ultra.common.TypedAttributes
import io.peekandpoke.ultra.slumber.builtin.objects.DataClassAwaker
import io.peekandpoke.ultra.slumber.builtin.objects.DataClassSlumberer
import io.peekandpoke.ultra.slumber.builtin.objects.EnumCodec
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlin.reflect.KType
import kotlin.reflect.typeOf

data class SaPrice(val amount: Int, val note: String? = "none")

data class SaNullables(val list: List<Int?>, val map: Map<String, Int?>, val any: Any?)

data class SaJson(val j: JsonElement = JsonPrimitive("default"), val k: JsonElement)

data class SaNoDefault(val n: Int)

class SaName(val v: String)

data class SaHolder(val name: SaName)

interface SaInterface

private class SaNameModule(private val prefix: String) : SlumberModule {
    override fun getAwaker(type: KType, attributes: TypedAttributes): Awaker? = when (type.classifier) {
        SaName::class -> object : Awaker {
            override fun awake(data: Any?, context: Awaker.Context): Any? = (data as? String)?.let { SaName(prefix + it) }
        }

        else -> null
    }

    override fun getSlumberer(type: KType, attributes: TypedAttributes): Slumberer? = null
}

/** ULTRA-00340 batch F3: decision 1 (strict everywhere), decisions 9 and 41, and the data-class integrity rows. */
class StrictAwakeSpec : StringSpec({

    val codec = Codec.default

    "decision 1: a present value that awakes to null is refused at every nullable position" {
        shouldThrow<AwakerException> {
            codec.awake(typeOf<SaNullables>(), mapOf("list" to listOf(1, "x"), "map" to emptyMap<String, Any>(), "any" to 1))
        }.path shouldBe "root.list[1]"

        shouldThrow<AwakerException> {
            codec.awake(typeOf<SaNullables>(), mapOf("list" to emptyList<Any>(), "map" to mapOf("a" to "x"), "any" to 1))
        }.path shouldBe "root.map[\"a\"]"

        // Nulls stay nulls.
        codec.awake(
            typeOf<SaNullables>(),
            mapOf("list" to listOf(1, null), "map" to mapOf("a" to null), "any" to null),
        ) shouldBe SaNullables(listOf(1, null), mapOf("a" to null), null)
    }

    "decision 1: the top-level nullable type refuses a present unreadable value, with the declared type named" {
        val e = shouldThrow<AwakerException> { codec.awake(typeOf<Int?>(), "abc") }

        e.message shouldBe "Cannot read root: expected Int, got String"
        e.path shouldBe "root"
    }

    "decision 9: a nullable parameter with a default: absent gives the default, null gives null, garbage throws" {
        codec.awake(typeOf<SaPrice>(), mapOf("amount" to 1)) shouldBe SaPrice(1, "none")
        codec.awake(typeOf<SaPrice>(), mapOf("amount" to 1, "note" to null)) shouldBe SaPrice(1, null)
        shouldThrow<AwakerException> {
            codec.awake(typeOf<SaPrice>(), mapOf("amount" to 1, "note" to listOf(1)))
        }.path shouldBe "root.note"
    }

    "decision 41: an explicit null for a non-null parameter with a default takes the default" {
        codec.awake(typeOf<SaJson>(), mapOf("j" to null, "k" to null)) shouldBe SaJson(JsonPrimitive("default"), JsonNull)

        // Without a default the null is read under the non-null type: refused for an Int.
        shouldThrow<AwakerException> { codec.awake(typeOf<SaNoDefault>(), mapOf("n" to null)) }.path shouldBe "root.n"
    }

    "decision 41: unknown keys stay ignored" {
        codec.awake(typeOf<SaNoDefault>(), mapOf("n" to 1, "other" to "x")) shouldBe SaNoDefault(1)
    }

    "decision 41: a module's awaker that returns null for a present value is refused by the engine" {
        val custom = Codec(SlumberConfig.default.prependModules(SaNameModule("")))

        shouldThrow<AwakerException> { custom.awake(typeOf<SaHolder>(), mapOf("name" to 1)) }.path shouldBe
                "root.name"
        shouldThrow<AwakerException> { custom.awake(typeOf<SaName?>(), 1) }
        custom.awake(typeOf<SaName?>(), null) shouldBe null
    }

    "P2A-12: the child awakers a DataClassAwaker keeps are those of the codec it runs with" {
        val a = Codec(SlumberConfig.default.prependModules(SaNameModule("a-")))
        val b = Codec(SlumberConfig.default.prependModules(SaNameModule("b-")))
        val awaker = DataClassAwaker(typeOf<SaHolder>())
        val input = mapOf("name" to "x")

        (awaker.awake(input, a.createAwakerContext(null)) as SaHolder).name.v shouldBe "a-x"
        (awaker.awake(input, b.createAwakerContext(null)) as SaHolder).name.v shouldBe "b-x"
        (awaker.awake(input, a.createAwakerContext(null)) as SaHolder).name.v shouldBe "a-x"
    }

    "D9: a DataClassAwaker for a type without a primary constructor fails when built" {
        shouldThrow<IllegalArgumentException> { DataClassAwaker(typeOf<SaInterface>()) }
    }

    "D13: an EnumCodec for a type that is not an enum fails when built, naming the type" {
        shouldThrow<IllegalArgumentException> { EnumCodec(typeOf<String>()) }.message shouldBe
                "kotlin.String is not an enum"
    }

    "D14: NonNullAwaker and NonNullSlumberer expose the codec they wrap" {
        val awaker = codec.getAwaker(typeOf<SaNoDefault>()) as NonNullAwaker
        awaker.inner.shouldBeInstanceOf<DataClassAwaker>()
        awaker.type shouldBe typeOf<SaNoDefault>()

        val slumberer = codec.getSlumberer(typeOf<SaNoDefault>()) as NonNullSlumberer
        slumberer.inner.shouldBeInstanceOf<DataClassSlumberer>()
    }

    "P1A-11 (b): a null nested value is written as null without a lookup" {
        codec.slumber(typeOf<SaNullables>(), SaNullables(listOf(null), mapOf("a" to null), null)) shouldBe
                mapOf("list" to listOf(null), "map" to mapOf("a" to null), "any" to null)
    }
})
