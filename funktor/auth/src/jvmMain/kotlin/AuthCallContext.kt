package io.peekandpoke.funktor.auth

import io.ktor.http.HttpHeaders
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.principal
import io.ktor.server.plugins.origin
import io.peekandpoke.funktor.rest.auth.Caller
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

/**
 * What the auth API knows about the request, handed to the realm through the coroutine context so no public
 * signature has to carry it: the client's [userAgent] and [ipAddress] (information on a new session row) and the
 * caller's own [sessionId] (the session a password change keeps).
 */
class AuthCallContext(
    val userAgent: String?,
    val ipAddress: String?,
    val sessionId: String?,
) : AbstractCoroutineContextElement(Key) {

    companion object Key : CoroutineContext.Key<AuthCallContext> {
        /** The context of [call]. */
        fun of(call: ApplicationCall): AuthCallContext = AuthCallContext(
            userAgent = call.request.headers[HttpHeaders.UserAgent],
            // The peer's address as ktor resolved it: behind a proxy, the client's only when the app installs
            // ktor's forwarded-headers plugin (XForwardedHeaders / ForwardedHeaders); otherwise the proxy's
            ipAddress = call.request.origin.remoteAddress,
            sessionId = (call.principal<Caller>() as? Caller.JwtCaller)?.payload?.sessionIdClaim(),
        )

        /** The context of the running auth call, or null outside one. */
        suspend fun current(): AuthCallContext? = coroutineContext[Key]
    }

    /** Never renders the session id. */
    override fun toString(): String = "AuthCallContext(userAgent=$userAgent, ipAddress=$ipAddress)"
}
