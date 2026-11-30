package io.peekandpoke.karango.aql

import io.kotest.assertions.throwables.shouldNotThrowAny
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.peekandpoke.ultra.common.model.Redacted
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private data class AqlPrinterSample(val name: String, val age: Int)

/** Bind values reach [AqlPrinter] raw; `raw` must slumber them before rendering (ULTRA-00173). */
class AqlPrinterSpec : StringSpec({

    fun rawOf(value: Any?): String = AqlPrinter().value("p", value).build().raw

    "a structured bind value renders as a JSON object, not as the string of its toString()" {
        val raw = rawOf(AqlPrinterSample(name = "x", age = 3))

        Json.parseToJsonElement(raw) shouldBe buildJsonObject {
            put("name", "x")
            put("age", 3)
        }
    }

    "a Map with non-String keys does not throw" {
        val raw = shouldNotThrowAny { rawOf(mapOf(1 to "a", 2 to "b")) }

        // Neither the slumbered nor the raw value converts to a tree here, so the toString() fallback applies.
        // The point is only that the debug printer degrades to valid JSON instead of throwing.
        shouldNotThrowAny { Json.parseToJsonElement(raw) }
    }

    "a Redacted<String> bind value renders as the placeholder" {
        val raw = rawOf(Redacted("top-secret"))

        Json.parseToJsonElement(raw) shouldBe JsonPrimitive(Redacted.PLACEHOLDER)
        raw shouldNotContain "top-secret"
    }
})
