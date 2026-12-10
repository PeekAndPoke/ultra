package io.peekandpoke.funktor.saas.api

import io.peekandpoke.funktor.rest.ApiFeature
import io.peekandpoke.funktor.saas.isolation.SaasOperatorAccess

/** Api feature exposing organisation CRUD (tenants + branches) to the operators of [access]. */
class OrgsApiFeature(access: SaasOperatorAccess) : ApiFeature {

    override val name = "Funktor SaaS Organisations"

    override val description = """
        Operator CRUD for organisations (tenants) and their branches.
    """.trimIndent()

    val orgs = OrgsApi(access)

    override fun getRouteGroups() = listOf(
        orgs
    )
}
