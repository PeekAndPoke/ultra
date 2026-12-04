package io.peekandpoke.funktor.auth

open class AuthError(message: String, cause: Throwable? = null) : Throwable(message = message, cause = cause) {

    companion object {
        fun providerNotFound(provider: String, cause: Throwable? = null) =
            AuthError("Provider '$provider' not found", cause)

        fun providerDoesNotSupportAction(provider: String, action: String, cause: Throwable? = null) =
            AuthError("Provider '$provider' does not support action '$action'", cause)

        fun userNotFound(user: String, cause: Throwable? = null) =
            AuthError("User '$user' not found", cause)

        fun notSupported(cause: Throwable? = null) =
            AuthError("Not supported", cause)

        fun invalidCredentials(cause: Throwable? = null) =
            AuthError("Invalid credentials", cause)

        /** Credentials were valid, but the user has no organisation to sign into. */
        fun noOrganisationAccess(cause: Throwable? = null) =
            AuthError("No organisation access", cause)

        fun invalidRequest(cause: Throwable? = null) =
            AuthError("Invalid request", cause)

        /** The session is gone, revoked or expired, or the token names none: sign in again. */
        fun sessionEnded(cause: Throwable? = null) =
            AuthError("Session ended", cause)

        fun weakPassword(cause: Throwable? = null) =
            AuthError("Weak password", cause)

        /** Another password change or a reset landed between this one's check and its write: check again and retry. */
        fun passwordChangedMeanwhile(cause: Throwable? = null) =
            AuthError("Password changed meanwhile, try again", cause)
    }
}
