package io.peekandpoke.funktor.demo.server.b2b2c

import io.peekandpoke.funktor.rest.ApiFeature

/** Api feature exposing the b2b2c end-user's own endpoints. */
class B2b2cMeApiFeature : ApiFeature {

    override val name = "Funktor Demo B2b2c End-Users"

    override val description = """
        The signed-in b2b2c end-user's own endpoints.
    """.trimIndent()

    val me = B2b2cMeApi()

    override fun getRouteGroups() = listOf(
        me
    )
}
