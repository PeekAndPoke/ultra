package io.peekandpoke.funktor.auth

import io.peekandpoke.funktor.auth.model.RealmId
import io.peekandpoke.ultra.security.jwt.JwtPayload
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/** The raw session id: names the [io.peekandpoke.funktor.auth.domain.AuthRecord.Session] row, stored hashed. */
const val SESSION_ID_CLAIM: String = "funktor:sid"

/** The session's permission version the token was minted with; a newer one on the row makes the token stale. */
const val SESSION_VERSION_CLAIM: String = "funktor:sv"

/** The realm of the session. */
const val SESSION_REALM_CLAIM: String = "funktor:realm"

/** The session claims as one value, read from a verified token. */
data class SessionClaims(val sessionId: String, val version: Long, val realm: RealmId) {
    companion object {
        /** The session claims of [payload], or null when any is absent or malformed. */
        fun of(payload: JwtPayload): SessionClaims? {
            val sessionId = payload.getClaim(SESSION_ID_CLAIM).asString() ?: return null
            val version = (payload.claims[SESSION_VERSION_CLAIM] as? JsonPrimitive)
                ?.takeIf { !it.isString }?.longOrNull ?: return null
            val realm = payload.getClaim(SESSION_REALM_CLAIM).asString()
                ?.let { runCatching { RealmId(it) }.getOrNull() }
                ?: return null

            return SessionClaims(sessionId = sessionId, version = version, realm = realm)
        }
    }

    /** Never renders the session id. */
    override fun toString(): String = "SessionClaims(version=$version, realm=$realm)"

    /** The claims as `JwtGenerator.addClaims` takes them. */
    fun toClaims(): Map<String, JsonElement> = mapOf(
        SESSION_ID_CLAIM to JsonPrimitive(sessionId),
        SESSION_VERSION_CLAIM to JsonPrimitive(version),
        SESSION_REALM_CLAIM to JsonPrimitive(realm.value),
    )
}

/** The funktor session id of a verified token, or null when the claim is absent. */
fun JwtPayload.sessionIdClaim(): String? = getClaim(SESSION_ID_CLAIM).asString()
