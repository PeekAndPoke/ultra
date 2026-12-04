package io.peekandpoke.funktor

import io.peekandpoke.funktor.auth.AuthSystem
import io.peekandpoke.funktor.auth.SessionClaims
import io.peekandpoke.funktor.auth.model.RealmId
import io.peekandpoke.ultra.kontainer.Kontainer
import io.peekandpoke.ultra.security.jwt.JwtGenerator
import io.peekandpoke.ultra.security.jwt.JwtUserData
import io.peekandpoke.ultra.security.user.UserPermissions
import io.peekandpoke.ultra.vault.value
import kotlinx.coroutines.runBlocking
import kotlin.time.Duration.Companion.days

/**
 * A token as a sign-in hands it out: [user] with [permissions], backed by a live session row of [realm]. Specs that
 * mint their own tokens need one, because a token without a session is refused (ULTRA-00136).
 */
fun Kontainer.sessionBackedToken(
    user: JwtUserData,
    permissions: UserPermissions = UserPermissions(),
    realm: RealmId = TestUserRealm.REALM,
): String = runBlocking {
    val auth = get(AuthSystem::class)
    val generation = auth.deps.sessions.generationOfFresh(realm, user.id)?.generation ?: 0L
    val created = auth.deps.sessions
        .create(realm = realm, ownerId = user.id, userAgent = "e2e", ipAddress = null, ttl = 1.days, generation = generation)

    val jwt = get(JwtGenerator::class)

    jwt.addClaims(
        jwt.createJwt(user = user, permissions = permissions),
        SessionClaims(sessionId = created.sessionId, version = created.session.value.permissionVersion, realm = realm)
            .toClaims(),
    )
}
