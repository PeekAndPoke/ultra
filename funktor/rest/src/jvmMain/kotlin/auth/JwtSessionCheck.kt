package io.peekandpoke.funktor.rest.auth

import io.ktor.server.application.ApplicationCall
import io.ktor.server.routing.RoutingCall
import io.ktor.server.routing.RoutingPipelineCall
import io.ktor.util.AttributeKey
import io.peekandpoke.funktor.core.kontainerOrNull
import io.peekandpoke.funktor.rest.FunktorRouteAttributes
import io.peekandpoke.ultra.common.TypedKey
import io.peekandpoke.ultra.security.jwt.JwtPayload

/**
 * The per-request session check of a verified JWT, run by [jwtCaller] after `validate`. Optional: a kontainer without
 * one checks nothing; a call without a kontainer is refused. Funktor auth fills it (revocable sessions, ULTRA-00136).
 *
 * A token whose session is not [Verdict.Live] authenticates nobody: the request falls through to the next provider
 * (anonymous), and a 401 it then gets carries [Verdict.code], see [refusedSession]. The one exception: a [Verdict.Stale]
 * token still authenticates on a route marked with [AcceptsStaleSessionKey] (refresh, sign-out), so the client can
 * recover or leave.
 */
interface JwtSessionCheck {

    enum class Verdict(
        /** The code a 401 carries: the text of an error message in the envelope, and the `WWW-Authenticate` description. */
        val code: String?,
    ) {
        /** The session lives and the token is current. */
        Live(null),

        /** The session lives, but its permissions changed since the token was minted: refresh. */
        Stale("session_stale"),

        /** The session is gone, revoked or expired, or the token names none: sign in again. */
        Ended("session_ended"),
    }

    /** The verdict on the session of the verified [payload]. */
    suspend fun check(call: ApplicationCall, payload: JwtPayload): Verdict

    companion object {
        /** Where [jwtCaller] leaves the verdict of a refused session for the 401. */
        val RefusedSessionKey = AttributeKey<Verdict>("funktor.rest.auth.refused-session")

        /** A route attribute: a [Verdict.Stale] token still authenticates here. */
        val AcceptsStaleSessionKey = TypedKey<Boolean>("AcceptsStaleSession")
    }
}

/** The verdict of the session this call's token was refused for, or null. */
val ApplicationCall.refusedSession: JwtSessionCheck.Verdict?
    get() = attributes.getOrNull(JwtSessionCheck.RefusedSessionKey)

/** Runs the kontainer's [JwtSessionCheck] on [caller]: the caller when its session may act here, null otherwise. */
internal suspend fun ApplicationCall.sessionChecked(caller: Caller.JwtCaller): Caller.JwtCaller? {
    // No kontainer: whether a check exists cannot be known, so the token is refused rather than trusted
    val kontainer = kontainerOrNull ?: run {
        attributes.put(JwtSessionCheck.RefusedSessionKey, JwtSessionCheck.Verdict.Ended)
        return null
    }

    // A kontainer without a check: sessions are not revocable in this app
    val check = kontainer.getOrNull(JwtSessionCheck::class) ?: return caller

    val verdict = check.check(this, caller.payload)

    return when {
        verdict == JwtSessionCheck.Verdict.Live -> caller
        verdict == JwtSessionCheck.Verdict.Stale && routeAcceptsStaleSession() -> caller
        else -> {
            attributes.put(JwtSessionCheck.RefusedSessionKey, verdict)
            null
        }
    }
}

private fun ApplicationCall.routeAcceptsStaleSession(): Boolean {
    val node = when (this) {
        is RoutingPipelineCall -> route
        is RoutingCall -> route
        else -> null
    }

    return node?.attributes?.getOrNull(FunktorRouteAttributes)?.get(JwtSessionCheck.AcceptsStaleSessionKey) == true
}
