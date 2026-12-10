package io.peekandpoke.funktor.demo.server.b2b2c

import io.peekandpoke.funktor.core.user
import io.peekandpoke.funktor.demo.common.B2b2cUserModel
import io.peekandpoke.funktor.demo.common.b2b2c.B2b2cMeApiClient
import io.peekandpoke.funktor.rest.ApiRoutes
import io.peekandpoke.funktor.rest.docs.codeGen
import io.peekandpoke.funktor.rest.docs.docs
import io.peekandpoke.ultra.remote.ApiResponse

/** Endpoints for b2b2c end-users only: the realm-B endpoint of the cross-realm matrix (ULTRA-00044). */
class B2b2cMeApi : ApiRoutes(
    name = "b2b2c-me",
    authFloor = {
        forUserType(B2b2cUserModel.USER_TYPE)
    },
) {

    val me = B2b2cMeApiClient.GetMe.mount {
        docs {
            name = "The signed-in b2b2c end-user"
        }.codeGen {
            funcName = "getMe"
        }.handle {
            ApiResponse.ok(user.record.userId.value)
        }
    }
}
