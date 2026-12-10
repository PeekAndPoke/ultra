package io.peekandpoke.funktor.rest

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldMatch
import io.peekandpoke.funktor.core.broker.CouldNotConvertException
import io.peekandpoke.ultra.common.HasClientMessage

// What an error answer may say of its cause (ULTRA-00053, disclosure model C). End to end, with the superuser gate:
// `ErrorDisclosureE2eSpec` in funktor/all.
class ApiStatusPagesSpec : StringSpec({

    class Declared(override val clientMessage: String) : RuntimeException("Secret-Marker-4711 internal"), HasClientMessage

    "a cause without HasClientMessage shows the generic text, never its own message" {
        val cause = IllegalStateException("Input value: {password=Secret-Marker-4711}")

        ApiStatusPages.clientMessageOf(cause) shouldBe ApiStatusPages.GENERIC_ERROR_MESSAGE
    }

    "a cause with HasClientMessage shows its client message, not its message" {
        ApiStatusPages.clientMessageOf(Declared("The thing could not be done")) shouldBe "The thing could not be done"
    }

    "a parameter that cannot be converted names the parameter and the format, never the value" {
        val inner = CouldNotConvertException.expecting("a time like '13:45'")
        val cause = CouldNotConvertException.forParameter("at", inner)

        ApiStatusPages.clientMessageOf(cause) shouldBe "Parameter 'at' must be a time like '13:45'"
    }

    "a parameter whose cause declares a client message but no format names the parameter and that message" {
        val inner = CouldNotConvertException(message = "Secret-Marker-4711", clientMessage = "Use one of: day, week")
        val cause = CouldNotConvertException.forParameter("range", inner)

        ApiStatusPages.clientMessageOf(cause) shouldBe "Parameter 'range': Use one of: day, week"
    }

    "a parameter whose cause declares nothing names the parameter only" {
        val cause = CouldNotConvertException.forParameter("range", CouldNotConvertException("Secret-Marker-4711"))

        ApiStatusPages.clientMessageOf(cause) shouldBe "Parameter 'range' could not be parsed"
    }

    "a CouldNotConvertException that names nothing shows the default text" {
        // A literal: the constant could change unnoticed
        ApiStatusPages.clientMessageOf(CouldNotConvertException("Secret-Marker-4711")) shouldBe
                "A request parameter could not be parsed"
    }

    "an error id is 12 lowercase hex characters, fresh each time" {
        val ids = (1..1000).map { ApiStatusPages.newErrorId() }

        ids.forEach { it shouldMatch Regex("^[0-9a-f]{12}$") }
        ids.toSet() shouldHaveSize 1000
    }
})
