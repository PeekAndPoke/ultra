package io.peekandpoke.funktor.rest

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.createRouteScopedPlugin
import io.ktor.server.application.hooks.CallFailed
import io.ktor.server.plugins.NotFoundException
import io.ktor.server.request.uri
import io.ktor.server.routing.Route
import io.ktor.util.cio.ChannelWriteException
import io.ktor.utils.io.CancellationException
import io.ktor.utils.io.ClosedByteChannelException
import io.peekandpoke.funktor.core.broker.CouldNotConvertException
import io.peekandpoke.funktor.core.kontainerOrNull
import io.peekandpoke.funktor.core.logBadRequest
import io.peekandpoke.funktor.core.logInternalError
import io.peekandpoke.funktor.core.logNotFound
import io.peekandpoke.ultra.common.HasClientMessage
import io.peekandpoke.ultra.remote.ApiResponse
import io.peekandpoke.ultra.security.user.UserProvider
import kotlinx.coroutines.delay
import java.io.IOException
import java.security.SecureRandom
import kotlin.random.Random

/** Ktor status page handlers that map exceptions to typed [ApiResponse] errors. */
object ApiStatusPages {

    /** Shown for any cause that does not declare a [HasClientMessage]. */
    const val GENERIC_ERROR_MESSAGE = "An internal error occurred. Please quote the error id when reporting it."

    private val random = SecureRandom()

    /** A fresh error id: 12 random hex characters, opaque, findable in the log. */
    fun newErrorId(): String = ByteArray(6).also { random.nextBytes(it) }.joinToString("") { "%02x".format(it) }

    /**
     * Whether the caller may see an error's stack trace: only a superuser, in every environment (disclosure model C,
     * ULTRA-00055). Never throws, as the error path must not lose the original error; a failing lookup is a no.
     */
    fun exposesDiagnostics(call: ApplicationCall): Boolean = try {
        call.kontainerOrNull?.getOrNull(UserProvider::class)?.invoke()?.permissions?.isSuperUser == true
    } catch (_: Throwable) {
        false
    }

    /** What an error answer may say of its [cause]: its [HasClientMessage.clientMessage], or the generic text. */
    fun clientMessageOf(cause: Throwable): String = when (cause) {
        is HasClientMessage -> cause.clientMessage
        else -> GENERIC_ERROR_MESSAGE
    }

    fun isClientError(cause: Throwable): Boolean {
        return cause is ChannelWriteException ||
                cause is CancellationException ||
                cause is ClosedByteChannelException ||
                (cause is IOException && cause.message == "Ping timeout")
    }

    /** Sets the [errorId] and, for a superuser caller only, adds the stack trace of [cause]. */
    private fun <T> ApiResponse<T>.withDiagnostics(call: ApplicationCall, cause: Throwable, errorId: String): ApiResponse<T> =
        withErrorId(errorId).let {
            when (exposesDiagnostics(call)) {
                true -> it.withInfo(cause.stackTraceToString())
                else -> it
            }
        }

    fun Route.installApiStatusPages() {

        val plugin = createRouteScopedPlugin("API-Status-Pages") {

            on(CallFailed) { call, cause ->
                try {
                    when {
                        // The client closed the connection. We ignore this and do not log anything
                        isClientError(cause) -> {
                            // we do nothing
                            call.respond(HttpStatusCode.NoContent, null)
                        }

                        cause is CouldNotConvertException -> {
                            val errorId = newErrorId()
                            call.logBadRequest(cause = cause, errorId = errorId)

                            call.apiRespond(
                                ApiResponse.badRequest<Any>()
                                    .withError(clientMessageOf(cause))
                                    .withDiagnostics(call, cause, errorId)
                            )
                        }

                        cause is NotFoundException -> {
                            val errorId = newErrorId()
                            logNotFoundWithHint(call, cause, errorId)

                            call.apiRespond(
                                ApiResponse.notFound<Any>()
                                    .withError("The Resource '${call.request.uri}' was not found")
                                    // A 404 is no failure to diagnose: the id, but no stack trace for anyone. Its one
                                    // message is the shape clients key on (ULTRA-00190 insights switched off).
                                    .withErrorId(errorId)
                            )
                        }

                        else -> {
                            val errorId = newErrorId()
                            call.logInternalError(cause = cause, errorId = errorId)

                            call.apiRespond(
                                ApiResponse.internalServerError<Any>()
                                    .withError("The request '${call.request.uri}' cause an internal server error")
                                    .withError(clientMessageOf(cause))
                                    .withDiagnostics(call, cause, errorId)
                            )
                        }
                    }
                } catch (_: Throwable) {
                    // ignore it
                }
            }
        }

        install(plugin)
    }

    private val attackBlackList = mapOf<String, (ApplicationCall) -> Boolean>(
        "uri starts with /wp-admin" to {
            it.request.uri.startsWith("wp-admin") || it.request.uri.startsWith("/wp-admin")
        },
        "uri ends with .php" to {
            it.request.uri.endsWith(".php")
        },
        "uri contains .well-known" to {
            it.request.uri.contains(".well-known")
        },
    )

    suspend fun logNotFoundWithHint(call: ApplicationCall, cause: Throwable?, errorId: String? = null) {
        val attack = attackBlackList.entries.firstOrNull { (_, v) -> v(call) }

        // If we detect an attack uri we let the attacker wait a bit
        attack?.let { delay(500 + Random.nextLong(-100, 100)) }

        call.logNotFound(cause = cause, hint = attack?.key?.let { "Attack detected: $it" }, errorId = errorId)
    }
}
