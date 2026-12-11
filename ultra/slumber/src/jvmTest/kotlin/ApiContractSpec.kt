package io.peekandpoke.ultra.slumber

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.peekandpoke.ultra.common.TypedAttributes
import io.peekandpoke.ultra.reflection.kType
import kotlin.reflect.KType
import kotlin.reflect.typeOf

class AcName(val v: String)

class AcStrict(val v: String)

class AcOuter(val v: Any?)

/** Returns a String for [AcName] (the wrong class), and reports a null for [AcStrict]. */
private object AcModule : SlumberModule {
    override fun getAwaker(type: KType, attributes: TypedAttributes): Awaker? = when (type.classifier) {
        AcName::class -> object : Awaker {
            override fun awake(data: Any?, context: Awaker.Context): Any? = data?.toString()
        }

        // Reads its input through the nested Awaker.Context.awake(KClass) overload.
        AcOuter::class -> object : Awaker {
            override fun awake(data: Any?, context: Awaker.Context): Any? = AcOuter(context.awake(AcName::class, data))
        }

        AcStrict::class -> object : Awaker {
            override fun awake(data: Any?, context: Awaker.Context): Any? = context.reportNullError(data)
        }

        else -> null
    }

    override fun getSlumberer(type: KType, attributes: TypedAttributes): Slumberer? = null
}

/** ULTRA-00340 batch F8: the public API (B9, B11); B1 is pinned in `C9HostileInputSpec`. */
class ApiContractSpec : StringSpec({

    val codec = Codec(SlumberConfig.default.prependModules(AcModule))

    "B11: every typed awake overload checks the result's class alike" {
        shouldThrow<ClassCastException> { codec.awake(AcName::class, "x") }
        shouldThrow<ClassCastException> { codec.awake(kType<AcName>(), "x") }
        shouldThrow<ClassCastException> { codec.awake<AcName>("x") }

        // The KType overload hands back what the awaker made.
        codec.awake(typeOf<AcName>(), "x") shouldBe "x"
        // A null passes every check.
        codec.awake(AcName::class, null) shouldBe null
    }

    "B11: the nested Awaker.Context.awake(KClass) checks the result's class too" {
        shouldThrow<ClassCastException> { codec.awake(typeOf<AcOuter>(), "x") }
    }

    "B11: a correct result passes the check, primitives and arrays included" {
        Codec.default.awake(Int::class, "42") shouldBe 42
        Codec.default.awake<IntArray>(listOf(1))!!.toList() shouldBe listOf(1)
    }

    "B9: reportNullError takes only the input" {
        shouldThrow<AwakerException> { codec.awake(typeOf<AcStrict>(), "x") }.path shouldBe "root"
    }
})
