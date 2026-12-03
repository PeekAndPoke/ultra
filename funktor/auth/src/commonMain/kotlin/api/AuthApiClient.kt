package io.peekandpoke.funktor.auth.api

import io.peekandpoke.funktor.auth.model.AuthActivateAccountRequest
import io.peekandpoke.funktor.auth.model.AuthActivateAccountResponse
import io.peekandpoke.funktor.auth.model.AuthCancelSignUpRequest
import io.peekandpoke.funktor.auth.model.AuthCancelSignUpResponse
import io.peekandpoke.funktor.auth.model.AuthEndSessionRequest
import io.peekandpoke.funktor.auth.model.AuthRealmModel
import io.peekandpoke.funktor.auth.model.AuthRecoverAccountRequest
import io.peekandpoke.funktor.auth.model.AuthRecoverAccountResponse
import io.peekandpoke.funktor.auth.model.AuthSelectOrgRequest
import io.peekandpoke.funktor.auth.model.AuthSessionModel
import io.peekandpoke.funktor.auth.model.AuthSetPasswordRequest
import io.peekandpoke.funktor.auth.model.AuthSetPasswordResponse
import io.peekandpoke.funktor.auth.model.AuthSignInRequest
import io.peekandpoke.funktor.auth.model.AuthSignInResponse
import io.peekandpoke.funktor.auth.model.AuthSignOutResponse
import io.peekandpoke.funktor.auth.model.AuthSignUpRequest
import io.peekandpoke.funktor.auth.model.AuthSignUpResponse
import io.peekandpoke.funktor.auth.model.RealmId
import io.peekandpoke.funktor.rest.acl.UserApiAccessMatrix
import io.peekandpoke.ultra.remote.ApiClient
import io.peekandpoke.ultra.remote.ApiResponse
import io.peekandpoke.ultra.remote.TypedApiEndpoint
import io.peekandpoke.ultra.remote.api
import io.peekandpoke.ultra.remote.call
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.builtins.ListSerializer

class AuthApiClient(private val realm: RealmId, config: Config) : ApiClient(config) {

    companion object {
        private const val BASE = "/auth"

        val GetRealm = TypedApiEndpoint.Get(
            uri = "$BASE/{realm}/realm",
            response = AuthRealmModel.serializer().api(),
        )

        val SignIn = TypedApiEndpoint.Post(
            uri = "$BASE/{realm}/signin",
            body = AuthSignInRequest.serializer(),
            response = AuthSignInResponse.serializer().api(),
        )

        val SelectOrg = TypedApiEndpoint.Post(
            uri = "$BASE/{realm}/select-org",
            body = AuthSelectOrgRequest.serializer(),
            response = AuthSignInResponse.serializer().api(),
        )

        val SignUp = TypedApiEndpoint.Post(
            uri = "$BASE/{realm}/signup",
            body = AuthSignUpRequest.serializer(),
            response = AuthSignUpResponse.serializer().api(),
        )

        val ActivateAccount = TypedApiEndpoint.Post(
            uri = "$BASE/{realm}/activate",
            body = AuthActivateAccountRequest.serializer(),
            response = AuthActivateAccountResponse.serializer().api(),
        )

        val CancelSignUp = TypedApiEndpoint.Post(
            uri = "$BASE/{realm}/activate/cancel",
            body = AuthCancelSignUpRequest.serializer(),
            response = AuthCancelSignUpResponse.serializer().api(),
        )

        val SetPassword = TypedApiEndpoint.Put(
            uri = "$BASE/{realm}/update",
            body = AuthSetPasswordRequest.serializer(),
            response = AuthSetPasswordResponse.serializer().api(),
        )

        val RecoverAccountInitPasswordReset = TypedApiEndpoint.Put(
            uri = "$BASE/{realm}/recover/reset-password/init",
            body = AuthRecoverAccountRequest.InitPasswordReset.serializer(),
            response = AuthRecoverAccountResponse.InitPasswordReset.serializer().api(),
        )

        val RecoverAccountValidatePasswordResetToken = TypedApiEndpoint.Put(
            uri = "$BASE/{realm}/recover/password-reset/validate",
            body = AuthRecoverAccountRequest.ValidatePasswordResetToken.serializer(),
            response = AuthRecoverAccountResponse.ValidatePasswordResetToken.serializer().api(),
        )

        val RecoverAccountSetPasswordWithToken = TypedApiEndpoint.Put(
            uri = "$BASE/{realm}/recover/password-reset/set-password",
            body = AuthRecoverAccountRequest.SetPasswordWithToken.serializer(),
            response = AuthRecoverAccountResponse.SetPasswordWithToken.serializer().api(),
        )

        val GetMyApiAccess = TypedApiEndpoint.Get(
            uri = "$BASE/my-api-access",
            response = UserApiAccessMatrix.serializer().api(),
        )

        val RefreshToken = TypedApiEndpoint.Get(
            uri = "$BASE/{realm}/refresh-token",
            response = AuthSignInResponse.serializer().api(),
        )

        /** Ends the caller's own session ("sign out"). */
        val SignOut = TypedApiEndpoint.Delete(
            uri = "$BASE/{realm}/session",
            response = AuthSignOutResponse.serializer().api(),
        )

        /** Ends every other session of the caller ("sign out everywhere else"). */
        val SignOutOthers = TypedApiEndpoint.Delete(
            uri = "$BASE/{realm}/sessions/others",
            response = AuthSignOutResponse.serializer().api(),
        )

        /** The caller's live sessions. */
        val ListSessions = TypedApiEndpoint.Get(
            uri = "$BASE/{realm}/sessions",
            response = ListSerializer(AuthSessionModel.serializer()).api(),
        )

        /** Ends one of the caller's own sessions by its public id. */
        val EndSession = TypedApiEndpoint.Post(
            uri = "$BASE/{realm}/sessions/end",
            body = AuthEndSessionRequest.serializer(),
            response = AuthSignOutResponse.serializer().api(),
        )
    }

    fun getRealm(): Flow<ApiResponse<AuthRealmModel>> = call(
        GetRealm("realm" to realm.value)
    )

    fun signIn(request: AuthSignInRequest): Flow<ApiResponse<AuthSignInResponse>> = call(
        SignIn("realm" to realm.value, body = request)
    )

    fun selectOrg(request: AuthSelectOrgRequest): Flow<ApiResponse<AuthSignInResponse>> = call(
        SelectOrg("realm" to realm.value, body = request)
    )

    fun signUp(request: AuthSignUpRequest): Flow<ApiResponse<AuthSignUpResponse>> = call(
        SignUp("realm" to realm.value, body = request)
    )

    fun activateAccount(request: AuthActivateAccountRequest): Flow<ApiResponse<AuthActivateAccountResponse>> = call(
        ActivateAccount("realm" to realm.value, body = request)
    )

    fun cancelSignUp(request: AuthCancelSignUpRequest): Flow<ApiResponse<AuthCancelSignUpResponse>> = call(
        CancelSignUp("realm" to realm.value, body = request)
    )

    fun setPassword(request: AuthSetPasswordRequest): Flow<ApiResponse<AuthSetPasswordResponse>> = call(
        SetPassword("realm" to realm.value, body = request)
    )

    fun recoverAccountInitPasswordReset(
        request: AuthRecoverAccountRequest.InitPasswordReset,
    ): Flow<ApiResponse<AuthRecoverAccountResponse.InitPasswordReset>> = call(
        RecoverAccountInitPasswordReset("realm" to realm.value, body = request)
    )

    fun recoverAccountValidatePasswordResetToken(
        request: AuthRecoverAccountRequest.ValidatePasswordResetToken,
    ): Flow<ApiResponse<AuthRecoverAccountResponse.ValidatePasswordResetToken>> = call(
        RecoverAccountValidatePasswordResetToken("realm" to realm.value, body = request)
    )

    fun recoverAccountSetPasswordWithToken(
        request: AuthRecoverAccountRequest.SetPasswordWithToken,
    ): Flow<ApiResponse<AuthRecoverAccountResponse.SetPasswordWithToken>> = call(
        RecoverAccountSetPasswordWithToken("realm" to realm.value, body = request)
    )

    fun getMyApiAccess(): Flow<ApiResponse<UserApiAccessMatrix>> = call(
        GetMyApiAccess()
    )

    fun refreshToken(): Flow<ApiResponse<AuthSignInResponse>> = call(
        RefreshToken("realm" to realm.value)
    )

    fun signOut(): Flow<ApiResponse<AuthSignOutResponse>> = call(
        SignOut("realm" to realm.value)
    )

    fun signOutOthers(): Flow<ApiResponse<AuthSignOutResponse>> = call(
        SignOutOthers("realm" to realm.value)
    )

    fun listSessions(): Flow<ApiResponse<List<AuthSessionModel>>> = call(
        ListSessions("realm" to realm.value)
    )

    fun endSession(request: AuthEndSessionRequest): Flow<ApiResponse<AuthSignOutResponse>> = call(
        EndSession("realm" to realm.value, body = request)
    )
}
