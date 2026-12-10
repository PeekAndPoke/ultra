package io.peekandpoke.funktor.saas.isolation

import io.peekandpoke.funktor.saas.domain.Organisation
import io.peekandpoke.ultra.security.user.OrgId
import io.peekandpoke.ultra.security.user.User
import io.peekandpoke.ultra.security.user.UserProvider
import io.peekandpoke.ultra.vault.Repository
import io.peekandpoke.ultra.vault.Stored
import io.peekandpoke.ultra.vault.value

/**
 * Loads org-owned entities by id for one request (ULTRA-00386): the way to resolve ids from a request body, which
 * no guard checks. A row is returned only when it belongs to [org]; a missing row, a row of another org and a null id
 * all give null, to be answered as 404.
 *
 * [org] is the caller's selected org. On an `OrgAwareParam` route the guard passes a caller only when the route's
 * `{org}` is that org, so both agree. Nobody crosses orgs here, a super-user included; an operator does so explicitly
 * with [operatorIn]. Registered per request (`dynamic`) by the saas module.
 */
class ApiMapper(
    /** The current user; null (a kontainer without one) is the anonymous user, who loads nothing. */
    userProvider: UserProvider?,
    /** Who may cross orgs; null (no `operatorAccess` configured) means nobody. */
    private val operatorAccess: SaasOperatorAccess?,
) {
    private val caller: User = userProvider?.invoke() ?: User.anonymous

    /** The caller's selected org; null loads nothing. */
    val org: OrgId? = caller.permissions.org

    /** The row of [id] when it belongs to [org]; else null (also for a null [org]). */
    suspend fun <X : OrgAware> load(repo: Repository<X>, id: String?): Stored<X>? = loadInOrg(org, repo, id)

    /** A loader bound to [org] when the caller is an operator (ULTRA-00044); null for everyone else. */
    fun operatorIn(org: Stored<Organisation>): OperatorMapper? = when (operatorAccess?.isOperator(caller) == true) {
        true -> OrgId.parseOrNull(org._id)?.let { OperatorMapper(it) }
        false -> null
    }

    /** Loads org-owned entities of [org] for an operator; see [operatorIn]. */
    class OperatorMapper internal constructor(val org: OrgId) {
        /** The row of [id] when it belongs to [org]; else null. */
        suspend fun <X : OrgAware> load(repo: Repository<X>, id: String?): Stored<X>? = loadInOrg(org, repo, id)
    }
}

/** The row of [id] in [repo] when it is owned by [org]; else null. */
private suspend fun <X : OrgAware> loadInOrg(org: OrgId?, repo: Repository<X>, id: String?): Stored<X>? {
    if (org == null || id == null) return null

    val stored = repo.findById(id) ?: return null

    return stored.takeIf { OrgId.parseOrNull(it.value.org._id) == org }
}
