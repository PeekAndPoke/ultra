package io.peekandpoke.ultra.slumber.adjudication

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.string.shouldStartWith
import io.peekandpoke.ultra.slumber.Codec
import io.peekandpoke.ultra.slumber.awake
import io.peekandpoke.ultra.slumber.matrix.shouldEqualStrictly
import io.peekandpoke.ultra.slumber.slumber
import java.nio.file.Path
import java.sql.Timestamp
import java.util.Date
import java.util.SortedMap
import java.util.SortedSet
import java.util.TreeMap
import kotlin.reflect.KClass
import kotlin.reflect.KType
import kotlin.reflect.typeOf

// ULTRA-00340 step D, cluster C-6: dispatch.

data class C6Page(val items: List<String>, val total: Int) : Iterable<String> by items

data class C6Bag(val m: Map<String, Int>, val total: Int) : Map<String, Int> by m

data class C6Filter(val r: IntRange)

data class C6PathBox(val p: Path)

data class C6DateBox(val d: Date)

data class C6Fn(val f: Any)

/** Step D of ULTRA-00340, cluster C-6. Each test states the correct behaviour behind a [knownDefect] marker. */
class C6DispatchSpec : StringSpec({

    val codec = Codec.default

    // A data class that is an Iterable or a Map is written and read as a data class (decision 46, fixed in F5).
    "P1A-2 P1B-3 P4A-11 C5: a data class that is an Iterable round-trips" {
        codec.slumber(C6Page(listOf("a"), 7)) shouldEqualStrictly mapOf("items" to listOf("a"), "total" to 7)
        codec.awake(C6Page::class, codec.slumber(C6Page(listOf("a"), 7))) shouldEqualStrictly C6Page(listOf("a"), 7)
    }

    "P1A-2 C5: a data class that is a Map round-trips" {
        codec.awake(C6Bag::class, codec.slumber(C6Bag(mapOf("a" to 1), 7))) shouldEqualStrictly
                C6Bag(mapOf("a" to 1), 7)
    }

    // A range or a Path has no codec: a clear error naming the type (decision 46, fixed in F5; a range was expanded
    // element by element with no way back, a Path overflowed the stack, then hit the depth limit in F2).
    "P1B-3 P4A-11: an IntRange field is refused, naming the type" {
        shouldThrow<IllegalStateException> { codec.slumber(C6Filter(1..3)) }.message shouldEqualStrictly
                "There is no known way to slumber the type 'kotlin.ranges.IntRange'"
    }

    "P1B-3 P4A-11: a java.nio.file.Path field is refused, naming the type" {
        shouldThrow<IllegalStateException> { codec.slumber(C6PathBox(Path.of("a"))) }.message shouldStartWith
                "There is no known way to slumber the type '"
    }

    // Declared collection types that an ArrayList, LinkedHashSet, TreeSet, LinkedHashMap or TreeMap satisfies (C3,
    // fixed in F5).
    listOf<Triple<String, KType, Any>>(
        Triple("ArrayList<Int>", typeOf<ArrayList<Int>>(), arrayListOf(1)),
        Triple("Collection<Int>", typeOf<Collection<Int>>(), listOf(1)),
        Triple("MutableCollection<Int>", typeOf<MutableCollection<Int>>(), mutableListOf(1)),
        Triple("HashSet<Int>", typeOf<HashSet<Int>>(), hashSetOf(1)),
        Triple("LinkedHashSet<Int>", typeOf<LinkedHashSet<Int>>(), linkedSetOf(1)),
        Triple("HashMap<String, Int>", typeOf<HashMap<String, Int>>(), hashMapOf("a" to 1)),
        Triple("LinkedHashMap<String, Int>", typeOf<LinkedHashMap<String, Int>>(), linkedMapOf("a" to 1)),
        Triple("SortedMap<String, Int>", typeOf<SortedMap<String, Int>>(), TreeMap(mapOf("a" to 1))),
        Triple("SortedSet<Int>", typeOf<SortedSet<Int>>(), sortedSetOf(2, 1)),
    ).forEach { (name, type, value) ->
        "P1A-2c P1B-6 P4A-F1 C3: a declared $name round-trips" {
            // slumbered by runtime class, as a field would be
            val awoken = codec.awake(type, codec.slumber(value))

            awoken shouldEqualStrictly value
            (type.classifier as KClass<*>).isInstance(awoken) shouldEqualStrictly true
        }
    }

    // ULTRA-00383: an interface a raw scalar implements (CharSequence) is read with an instance check.
    "P1A-2c P1B-6 P4A-F1 C3: a declared CharSequence round-trips" {
        codec.awake(typeOf<CharSequence>(), codec.slumber("a")) shouldEqualStrictly "a"
    }

    "P4A-7: Map<*, Int> keeps an Int key an Int" {
        codec.awake(typeOf<Map<*, Int>>(), mapOf(2 to 1)) shouldEqualStrictly mapOf(2 to 1)
    }

    "P5A-5: a java.sql.Timestamp in a Date field slumbers like a Date (decision 46)" {
        codec.slumber(C6DateBox(Timestamp(0))) shouldEqualStrictly codec.slumber(C6DateBox(Date(0)))
    }

    // Pinned today /////////////////////////////////////////////////////////////////////////////////////////////

    // The awaker no longer names the Mutable* classes (C8, F5).
    "C8 pin: MutableList, MutableSet and MutableMap are the same KClass as List, Set and Map" {
        (MutableList::class == List::class) shouldEqualStrictly true
        (MutableSet::class == Set::class) shouldEqualStrictly true
        (MutableMap::class == Map::class) shouldEqualStrictly true
    }

    "C4 refuted: a lambda, a SAM lambda and an anonymous object fail with the clean 'no known way' error" {
        val lambda: () -> Int = { 1 }
        val sam = Runnable { }
        val anon = object {
            @Suppress("unused")
            val a = 1
        }

        listOf(lambda, sam, anon).forEach { f ->
            val e = try {
                codec.slumber(C6Fn(f))
                null
            } catch (t: Throwable) {
                t
            }
            (e is IllegalStateException && e.message!!.startsWith("There is no known way to slumber")) shouldEqualStrictly
                    true
        }
    }
})
