package io.peekandpoke.funktor.auth

import io.ktor.server.application.ApplicationCall
import io.peekandpoke.funktor.core.security.PermissionsChangedListener
import io.peekandpoke.funktor.rest.auth.JwtSessionCheck
import io.peekandpoke.ultra.security.jwt.JwtPayload
import io.peekandpoke.ultra.security.user.UserId

/** Fills funktor/rest's per-request [JwtSessionCheck] with [AuthSystem.checkSession]. */
class AuthJwtSessionCheck(authSystem: Lazy<AuthSystem>) : JwtSessionCheck {

    private val authSystem by authSystem

    override suspend fun check(call: ApplicationCall, payload: JwtPayload): JwtSessionCheck.Verdict =
        authSystem.checkSession(payload)
}

/** A permission change reported by another module (saas memberships) makes the user's tokens stale in every realm. */
class AuthPermissionsChangedListener(authSystem: Lazy<AuthSystem>) : PermissionsChangedListener {

    private val authSystem by authSystem

    override suspend fun permissionsChanged(userIds: Set<UserId>) {
        authSystem.permissionsChanged(realm = null, userIds = userIds)
    }
}
