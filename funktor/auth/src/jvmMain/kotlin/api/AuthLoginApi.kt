package io.peekandpoke.funktor.auth.api

import io.peekandpoke.funktor.auth.AuthCallContext
import io.peekandpoke.funktor.auth.AuthError
import io.peekandpoke.funktor.auth.api.AuthAnswers.refusedPublicly
import io.peekandpoke.funktor.auth.api.AuthApiFeature.RealmParam
import io.peekandpoke.funktor.auth.funktorAuth
import io.peekandpoke.funktor.auth.model.AuthActivateAccountResponse
import io.peekandpoke.funktor.auth.model.AuthCancelSignUpResponse
import io.peekandpoke.funktor.auth.model.AuthRecoverAccountResponse
import io.peekandpoke.funktor.auth.model.AuthSignInResponse
import io.peekandpoke.funktor.auth.model.AuthSignUpResponse
import io.peekandpoke.funktor.rest.ApiRoutes
import io.peekandpoke.funktor.rest.docs.codeGen
import io.peekandpoke.funktor.rest.docs.docs
import io.peekandpoke.ultra.remote.ApiResponse
import kotlinx.coroutines.withContext

/**
 * The PUBLIC auth endpoints — reachable by anonymous callers (sign-in, sign-up, account recovery,
 * org selection). The credential each carries (password, single-use token) IS the authorization,
 * so the whole group floors `public()`. The authenticated self-service endpoints live in the
 * separate [AuthUserApi] group (an append-only floor cannot mix `public()` with `authenticated()`).
 */
class AuthLoginApi : ApiRoutes("login", authFloor = { public() }) {

    val getRealm = AuthApiClient.GetRealm.mount(RealmParam::class) {
        docs {
            name = "Get realm"
        }.codeGen {
            funcName = "getRealm"
        }.handle { params ->
            // Let the bots wait a bit
            val realm = funktorAuth.getRealmOrNull(params.realm)

            ApiResponse.okOrNotFound(
                realm?.asApiModel()
            )
        }
    }

    val signIn = AuthApiClient.SignIn.mount(RealmParam::class) {
        docs {
            name = "Sign in"
        }.codeGen {
            funcName = "signIn"
        }.handle { params, body ->
            // Let the bots wait a bit
            letTheBotsWait()

            try {
                withContext(AuthCallContext.of(call)) { funktorAuth.signIn(params.realm, body) }
                    .let { ApiResponse.ok(it) }
            } catch (e: AuthError) {
                ApiResponse.forbidden<AuthSignInResponse>()
                    .refusedPublicly(funktorAuth, "sign-in", e, AuthAnswers.SIGN_IN_FAILED)
            }
        }
    }

    val selectOrg = AuthApiClient.SelectOrg.mount(RealmParam::class) {
        docs {
            name = "Select organisation"
        }.codeGen {
            funcName = "selectOrg"
        }.handle { params, body ->
            // The single-use selection token is the credential here.
            letTheBotsWait()

            try {
                withContext(AuthCallContext.of(call)) {
                    funktorAuth.selectOrg(params.realm, body.selectionToken, body.orgId)
                }
                    .let { ApiResponse.ok(it) }
            } catch (e: AuthError) {
                ApiResponse.forbidden<AuthSignInResponse>()
                    .refusedPublicly(funktorAuth, "org selection", e, AuthAnswers.SIGN_IN_FAILED)
            }
        }
    }

    val signUp = AuthApiClient.SignUp.mount(RealmParam::class) {
        docs {
            name = "Sign up"
        }.codeGen {
            funcName = "signUp"
        }.handle { params, body ->
            letTheBotsWait()

            try {
                withContext(AuthCallContext.of(call)) { funktorAuth.signUp(params.realm, body) }
                    .let { ApiResponse.ok(it) }
            } catch (e: AuthError) {
                ApiResponse.badRequest(AuthSignUpResponse.failed)
                    .refusedPublicly(funktorAuth, "sign-up", e, AuthAnswers.SIGN_UP_FAILED)
            }
        }
    }

    val activateAccount = AuthApiClient.ActivateAccount.mount(RealmParam::class) {
        docs {
            name = "Activate Account"
        }.codeGen {
            funcName = "activateAccount"
        }.handle { params, body ->
            letTheBotsWait()

            try {
                withContext(AuthCallContext.of(call)) { funktorAuth.activate(params.realm, body) }
                    .let { ApiResponse.ok(it) }
            } catch (_: AuthError) {
                // No `withInfo(e.message)`: anonymous endpoint, and the message can echo caller input — as for
                // `cancelSignUp`, see the error-disclosure inventory.
                ApiResponse.badRequest(AuthActivateAccountResponse(success = false))
            }
        }
    }

    val cancelSignUp = AuthApiClient.CancelSignUp.mount(RealmParam::class) {
        docs {
            name = "Cancel Sign-up"
        }.codeGen {
            funcName = "cancelSignUp"
        }.handle { params, body ->
            letTheBotsWait()

            try {
                funktorAuth
                    .cancelSignUp(params.realm, body)
                    .let { ApiResponse.ok(it) }
            } catch (_: AuthError) {
                // Deliberately NO `withInfo(e.message)`: the endpoint is anonymous, and the message can
                // echo caller input (`Provider '...' not found`). See the error-disclosure inventory.
                ApiResponse.badRequest(AuthCancelSignUpResponse(success = false))
            }
        }
    }

    val recoverAccountInitPasswordReset = AuthApiClient.RecoverAccountInitPasswordReset.mount(RealmParam::class) {
        docs {
            name = "Recover Account Init Password Reset"
        }.codeGen {
            funcName = "recoverAccountInitPasswordReset"
        }.handle { params, body ->
            // Let the bots wait a bit
            letTheBotsWait()

            try {
                funktorAuth
                    .recoverAccountInitPasswordReset(params.realm, body)
                    .let { ApiResponse.ok(it) }
            } catch (e: AuthError) {
                ApiResponse.badRequest(AuthRecoverAccountResponse.InitPasswordReset)
                    .refusedPublicly(funktorAuth, "password reset", e, AuthAnswers.PASSWORD_RESET_FAILED)
            }
        }
    }

    val recoverAccountValidatePasswordResetToken =
        AuthApiClient.RecoverAccountValidatePasswordResetToken.mount(RealmParam::class) {
            docs {
                name = "Recover Account Validate Password Reset Token"
            }.codeGen {
                funcName = "recoverAccountValidatePasswordResetToken"
            }.handle { params, body ->
                // Let the bots wait a bit
                letTheBotsWait()

                try {
                    funktorAuth
                        .recoverAccountValidatePasswordResetToken(params.realm, body)
                        .let { ApiResponse.ok(it) }
                } catch (e: AuthError) {
                    ApiResponse.badRequest(AuthRecoverAccountResponse.ValidatePasswordResetToken(success = false))
                        .refusedPublicly(funktorAuth, "password reset", e, AuthAnswers.PASSWORD_RESET_FAILED)
                }
            }
        }

    val recoverAccountSetPasswordWithToken =
        AuthApiClient.RecoverAccountSetPasswordWithToken.mount(RealmParam::class) {
            docs {
                name = "Recover Account Set Password With Token"
            }.codeGen {
                funcName = "recoverAccountSetPasswordWithToken"
            }.handle { params, body ->
                // Let the bots wait a bit
                letTheBotsWait()

                try {
                    withContext(AuthCallContext.of(call)) {
                        funktorAuth.recoverAccountSetPasswordWithToken(params.realm, body)
                    }
                        .let { ApiResponse.ok(it) }
                } catch (e: AuthError) {
                    ApiResponse.badRequest(AuthRecoverAccountResponse.SetPasswordWithToken(success = false))
                        .refusedPublicly(funktorAuth, "password reset", e, AuthAnswers.PASSWORD_RESET_FAILED)
                }
            }
        }
}

