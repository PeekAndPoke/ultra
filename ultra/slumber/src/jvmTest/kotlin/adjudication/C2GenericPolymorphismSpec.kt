package io.peekandpoke.ultra.slumber.adjudication

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.throwables.shouldThrowAny
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.string.shouldContain
import io.peekandpoke.ultra.slumber.AwakerException
import io.peekandpoke.ultra.slumber.Codec
import io.peekandpoke.ultra.slumber.awake
import io.peekandpoke.ultra.slumber.matrix.shouldEqualStrictly
import io.peekandpoke.ultra.slumber.slumber
import kotlinx.serialization.SerialName
import kotlin.reflect.typeOf

// ULTRA-00340 step D, cluster C-2: generic sealed hierarchies awake their children with erased type arguments.

sealed class C2Res<T> {
    @SerialName("ok")
    data class Ok<T>(val value: T) : C2Res<T>()

    @SerialName("fail")
    data class Fail<T>(val msg: String) : C2Res<T>()
}

data class C2Money(val amount: Int)

data class C2Holder(val r: C2Res<C2Money>)

data class C2IntHolder(val r: C2Res<Int>)

data class C2PositiveHolder(val p: C2Positive)

@JvmInline
value class C2Positive(val n: Int) {
    init {
        require(n > 0) { "must be positive" }
    }
}

sealed class C2Bounded<T : Comparable<T>> {
    @SerialName("ok")
    data class Ok<T : Comparable<T>>(val v: T) : C2Bounded<T>()
}

sealed class C2Related<A, B : A> {
    @SerialName("ok")
    data class Ok<A, B : A>(val a: A, val b: B) : C2Related<A, B>()
}

data class C2Comparable<T : Comparable<T>>(val v: T)

sealed class C2Nested<T> {
    @SerialName("many")
    data class Many<E>(val items: List<E>) : C2Nested<List<E>>()
}

sealed interface C2Plain

@SerialName("free")
data class C2Free<T>(val v: T) : C2Plain

/** Step D of ULTRA-00340, cluster C-2; the defects are fixed in batch F4, the tests stay as regression tests. */
class C2GenericPolymorphismSpec : StringSpec({

    val codec = Codec.default

    "P1A-3 P3A-1: a generic sealed child awoken at the root keeps its type argument" {
        codec.awake(
            typeOf<C2Res<C2Money>>(),
            mapOf("_type" to "ok", "value" to mapOf("amount" to 1)),
        ) shouldEqualStrictly C2Res.Ok(C2Money(1))
    }

    "P1B-2 P3B-1: a generic sealed child inside a data class round-trips" {
        val holder = C2Holder(C2Res.Ok(C2Money(1)))

        codec.awake(C2Holder::class, codec.slumber(holder)) shouldEqualStrictly holder
    }

    "P1A-3: C2Res<Long> holding an Int awakes the value as a Long" {
        codec.awake(typeOf<C2Res<Long>>(), mapOf("_type" to "ok", "value" to 1)) shouldEqualStrictly C2Res.Ok(1L)
    }

    "P1A-3: the KClass overload binds the children's parameters to the parent's bounds" {
        codec.awake(C2Res::class, mapOf("_type" to "ok", "value" to mapOf("amount" to 1))) shouldEqualStrictly
                C2Res.Ok(mapOf("amount" to 1))
    }

    "P1A-3: a child parameter nested in the parent's argument (Many<E> : C2Nested<List<E>>) is bound" {
        codec.awake(
            typeOf<C2Nested<List<C2Money>>>(),
            mapOf("_type" to "many", "items" to listOf(mapOf("amount" to 1))),
        ) shouldEqualStrictly C2Nested.Many(listOf(C2Money(1)))
    }

    "P1A-3: a star-projected parent leaves the child's parameter to its bound" {
        codec.awake(typeOf<C2Res<*>>(), mapOf("_type" to "ok", "value" to 1)) shouldEqualStrictly C2Res.Ok(1)
    }

    "decision 10: a child parameter that does not occur in the parent type is an error when the parent is read" {
        shouldThrow<IllegalStateException> {
            codec.awake(typeOf<C2Plain>(), mapOf("_type" to "free", "v" to 1))
        }.message shouldContain "the type parameter T cannot be bound"

        // Read as itself it still awakes, with T as its bound (ULTRA-00383).
        codec.awake(C2Free::class, mapOf("v" to 1)) shouldEqualStrictly C2Free(1)
    }

    "P3C-1: hostile input in a T-typed field of a generic sealed child is refused" {
        val input = mapOf("r" to mapOf("_type" to "ok", "value" to mapOf("\$ne" to null)))

        shouldThrow<AwakerException> { codec.awake(C2IntHolder::class, input) }
    }

    "P3C-1: a value-class T keeps its init invariant under a generic sealed parent" {
        // Outside a generic sealed parent the init block runs: see the D15 test below.
        shouldThrowAny { codec.awake(typeOf<C2Res<C2Positive>>(), mapOf("_type" to "ok", "value" to 0)) }
    }

    "D15 refuted: awaking a value class runs its init block (the KDoc of ValueClassAwaker holds)" {
        // Today the require() failure escapes as a raw InvocationTargetException, not an AwakerException.
        val e = shouldThrowAny { codec.awake(C2PositiveHolder::class, mapOf("p" to 0)) }
        generateSequence(e) { it.cause }.any { it.message == "must be positive" } shouldEqualStrictly true
        codec.awake(C2PositiveHolder::class, mapOf("p" to 1)) shouldEqualStrictly C2PositiveHolder(C2Positive(1))
    }

    "B7: a bounded type parameter (T : Comparable<T>) under a sealed parent awakes" {
        // Fixed by ULTRA-00383 R1-1: the erased T reads through its bound Comparable with an instance check.
        codec.awake(typeOf<C2Bounded<String>>(), mapOf("_type" to "ok", "v" to "x")) shouldEqualStrictly
                C2Bounded.Ok("x")
    }

    "P1A-3 (ULTRA-00383 R2-3): a bounded type parameter under a sealed parent reads the parent's argument" {
        // Was Ok(1), an Int under T = String: the child's T was erased to Comparable. Now T is String, whose awaker
        // writes a number as its text (decision 2), so the value comes back as the String "1".
        codec.awake(typeOf<C2Bounded<String>>(), mapOf("_type" to "ok", "v" to 1)) shouldEqualStrictly
                C2Bounded.Ok("1")

        shouldThrow<AwakerException> {
            codec.awake(typeOf<C2Bounded<String>>(), mapOf("_type" to "ok", "v" to mapOf("a" to 1)))
        }
    }

    "P1A-3: a parameter bounded by another (B : A) under a sealed parent awakes" {
        codec.awake(
            typeOf<C2Related<String, String>>(),
            mapOf("_type" to "ok", "a" to "x", "b" to "y"),
        ) shouldEqualStrictly C2Related.Ok("x", "y")
    }

    "B7: the KClass overload of a class with a self-referential bound awakes" {
        // Fixed by ULTRA-00383 R1-1, as above.
        codec.awake(C2Comparable::class, mapOf("v" to "x")) shouldEqualStrictly C2Comparable("x")
    }
})
