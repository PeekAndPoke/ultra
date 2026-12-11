package io.peekandpoke.funktor.saas.isolation

import io.peekandpoke.ultra.security.user.User

/**
 * Who operates the SaaS: super-users of [userType] (ULTRA-00044). Registered by `operatorAccess(userType)` in the saas
 * config; only then is the organisations API served, and only an operator passes `OrgAwareParam` routes of an org
 * other than its selected one. Without it nobody crosses orgs.
 */
data class SaasOperatorAccess(val userType: String) {

    init {
        require(userType.isNotBlank()) { "operatorAccess needs a non-blank userType" }
    }

    /** True when [caller] is a super-user whose user type is [userType]. */
    fun isOperator(caller: User): Boolean =
        caller.permissions.isSuperUser && caller.record.type == userType
}
