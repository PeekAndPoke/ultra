package io.peekandpoke.ultra.slumber.adjudication

import io.kotest.core.spec.style.StringSpec
import io.peekandpoke.ultra.slumber.AwakerException
import io.peekandpoke.ultra.slumber.Codec
import io.peekandpoke.ultra.slumber.SlumberException
import io.peekandpoke.ultra.slumber.awake
import io.peekandpoke.ultra.slumber.matrix.shouldEqualStrictly
import io.peekandpoke.ultra.slumber.slumber
import java.nio.file.Path
import java.sql.Timestamp
import java.util.Date
import java.util.SortedMap
import java.util.TreeMap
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

    "P1A-2 P1B-3 P4A-11 C5: a data class that is an Iterable round-trips" {
        knownDefect("P1A-2", AwakerException::class) {
            codec.awake(C6Page::class, codec.slumber(C6Page(listOf("a"), 7))) shouldEqualStrictly C6Page(listOf("a"), 7)
        }

        // Today: written as a bare list: total is gone.
        codec.slumber(C6Page(listOf("a"), 7)) shouldEqualStrictly listOf("a")
    }

    "P1A-2 C5: a data class that is a Map round-trips" {
        knownDefect("P1A-2", AwakerException::class) {
            codec.awake(C6Bag::class, codec.slumber(C6Bag(mapOf("a" to 1), 7))) shouldEqualStrictly
                    C6Bag(mapOf("a" to 1), 7)
        }

        // Today:
        codec.slumber(C6Bag(mapOf("a" to 1), 7)) shouldEqualStrictly mapOf("a" to 1)
    }

    "P1B-3 P4A-11: an IntRange field round-trips" {
        knownDefect("P1B-3", IllegalStateException::class) {
            codec.awake(C6Filter::class, codec.slumber(C6Filter(1..3))) shouldEqualStrictly C6Filter(1..3)
        }

        // Today: expanded element by element, and no awaker back.
        codec.slumber(C6Filter(1..3)) shouldEqualStrictly mapOf("r" to listOf(1, 2, 3))
    }

    "P1B-3 P4A-11: a java.nio.file.Path field does not overflow the stack" {
        // A one-name path iterates to itself. Fixed in F2 by the depth limit: a SlumbererException at 257 levels.
        // The clear error naming the type (decision 46) is F5's.
        try {
            codec.slumber(C6PathBox(Path.of("a")))
        } catch (_: Exception) {
            // a clean refusal is fine
        } catch (_: SlumberException) {
            // a clean refusal is fine
        }
    }

    // Declared collection types other than List, Set, Map, Iterable and Array have no awaker.
    listOf<Triple<String, KType, Any>>(
        Triple("ArrayList<Int>", typeOf<ArrayList<Int>>(), arrayListOf(1)),
        Triple("Collection<Int>", typeOf<Collection<Int>>(), listOf(1)),
        Triple("MutableCollection<Int>", typeOf<MutableCollection<Int>>(), mutableListOf(1)),
        Triple("HashSet<Int>", typeOf<HashSet<Int>>(), hashSetOf(1)),
        Triple("LinkedHashSet<Int>", typeOf<LinkedHashSet<Int>>(), linkedSetOf(1)),
        Triple("HashMap<String, Int>", typeOf<HashMap<String, Int>>(), hashMapOf("a" to 1)),
        Triple("LinkedHashMap<String, Int>", typeOf<LinkedHashMap<String, Int>>(), linkedMapOf("a" to 1)),
        Triple("SortedMap<String, Int>", typeOf<SortedMap<String, Int>>(), TreeMap(mapOf("a" to 1))),
    ).forEach { (name, type, value) ->
        "P1A-2c P1B-6 P4A-F1 C3: a declared $name round-trips" {
            knownDefect("P1B-6/C3", IllegalStateException::class) {
                // slumbered by runtime class, as a field would be
                codec.awake(type, codec.slumber(value)) shouldEqualStrictly value
            }
        }
    }

    // ULTRA-00383: an interface a raw scalar implements (CharSequence) is read with an instance check.
    "P1A-2c P1B-6 P4A-F1 C3: a declared CharSequence round-trips" {
        codec.awake(typeOf<CharSequence>(), codec.slumber("a")) shouldEqualStrictly "a"
    }

    "P4A-7: Map<*, Int> keeps an Int key an Int" {
        knownDefect("P4A-7") {
            codec.awake(typeOf<Map<*, Int>>(), mapOf(2 to 1)) shouldEqualStrictly mapOf(2 to 1)
        }
    }

    "P5A-5: a java.sql.Timestamp in a Date field slumbers like a Date" {
        knownDefect("P5A-5", IllegalStateException::class) {
            codec.slumber(C6DateBox(Timestamp(0))) shouldEqualStrictly codec.slumber(C6DateBox(Date(0)))
        }
    }

    // Pinned today /////////////////////////////////////////////////////////////////////////////////////////////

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
