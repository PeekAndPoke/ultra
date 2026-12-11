package io.peekandpoke.funktor.demo.common.b2b2c

import io.peekandpoke.ultra.remote.ApiClient
import io.peekandpoke.ultra.remote.ApiResponse
import io.peekandpoke.ultra.remote.TypedApiEndpoint
import io.peekandpoke.ultra.remote.api
import io.peekandpoke.ultra.remote.call
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.builtins.serializer

/** Typed client for the b2b2c end-user's own API. */
class B2b2cMeApiClient(config: Config) : ApiClient(config) {

    companion object {
        private const val BASE = "/api/b2b2c/me"

        /** The signed-in end-user's id. */
        val GetMe = TypedApiEndpoint.Get(
            uri = BASE,
            response = String.serializer().api(),
        )
    }

    fun getMe(): Flow<ApiResponse<String>> = call(
        GetMe()
    )
}
