package io.peekandpoke.funktor.auth.provider

import com.google.api.client.googleapis.auth.oauth2.GoogleIdToken
import com.google.api.client.googleapis.auth.oauth2.GoogleIdTokenVerifier
import com.google.api.client.http.apache.v2.ApacheHttpTransport
import com.google.api.client.json.gson.GsonFactory
import io.peekandpoke.funktor.auth.AuthError
import io.peekandpoke.funktor.auth.AuthRealm
import io.peekandpoke.funktor.auth.AuthUserAdapter
import io.peekandpoke.funktor.auth.model.AuthProviderModel
import io.peekandpoke.funktor.auth.model.AuthSignInRequest
import io.peekandpoke.funktor.auth.model.AuthSignUpRequest
import io.peekandpoke.funktor.auth.model.AuthUser
import io.peekandpoke.funktor.core.config.AppConfig
import io.peekandpoke.ultra.log.Log
import io.peekandpoke.ultra.security.user.EmailAddress
import io.peekandpoke.ultra.vault.Stored
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.IOException
import java.security.GeneralSecurityException
import kotlin.coroutines.cancellation.CancellationException

class GoogleSsoAuth(
    override val capabilities: Set<AuthProviderModel.Capability>,
    val clientId: String,
    remoteClient: Lazy<RemoteClient>,
) : AuthProvider {

    companion object {
        const val ID = "google-sso"
        const val GOOGLE_SSO_CLIENT_ID = "GOOGLE_SSO_CLIENT_ID"
        const val GOOGLE_SSO_CLIENT_SECRET = "GOOGLE_SSO_CLIENT_SECRET"
    }

    /**
     * Factory for creating instances of the GoogleSsoAuth provider.
     */
    class Factory(
        private val config: AppConfig,
        private val log: Log,
    ) {
        /**
         * Creates a new instance of the GoogleSsoAuth provider.
         */
        operator fun invoke(
            capabilities: Set<AuthProviderModel.Capability>,
            clientId: String,
            remoteClient: Lazy<RemoteClient> = lazy { RemoteClient(clientId) },
        ) = GoogleSsoAuth(
            clientId = clientId,
            capabilities = capabilities,
            remoteClient = remoteClient,
        )

        /**
         * Creates a new instance of the GoogleSsoAuth provider.
         *
         * Looks for the following keys in the config:
         * - GOOGLE_SSO_CLIENT_ID
         * - GOOGLE_SSO_CLIENT_SECRET
         *
         * When the keys are found, a new instance of the GoogleSsoAuth provider is created.
         * Otherwise, null is returned.
         */
        fun fromAppConfig(vararg capabilities: AuthProviderModel.Capability): GoogleSsoAuth? =
            fromAppConfig(capabilities = capabilities.toSet())

        /**
         * Creates a new instance of the GoogleSsoAuth provider.
         *
         * Looks for the following keys in the config:
         * - GOOGLE_SSO_CLIENT_ID
         * - GOOGLE_SSO_CLIENT_SECRET
         *
         * When the keys are found, a new instance of the GoogleSsoAuth provider is created.
         * Otherwise, null is returned.
         */
        fun fromAppConfig(capabilities: Set<AuthProviderModel.Capability>): GoogleSsoAuth? {
            val clientId = config.getKeyOrNull(GOOGLE_SSO_CLIENT_ID)

            if (clientId == null) {
                log.warning(
                    "Could not find '$GOOGLE_SSO_CLIENT_ID' in the keys config. " +
                            "Skipping Google SSO provider."
                )
                return null
            }

            return invoke(clientId = clientId.value, capabilities = capabilities)
        }
    }

    /**
     * The remote client talking to the Google API
     */
    interface RemoteClient {
        companion object {
            operator fun invoke(clientId: String): RemoteClient = DefaultRemoteClient(clientId)
        }

        /**
         * Verifies the given id token.
         */
        @Throws(GeneralSecurityException::class, IOException::class)
        suspend fun verifyIdToken(token: String): GoogleIdToken?
    }

    /**
     * Default implementation of the remote client
     */
    private class DefaultRemoteClient(private val clientId: String) : RemoteClient {

        private val tokenVerifier by lazy {
            GoogleIdTokenVerifier
                .Builder(ApacheHttpTransport(), GsonFactory.getDefaultInstance())
                .setAudience(listOf(clientId))
                .build()
        }

        @Throws(GeneralSecurityException::class, IOException::class)
        override suspend fun verifyIdToken(token: String): GoogleIdToken? {
            return tokenVerifier.verify(token)
        }
    }

    /** The remote client talking to the Google API */
    private val remoteClient: RemoteClient by remoteClient

    /** Provider ID */
    override val id: String = ID

    /**
     * @{inheritDoc}
     */
    override fun asApiModel(): AuthProviderModel {
        return AuthProviderModel(
            id = id,
            type = AuthProviderModel.TYPE_GOOGLE,
            capabilities = capabilities,
            config = buildJsonObject {
                put("client-id", clientId)
            },
        )
    }

    /**
     * @{inheritDoc}
     */
    override suspend fun <USER : AuthUser> signIn(
        realm: AuthRealm<USER>, request: AuthSignInRequest,
    ): Stored<USER> {

        val typed = (request as? AuthSignInRequest.OAuth)
            ?: throw AuthError.invalidRequest()

        val idToken: GoogleIdToken = verify(typed.token)

        val payload = idToken.payload

        // GAP CLOSED: the provider's email is third-party input and was used raw against a
        // case-sensitive lookup, so a mixed-case address failed to match an existing account.
        val email = EmailAddress.parseOrNull(payload.email)
            ?: throw AuthError.invalidCredentials()

        val user = realm.users.loadByEmail(email)
            ?: throw AuthError.invalidCredentials()

        return realm.resolveSsoAccount(user, provider = id) { payload.isEmailVerified() }
            ?: throw AuthError.invalidCredentials()
    }

    /**
     * The verified id token, or an [AuthError]: a forged, expired or malformed token, and also a failure to reach
     * Google's keys, is a refused sign-in, not a 500 (ULTRA-00288). The token is the client's, and the verifier throws
     * more than it declares for one built to break it (a `ClassCastException` for a numeric `aud`), so any Exception.
     */
    private suspend fun verify(token: String): GoogleIdToken = try {
        remoteClient.verifyIdToken(token) ?: throw AuthError.invalidCredentials()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw AuthError.invalidCredentials(e)
    }

    /** Google's `email_verified` claim; anything but an explicit `true` is unverified. */
    private fun GoogleIdToken.Payload.isEmailVerified(): Boolean = emailVerified == true

    /**
     * @{inheritDoc}
     */
    override suspend fun <USER : AuthUser> signUp(
        realm: AuthRealm<USER>, request: AuthSignUpRequest,
    ): AuthProvider.SignUpResult<USER> {

        val typed = (request as? AuthSignUpRequest.OAuth)
            ?: throw AuthError(AuthError.Code.INVALID_REQUEST, "Invalid sign-up request for Google")

        val idToken: GoogleIdToken = verify(typed.token)

        val payload = idToken.payload
        // GAP CLOSED: raw here meant the existence check below could MISS and create a duplicate
        // user, because creation canonicalizes but the lookup did not.
        val email = EmailAddress.parseOrNull(payload.email) ?: throw AuthError.invalidCredentials()
        val displayName = (payload["name"] as? String)

        // The lookup is deliberately lax about format — an address stored before validation
        // existed must stay matchable, or its owner can never sign in again.
        val existing = realm.users.loadByEmail(email)
        // Creating, however, requires a well-formed address.
        if (existing == null && !email.isValidFormat) throw AuthError.invalidCredentials()

        val user = existing
            ?.let { realm.resolveSsoAccount(it, provider = id) { payload.isEmailVerified() } }
            ?: run {
                // Else whoever claims an address first would own the account its owner signs up for later
                if (!payload.isEmailVerified()) throw AuthError.invalidCredentials()

                realm.users.createForSignupOrRefuse(
                    AuthUserAdapter.CreateUserForSignupParams.of(
                        email = email,
                        displayName = displayName,
                    )
                )
            }

        return AuthProvider.SignUpResult(
            user = user,
            requiresActivation = false,
        )
    }
}
