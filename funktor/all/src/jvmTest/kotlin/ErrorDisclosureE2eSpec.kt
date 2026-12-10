package io.peekandpoke.funktor

import io.kotest.assertions.assertSoftly
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldMatch
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.peekandpoke.funktor.inspect.logging.api.LogEntryModel
import io.peekandpoke.funktor.logging.api.LoggingApi
import io.peekandpoke.funktor.logging.api.LoggingApiFeature
import io.peekandpoke.funktor.rest.ApiStatusPages
import io.peekandpoke.funktor.testing.matrixTest2d
import io.peekandpoke.ultra.log.LogLevel
import io.peekandpoke.ultra.model.Message
import io.peekandpoke.ultra.model.Paged
import io.peekandpoke.ultra.remote.ApiResponse
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * What an error answer discloses (ULTRA-00053, ULTRA-00055, disclosure model C), over real routes and both databases.
 *
 * Every error answer carries a generic or client-safe message and an error id; only a superuser caller also gets the
 * stack trace; the log entry carries the id and the inspect logging API finds it. The same in every environment:
 * each case runs in a production and in a test app ([ErrorDisclosureProdE2eSpec], [ErrorDisclosureTestE2eSpec]).
 */
abstract class ErrorDisclosureE2eSpec(private val environment: String) : FunktorApiSpec(errorDisclosureApp(environment)) {

    private val capture by service(Ed0CapturingAppender::class)
    private val loggingApi by service(LoggingApiFeature::class)

    private val secret get() = Ed0Api.secret

    enum class Caller { ANONYMOUS, REGULAR, SUPERUSER }

    private fun tokenOf(caller: Caller): String? = when (caller) {
        Caller.ANONYMOUS -> null
        Caller.REGULAR -> regularUserToken
        Caller.SUPERUSER -> superUserToken
    }

    class Answer(val status: HttpStatusCode, val body: String, val response: ApiResponse<String>) {
        val messages: List<Pair<Message.Type, String>> = response.messages.orEmpty().map { it.type to it.text }
    }

    private suspend fun fetch(caller: Caller, uri: String): Answer {
        var answer: Answer? = null

        apiApp {
            authenticate(tokenOf(caller)) {
                request(HttpMethod.Get, uri) {
                    answer = Answer(status = status, body = bodyAsText(), response = apiResponse<String>())
                }
            }
        }

        return answer.shouldNotBeNull()
    }

    private fun Answer.shouldCarryAnErrorId() {
        response.errorId.shouldNotBeNull() shouldMatch Regex("^[0-9a-f]{12}$")
    }

    /** No trace of the cause in the whole body: the query, the path, class names, the stored value, a stack. */
    private fun Answer.shouldDiscloseNothing() {
        assertSoftly {
            listOf(
                secret, "FOR d IN", "FILTER", "Error while querying", "AQL query failed", "/var/lib",
                "java.", "io.peekandpoke.", "Exception", "\tat ",
            ).forEach { body shouldNotContain it }
        }
    }

    private fun Answer.shouldShowTheStackTraceOf(exceptionClass: String) {
        withClue("a superuser's answer carries the stack trace") {
            messages.filter { it.first == Message.Type.info }.joinToString("\n") { it.second } shouldContain
                    exceptionClass
        }
    }

    private fun internalError(uri: String) = Message.Type.error to "The request '$uri' cause an internal server error"

    private fun notFound(uri: String) = Message.Type.error to "The Resource '$uri' was not found"

    private val generic = Message.Type.error to ApiStatusPages.GENERIC_ERROR_MESSAGE

    private fun dbUri(backend: Ed0Backend) = "/_/e2e/errors/db/$backend"

    /** The persisted entries the inspect logging API finds for [errorId], once the asynchronous appender wrote one. */
    private suspend fun findLogged(errorId: String): List<LogEntryModel> {
        var found: List<LogEntryModel> = emptyList()

        withTimeoutOrNull(10.seconds) {
            while (found.isEmpty()) {
                apiApp {
                    authenticate(superUserToken) {
                        loggingApi.logging.list(LoggingApi.ListParam(search = errorId, minLevel = LogLevel.INFO)) {
                            status shouldBe HttpStatusCode.OK
                            found = apiResponseData<Paged<LogEntryModel>>()?.items.orEmpty()
                        }
                    }
                }
                if (found.isEmpty()) delay(25.milliseconds)
            }
        }

        return found
    }

    init {
        "In environment '$environment'" - {

            for (caller in listOf(Caller.ANONYMOUS, Caller.REGULAR)) {
                "$caller" - {
                    "an internal error: the generic text and an error id, nothing of the cause" {
                        val answer = fetch(caller, Ed0Api.INTERNAL_URI)

                        answer.status shouldBe HttpStatusCode.InternalServerError
                        answer.shouldCarryAnErrorId()
                        answer.messages shouldBe listOf(internalError(Ed0Api.INTERNAL_URI), generic)
                        answer.shouldDiscloseNothing()
                    }

                    "a cause with a client message: that message, not its own" {
                        val answer = fetch(caller, Ed0Api.DECLARED_URI)

                        answer.status shouldBe HttpStatusCode.InternalServerError
                        answer.shouldCarryAnErrorId()
                        answer.messages shouldBe listOf(
                            internalError(Ed0Api.DECLARED_URI),
                            Message.Type.error to Ed0Api.DECLARED_TEXT,
                        )
                        answer.shouldDiscloseNothing()
                    }

                    "a URL parameter that cannot be converted: a 400 naming the parameter and the format, not the value" {
                        val value = "Ed0-Value-4711"
                        val answer = fetch(caller, "/_/e2e/errors/time/$value")

                        answer.status shouldBe HttpStatusCode.BadRequest
                        answer.shouldCarryAnErrorId()
                        answer.messages shouldBe listOf(
                            Message.Type.error to "Parameter 'at' must be a time like '13:45' or '13:45:00'",
                        )
                    }

                    "a 404: its one message and an error id" {
                        val answer = fetch(caller, Ed0Api.NOT_FOUND_URI)

                        answer.status shouldBe HttpStatusCode.NotFound
                        answer.shouldCarryAnErrorId()
                        answer.messages shouldBe listOf(notFound(Ed0Api.NOT_FOUND_URI))
                        answer.shouldDiscloseNothing()
                    }

                    "a 401 names no failed rule" {
                        val answer = fetch(caller, Ed0ForbiddenApi.URI)

                        answer.status shouldBe HttpStatusCode.Unauthorized
                        answer.body shouldNotContain "Failed auth rules"
                        answer.body shouldNotContain "Forbidden to everyone"
                    }

                    "a driver error" - {
                        matrixTest2d<Ed0Backend, Unit> {
                            dim1(Ed0Backend.entries)
                            dim2(listOf(Unit))

                            default("is the generic text and an error id") { backend, _ ->
                                "$backend" {
                                    val answer = fetch(caller, dbUri(backend))

                                    answer.status shouldBe HttpStatusCode.InternalServerError
                                    answer.shouldCarryAnErrorId()
                                    answer.messages shouldBe listOf(internalError(dbUri(backend)), generic)
                                    answer.shouldDiscloseNothing()
                                }
                            }
                        }
                    }
                }
            }

            "SUPERUSER" - {
                "an internal error: the generic text, the error id and the stack trace" {
                    val answer = fetch(Caller.SUPERUSER, Ed0Api.INTERNAL_URI)

                    answer.status shouldBe HttpStatusCode.InternalServerError
                    answer.shouldCarryAnErrorId()
                    answer.messages.take(2) shouldBe listOf(internalError(Ed0Api.INTERNAL_URI), generic)
                    answer.shouldShowTheStackTraceOf("java.lang.IllegalStateException")
                }

                "a URL parameter that cannot be converted: the 400 and the stack trace" {
                    val answer = fetch(Caller.SUPERUSER, "/_/e2e/errors/time/Ed0-Value-4711")

                    answer.status shouldBe HttpStatusCode.BadRequest
                    answer.shouldCarryAnErrorId()
                    answer.shouldShowTheStackTraceOf("CouldNotConvertException")
                }

                "a 404: the same one message and an error id, no stack trace (its shape is what clients key on)" {
                    val answer = fetch(Caller.SUPERUSER, Ed0Api.NOT_FOUND_URI)

                    answer.status shouldBe HttpStatusCode.NotFound
                    answer.shouldCarryAnErrorId()
                    answer.messages shouldBe listOf(notFound(Ed0Api.NOT_FOUND_URI))
                }

                "a 401 names the failed rules" {
                    val answer = fetch(Caller.SUPERUSER, Ed0ForbiddenApi.URI)

                    answer.status shouldBe HttpStatusCode.Unauthorized
                    answer.messages shouldContainInfo "Failed auth rules: Forbidden to everyone"
                }

                "a driver error" - {
                    matrixTest2d<Ed0Backend, Unit> {
                        dim1(Ed0Backend.entries)
                        dim2(listOf(Unit))

                        default("carries the driver's exception in the stack trace") { backend, _ ->
                            "$backend" {
                                val answer = fetch(Caller.SUPERUSER, dbUri(backend))

                                answer.status shouldBe HttpStatusCode.InternalServerError
                                answer.shouldCarryAnErrorId()
                                answer.shouldShowTheStackTraceOf(
                                    when (backend) {
                                        Ed0Backend.KARANGO -> "KarangoQueryException"
                                        Ed0Backend.MONKO -> "MonkoQueryException"
                                    }
                                )
                            }
                        }
                    }
                }
            }

            "the error id" - {
                "is fresh for every failure" {
                    val first = fetch(Caller.ANONYMOUS, Ed0Api.INTERNAL_URI).response.errorId
                    val second = fetch(Caller.ANONYMOUS, Ed0Api.INTERNAL_URI).response.errorId

                    first.shouldNotBeNull() shouldNotBe second
                }

                for ((what, uri) in listOf(
                    "an internal error" to Ed0Api.INTERNAL_URI,
                    "a 400" to "/_/e2e/errors/time/Ed0-Value-4711",
                )) {
                    "of $what names its log entry, which the inspect logging API finds by the id" {
                        capture.lines.clear()

                        val errorId = fetch(Caller.ANONYMOUS, uri).response.errorId.shouldNotBeNull()

                        withClue("the app log") {
                            val logged = withTimeoutOrNull(5.seconds) {
                                var lines = emptyList<String>()
                                while (lines.isEmpty()) {
                                    lines = capture.lines.filter { it.contains("Error-Id: $errorId") }
                                    if (lines.isEmpty()) delay(25.milliseconds)
                                }
                                lines
                            }

                            logged.orEmpty() shouldHaveSize 1
                        }

                        val found = findLogged(errorId)

                        withClue("the persisted log, searched by the id as the inspect UI does") {
                            found shouldHaveSize 1
                            found.single().message.shouldNotBeNull() shouldContain uri
                        }
                    }
                }
            }
        }
    }

    private infix fun List<Pair<Message.Type, String>>.shouldContainInfo(text: String) {
        withClue("an info message '$text' in $this") {
            any { it.first == Message.Type.info && it.second == text } shouldBe true
        }
    }
}

/** The disclosure in production. */
class ErrorDisclosureProdE2eSpec : ErrorDisclosureE2eSpec("prod")

/** The very same disclosure in a test environment: no environment gate. */
class ErrorDisclosureTestE2eSpec : ErrorDisclosureE2eSpec("test")
