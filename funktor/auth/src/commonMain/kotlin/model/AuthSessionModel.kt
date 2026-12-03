package io.peekandpoke.funktor.auth.model

import io.peekandpoke.ultra.datetime.MpInstant
import kotlinx.serialization.Serializable

/**
 * One of the user's own sessions, for a "where you are signed in" list. Never carries the session id itself: [id] is
 * the row's public id, good only for ending that session.
 */
@Serializable
data class AuthSessionModel(
    /** The public id; `POST /auth/{realm}/sessions/end` takes it. */
    val id: String,
    /** The user agent at sign-in, as the client sent it; information only. */
    val userAgent: String?,
    /** The IP address at sign-in; information only. */
    val ipAddress: String?,
    val createdAt: MpInstant,
    /** Updated at most once per `sessionTouchInterval`. */
    val lastSeenAt: MpInstant,
    /** When the session ends unless refreshed. */
    val expiresAt: MpInstant,
    /** True for the session making this request. */
    val current: Boolean,
)

/** Body for `POST /auth/{realm}/sessions/end`: ends one of the caller's own sessions. */
@Serializable
data class AuthEndSessionRequest(
    /** [AuthSessionModel.id] */
    val id: String,
)

/** The answer of the sign-out endpoints. */
@Serializable
data class AuthSignOutResponse(
    /** False when there was nothing of the caller's to end. */
    val success: Boolean,
)
