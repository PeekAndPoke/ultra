package io.peekandpoke.funktor.core

import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.log
import io.ktor.server.plugins.origin
import io.peekandpoke.ultra.log.Log
import io.peekandpoke.ultra.log.LogLevel

/** Logs a 404 not-found event: request details, optional hint, the [cause] with its trace, the [errorId]. */
fun ApplicationCall.logNotFound(cause: Throwable? = null, hint: String? = null, errorId: String? = null) {
    val content = listOfNotNull(
        "Not found '${request.methodAndUrl()}'",
        errorIdLine(errorId),
        hint?.let { "-> Hint: $it" },
        "X-Forwarded-For: ${this.request.headers["X-Forwarded-For"] ?: ""}",
        "Referrer: ${this.request.headers["Referer"] ?: ""}",
        "IP: ${request.origin.remoteHost}",
        cause?.let { "Cause: ${it.message}" }
    ).joinToString("\n")

    // With the throwable, so the entry the error id finds holds the full trace
    when (val log = kontainerOrNull?.getOrNull(Log::class)) {
        null -> {
            application.log.info(content, cause)
        }

        else -> {
            log.log(LogLevel.INFO, content, cause)
        }
    }
}

/** Logs a 400 bad-request event: request details, the [cause] with its trace, the [errorId]. */
fun ApplicationCall.logBadRequest(cause: Throwable? = null, errorId: String? = null) {
    val content = listOfNotNull(
        "Bad Request '${request.methodAndUrl()}'",
        errorIdLine(errorId),
        "X-Forwarded-For: ${this.request.headers["X-Forwarded-For"] ?: ""}",
        "Referrer: ${this.request.headers["Referer"] ?: ""}",
        "IP: ${request.origin.remoteHost}",
        cause?.let { "Cause: ${it.message}" }
    ).joinToString("\n")

    // With the throwable, so the entry the error id finds holds the full trace
    when (val log = kontainerOrNull?.getOrNull(Log::class)) {
        null -> {
            application.log.info(content, cause)
        }

        else -> {
            log.log(LogLevel.INFO, content, cause)
        }
    }
}

/** Logs a 500 internal-error event with request details and cause. */
fun ApplicationCall.logInternalError(cause: Throwable? = null) {
    logInternalError(null, cause)
}

/** Logs a 500 internal-error event with optional message, request details, cause, and the [errorId] of the answer. */
fun ApplicationCall.logInternalError(message: String? = null, cause: Throwable? = null, errorId: String? = null) {
    val content = listOfNotNull(
        "Internal Error '${request.methodAndUrl()}'",
        errorIdLine(errorId),
        message,
        "X-Forwarded-For: ${this.request.headers["X-Forwarded-For"] ?: ""}",
        "Referrer: ${this.request.headers["Referer"] ?: ""}",
        "IP: ${request.origin.remoteHost}",
    ).joinToString("\n")

    when (val log = kontainerOrNull?.getOrNull(Log::class)) {
        null -> {
            application.log.error(content, cause)
        }

        else -> {
            log.log(LogLevel.ERROR, content, cause)
        }
    }
}

/** The log line naming the error id an answer carries, so the entry is found by searching for the id. */
private fun errorIdLine(errorId: String?): String? = errorId?.let { "Error-Id: $it" }
