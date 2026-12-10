package io.peekandpoke.funktor.auth.api

import io.peekandpoke.funktor.auth.AuthError
import io.peekandpoke.funktor.auth.AuthSystem
import io.peekandpoke.ultra.remote.ApiResponse

/**
 * What a refused auth call answers (ULTRA-00051). A public route says one fixed text per flow, whatever went wrong;
 * an authenticated one says the code's text and the code itself. Neither says [AuthError.message], which is logged.
 */
internal object AuthAnswers {
    /** Public sign-in and org selection. */
    const val SIGN_IN_FAILED = "Sign-in failed"

    /** Public sign-up. */
    const val SIGN_UP_FAILED = "Sign-up failed"

    /** The public password-reset flow. */
    const val PASSWORD_RESET_FAILED = "Password reset failed"

    /** The answer of a PUBLIC route: [text] only. The refusal and its detail go to the log. */
    fun <T> ApiResponse<T>.refusedPublicly(auth: AuthSystem, flow: String, error: AuthError, text: String) =
        also { auth.log(flow, error) }.withInfo(text)

    /**
     * The answer of an AUTHENTICATED route: the code's text as an info message (shown by the clients), and the code's
     * [AuthError.Code.wire] as the first error message (machine-readable, like `session_ended` on a 401).
     */
    fun <T> ApiResponse<T>.refusedWithCode(auth: AuthSystem, flow: String, error: AuthError) =
        also { auth.log(flow, error) }.withInfo(error.clientMessage).withError(error.code.wire)

    private fun AuthSystem.log(flow: String, error: AuthError) {
        deps.log.info("Auth $flow refused (${error.code.wire}): ${error.message}")
    }
}
