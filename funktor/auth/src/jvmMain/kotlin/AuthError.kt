package io.peekandpoke.funktor.auth

import io.peekandpoke.ultra.common.HasClientMessage

/**
 * A refused auth operation. Every site picks a [Code]; a client sees only the code's fixed text, never [message],
 * which carries the diagnostic detail (ids, realm and provider names) for the log (ULTRA-00051).
 */
open class AuthError(
    val code: Code,
    message: String = code.clientMessage,
    cause: Throwable? = null,
) : Throwable(message, cause), HasClientMessage {

    /** The closed set of client-safe outcomes: no internals, no echo of input, no "account exists". */
    enum class Code(val wire: String, val clientMessage: String) {
        INVALID_REQUEST("invalid_request", "Invalid request"),
        INVALID_CREDENTIALS("invalid_credentials", "Invalid credentials"),
        WEAK_PASSWORD("weak_password", "Weak password"),
        NO_ORGANISATION_ACCESS("no_organisation_access", "No organisation access"),
        NOT_SUPPORTED("not_supported", "Not supported"),
        SESSION_ENDED("session_ended", "Session ended"),
        SESSION_NOT_ESTABLISHED("session_not_established", "Could not establish a session"),
        PASSWORD_CHANGED_MEANWHILE("password_changed_meanwhile", "Password changed meanwhile, try again"),
    }

    override val clientMessage: String get() = code.clientMessage

    companion object {
        fun providerNotFound(provider: String, cause: Throwable? = null) =
            AuthError(Code.INVALID_REQUEST, "Provider '$provider' not found", cause)

        fun providerDoesNotSupportAction(provider: String, action: String, cause: Throwable? = null) =
            AuthError(Code.NOT_SUPPORTED, "Provider '$provider' does not support action '$action'", cause)

        fun realmNotFound(realm: String, cause: Throwable? = null) =
            AuthError(Code.INVALID_REQUEST, "Realm not found: $realm", cause)

        fun userNotFound(user: String, cause: Throwable? = null) =
            AuthError(Code.INVALID_CREDENTIALS, "User '$user' not found", cause)

        /** A sign-up whose user could not be created, e.g. a concurrent sign-up of the same address. */
        fun userAlreadyExists(cause: Throwable? = null) =
            AuthError(Code.INVALID_REQUEST, "User already exists", cause)

        fun notSupported(cause: Throwable? = null) =
            AuthError(Code.NOT_SUPPORTED, cause = cause)

        fun invalidCredentials(cause: Throwable? = null) =
            AuthError(Code.INVALID_CREDENTIALS, cause = cause)

        /** Credentials were valid, but the user has no organisation to sign into. */
        fun noOrganisationAccess(cause: Throwable? = null) =
            AuthError(Code.NO_ORGANISATION_ACCESS, cause = cause)

        fun invalidRequest(cause: Throwable? = null) =
            AuthError(Code.INVALID_REQUEST, cause = cause)

        /** The session is gone, revoked or expired, or the token names none: sign in again. */
        fun sessionEnded(cause: Throwable? = null) =
            AuthError(Code.SESSION_ENDED, cause = cause)

        fun weakPassword(cause: Throwable? = null) =
            AuthError(Code.WEAK_PASSWORD, cause = cause)

        /** Another password change or a reset landed between this one's check and its write: check again and retry. */
        fun passwordChangedMeanwhile(cause: Throwable? = null) =
            AuthError(Code.PASSWORD_CHANGED_MEANWHILE, cause = cause)
    }
}
