package io.peekandpoke.funktor.auth.api

import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.principal
import io.peekandpoke.funktor.auth.AuthCallContext
import io.peekandpoke.funktor.auth.AuthError
import io.peekandpoke.funktor.auth.SessionClaims
import io.peekandpoke.funktor.auth.api.AuthAnswers.refusedWithCode
import io.peekandpoke.funktor.auth.funktorAuth
import io.peekandpoke.funktor.auth.model.AuthSessionModel
import io.peekandpoke.funktor.auth.model.AuthSetPasswordResponse
import io.peekandpoke.funktor.auth.model.AuthSignInResponse
import io.peekandpoke.funktor.auth.model.AuthSignOutResponse
import io.peekandpoke.funktor.auth.model.RealmId
import io.peekandpoke.funktor.auth.sessionIdClaim
import io.peekandpoke.funktor.core.kontainer
import io.peekandpoke.funktor.core.user
import io.peekandpoke.funktor.rest.ApiRoutes
import io.peekandpoke.funktor.rest.acl.UserApiAccessProvider
import io.peekandpoke.funktor.rest.attr
import io.peekandpoke.funktor.rest.auth.Caller
import io.peekandpoke.funktor.rest.auth.JwtSessionCheck
import io.peekandpoke.funktor.rest.docs.codeGen
import io.peekandpoke.funktor.rest.docs.docs
import io.peekandpoke.ultra.remote.ApiResponse
import kotlinx.coroutines.withContext

/**
 * The AUTHENTICATED self-service auth endpoints — any logged-in user managing their OWN session,
 * regardless of realm (the realm is inside the token). The whole group floors `authenticated()`;
 * per-route body checks (e.g. "userId matches the caller") stay in the handlers.
 */
class AuthUserApi : ApiRoutes("login", authFloor = { authenticated() }) {

    val setPassword = AuthApiClient.SetPassword.mount(AuthApiFeature.RealmParam::class) {
        docs {
            name = "Set Password"
        }.codeGen {
            funcName = "setPassword"
        }.handle { params, body ->
            // Let the bots wait a bit
            letTheBotsWait()

            // Check if the current user is able to do the update
            if (user.record.userId != body.userId) {
                return@handle ApiResponse.Companion.forbidden()
            }

            try {
                // The context names the caller's session: a password change ends all the others
                withContext(AuthCallContext.of(call)) { funktorAuth.setPassword(params.realm, body) }
                    .let { ApiResponse.ok(it) }
            } catch (e: AuthError) {
                ApiResponse.badRequest(AuthSetPasswordResponse.failed)
                    .refusedWithCode(funktorAuth, "password change", e)
            }
        }
    }

    val refreshToken = AuthApiClient.RefreshToken.mount(AuthApiFeature.RealmParam::class) {
        docs {
            name = "Refresh Token"
        }.codeGen {
            funcName = "refreshToken"
        }.attr(
            // A stale token (permissions changed) refreshes here; that is how its client recovers
            JwtSessionCheck.AcceptsStaleSessionKey, true,
        ).handle { params ->
            try {
                funktorAuth
                    .refreshToken(
                        realm = params.realm,
                        userId = user.record.userId,
                        expectedUserType = user.record.type,
                        currentOrgId = user.permissions.org,
                        sessionId = call.sessionIdOfCaller(),
                    )
                    .let { ApiResponse.ok(it) }
            } catch (e: AuthError) {
                ApiResponse.forbidden<AuthSignInResponse>()
                    .refusedWithCode(funktorAuth, "token refresh", e)
            }
        }
    }

    val signOut = AuthApiClient.SignOut.mount(AuthApiFeature.RealmParam::class) {
        docs {
            name = "Sign out"
        }.codeGen {
            funcName = "signOut"
        }.attr(
            // A stale token may still end its own session
            JwtSessionCheck.AcceptsStaleSessionKey, true,
        ).handle { params ->
            val sessionId = call.sessionOfCaller(params.realm)
                ?: return@handle ApiResponse.ok(AuthSignOutResponse(success = false))

            funktorAuth.signOut(params.realm, user.record.userId, sessionId)

            ApiResponse.ok(AuthSignOutResponse(success = true))
        }
    }

    val signOutOthers = AuthApiClient.SignOutOthers.mount(AuthApiFeature.RealmParam::class) {
        docs {
            name = "Sign out everywhere else"
        }.codeGen {
            funcName = "signOutOthers"
        }.handle { params ->
            val sessionId = call.sessionOfCaller(params.realm)
                ?: return@handle ApiResponse.forbidden(AuthSignOutResponse(success = false))

            try {
                funktorAuth.signOutOthers(params.realm, user.record.userId, sessionId)
                ApiResponse.ok(AuthSignOutResponse(success = true))
            } catch (_: AuthError) {
                ApiResponse.forbidden(AuthSignOutResponse(success = false))
            }
        }
    }

    val listSessions = AuthApiClient.ListSessions.mount(AuthApiFeature.RealmParam::class) {
        docs {
            name = "List my sessions"
        }.codeGen {
            funcName = "listSessions"
        }.handle { params ->
            val sessionId = call.sessionOfCaller(params.realm)
                ?: return@handle ApiResponse.forbidden<List<AuthSessionModel>>()

            try {
                ApiResponse.ok(funktorAuth.listSessions(params.realm, user.record.userId, sessionId))
            } catch (_: AuthError) {
                ApiResponse.forbidden()
            }
        }
    }

    val endSession = AuthApiClient.EndSession.mount(AuthApiFeature.RealmParam::class) {
        docs {
            name = "End one of my sessions"
        }.codeGen {
            funcName = "endSession"
        }.handle { params, body ->
            val sessionId = call.sessionOfCaller(params.realm)
                ?: return@handle ApiResponse.forbidden(AuthSignOutResponse(success = false))

            // Only among the caller's own sessions: anybody else's id ends nothing. A caller behind the user's auth
            // generation (read fresh, past the cache window) ends nothing either.
            val ended = try {
                funktorAuth.endSession(params.realm, user.record.userId, body.id, callerSessionId = sessionId)
            } catch (_: AuthError) {
                return@handle ApiResponse.forbidden(AuthSignOutResponse(success = false))
            }

            ApiResponse.ok(AuthSignOutResponse(success = ended))
        }
    }

    val getMyApiAccess = AuthApiClient.GetMyApiAccess.mount {
        docs {
            name = "My API Access"
        }.codeGen {
            funcName = "getMyApiAccess"
        }.handle {
            val provider = call.kontainer.get(UserApiAccessProvider::class)

            ApiResponse.ok(provider.describeForUser(user))
        }
    }
}

/** The session id of the caller's token, or null (no JWT, or a token without one). */
private fun ApplicationCall.sessionIdOfCaller(): String? =
    (principal<Caller>() as? Caller.JwtCaller)?.payload?.sessionIdClaim()

/** The caller's session id when the token's session belongs to [realm]; null otherwise. */
private fun ApplicationCall.sessionOfCaller(realm: RealmId): String? =
    (principal<Caller>() as? Caller.JwtCaller)?.payload
        ?.let { SessionClaims.of(it) }
        ?.takeIf { it.realm == realm }
        ?.sessionId
