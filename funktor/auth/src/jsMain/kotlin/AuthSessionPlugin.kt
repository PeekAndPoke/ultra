package io.peekandpoke.funktor.auth

import io.ktor.client.plugins.api.Send
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.util.AttributeKey
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.JsonPrimitive

/** Configuration of [FunktorAuthSession]. */
class FunktorAuthSessionConfig {
    /** The auth state whose session the client's requests carry; read per answer, so it may be built later. */
    var authState: (() -> AuthState<*>)? = null
}

/**
 * Answers a session the server refused (ULTRA-00136), for every API client built on this `HttpClient`:
 * - 401 `session_stale` (permissions changed): refreshes once ([AuthState.refreshStaleSession]) and sends the
 *   request again with the new token;
 * - 401 `session_ended` (revoked, expired, signed out elsewhere): signs out ([AuthState.sessionEnded]), which sends
 *   the user to the login page.
 *
 * Only for the session's own token: a request that carried another one is left alone.
 *
 * ```kotlin
 * HttpClient {
 *     install(FunktorAuthSession) { authState = { State.auth } }
 *     defaultRequest { tokenProvider()?.let { header(HttpHeaders.Authorization, "Bearer $it") } }
 * }
 * ```
 */
val FunktorAuthSession = createClientPlugin("FunktorAuthSession", ::FunktorAuthSessionConfig) {
    val authState = pluginConfig.authState

    on(Send) { request ->
        val call = proceed(request)

        if (call.response.status != HttpStatusCode.Unauthorized) return@on call

        val auth = authState?.invoke() ?: return@on call
        val sent = request.headers[HttpHeaders.Authorization]?.removePrefix("Bearer ")

        // Not this session's token: not ours to act on
        if (sent == null || sent != auth().bearerToken) return@on call

        when (sessionRefusalOf(call.response.bodyAsText())) {
            SESSION_ENDED -> {
                auth.sessionEnded()
                call
            }

            SESSION_STALE -> {
                // Once per request; and never for the refresh itself, which the server accepts stale anyway
                val again = !request.attributes.contains(Resent) &&
                        !request.url.buildString().substringBefore("?").endsWith("/refresh-token") &&
                        auth.refreshStaleSession()

                val token = auth().bearerToken

                if (!again || token == null) return@on call

                request.attributes.put(Resent, true)
                request.headers[HttpHeaders.Authorization] = "Bearer $token"

                proceed(request)
            }

            else -> call
        }
    }
}

private const val SESSION_STALE = "session_stale"
private const val SESSION_ENDED = "session_ended"

/** Marks a request [FunktorAuthSession] already sent again. */
private val Resent = AttributeKey<Boolean>("funktor.auth.session.resent")

/** `session_stale` / `session_ended` when the envelope [body] carries one as an error message; null otherwise. */
internal fun sessionRefusalOf(body: String): String? {
    val messages = try {
        (Json.parseToJsonElement(body) as? JsonObject)?.get("messages") as? JsonArray
    } catch (_: Throwable) {
        null
    } ?: return null

    return messages
        .mapNotNull { it as? JsonObject }
        .filter { (it["type"] as? JsonPrimitive)?.contentOrNull == "error" }
        .mapNotNull { (it["text"] as? JsonPrimitive)?.contentOrNull }
        .firstOrNull { it == SESSION_STALE || it == SESSION_ENDED }
}
