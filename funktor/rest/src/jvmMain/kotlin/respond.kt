package io.peekandpoke.funktor.rest

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.withCharset
import io.ktor.server.application.ApplicationCall
import io.ktor.server.plugins.origin
import io.ktor.server.request.httpMethod
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.peekandpoke.funktor.core.kontainerOrNull
import io.peekandpoke.funktor.core.metrics.RequestMetricsProvider
import io.peekandpoke.funktor.rest.auth.AuthRule
import io.peekandpoke.funktor.rest.auth.refusedSession
import io.peekandpoke.ultra.common.network.NetworkUtils
import io.peekandpoke.ultra.remote.ApiResponse
import java.time.Instant

/**
 * The name of the server
 */
private val server = NetworkUtils.getHostNameOrDefault()

/**
 * Sends an [ApiResponse]
 */
suspend fun <T : Any?> ApplicationCall.apiRespond(response: T) {

    when (response) {
        is ApiResponse<*> -> {
            // Base content
            val enriched = enrichApiResponseWithInsights(response)

            val serialized = restCodec.serialize(enriched) ?: ""

            respondBytes(
                contentType = ContentType.Application.Json.withCharset(Charsets.UTF_8),
                status = HttpStatusCode.fromValue(response.status.value),
                bytes = serialized.encodeToByteArray(),
            )
        }

        else -> respond(response ?: Unit)
    }
}

/**
 * Responds 401. When the caller's session was refused ([refusedSession]), the envelope's first error message is its
 * code (`session_ended` / `session_stale`) and `WWW-Authenticate` names it too.
 */
suspend fun <T : Any?> ApplicationCall.apiRespondUnauthorized(
    method: HttpMethod,
    uri: String,
    failedRules: List<AuthRule<*, *>>,
) {

    // The token was valid but its session was refused: the client learns why (refresh, or sign in again)
    val refused = refusedSession?.code

    if (refused != null) {
        response.headers.append(
            HttpHeaders.WWWAuthenticate,
            "Bearer error=\"invalid_token\", error_description=\"$refused\"",
        )
    }

    val response = ApiResponse.unauthorized<T>()
        .let { if (refused != null) it.withError(refused) else it }
        .withError("Access to the resource '${method.value} $uri' is not authorized.")
        .let {
            // Which rules failed is a diagnostic: for a superuser caller only, as on the error path (ULTRA-00053)
            when (ApiStatusPages.exposesDiagnostics(this)) {
                true -> {
                    it.withInfo(
                        "Failed auth rules: " + failedRules.joinToString(" AND ") { failed -> failed.description }
                    )
                }

                else -> it
            }
        }

    apiRespond(response)
}

/** Enriches an [ApiResponse] with server timing, URL, and profiling insights. */
fun <T : Any?> ApplicationCall.enrichApiResponseWithInsights(response: ApiResponse<T>): ApiResponse<T> {

    val metrics = kontainerOrNull?.getOrNull(RequestMetricsProvider::class)

    return response.withInsights(
        ApiResponse.Insights(
            ts = Instant.now().epochSecond,
            method = request.httpMethod.value,
            url = "${request.origin.scheme}://${request.origin.serverHost}:${request.origin.serverPort}${request.origin.uri}",
            server = server,
            status = response.status,
            durationMs = metrics?.getRequestDurationInMs(),
        )
    )
}
