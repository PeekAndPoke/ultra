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
 * [org] is the caller's selected org. On an `OrgAwareParam` route the guard passes a non-operator only when the
 * route's `{org}` is that org, so both agree. An operator may pass the guard for another org; this mapper still loads
 * within the operator's selected org only, and [operatorIn] is the explicit way to load in the route's org. Nobody
 * crosses orgs here, a super-user included. Registered per request (`dynamic`) by the saas module.
 */
class ApiMapper(
    userProvider: UserProvider,
    /** Who may cross orgs; null (no `operatorAccess` configured) means nobody. */
    private val operatorAccess: SaasOperatorAccess?,
) {
    private val caller: User = userProvider()

    /** The caller's selected org; null loads nothing. */
    val org: OrgId? = caller.permissions.org

    /** The row of [id] when it belongs to [org]; else null (also for a null [org]). */
    suspend fun <X : OrgAware> load(repo: Repository<X>, id: String?): Stored<X>? = loadInOrg(org, repo, id)

    /**
     * For a repository of a base type that is not itself [OrgAware]: the row of [id] when its runtime value is
     * [OrgAware] and belongs to [org]; else null, also for a row that is not [OrgAware].
     */
    @JvmName("loadOfAnyType")
    suspend fun <X : Any> load(repo: Repository<X>, id: String?): Stored<X>? = loadInOrg(org, repo, id)

    /** A loader bound to [org] when the caller is an operator (ULTRA-00044); null for everyone else. */
    fun operatorIn(org: Stored<Organisation>): OperatorMapper? =
        OrgId.parseOrNull(org._id)
            ?.takeIf { operatorAccess?.isOperator(caller) == true }
            ?.let { OperatorMapper(it) }

    /** Loads org-owned entities of [org] for an operator; see [operatorIn]. */
    class OperatorMapper internal constructor(val org: OrgId) {
        /** The row of [id] when it belongs to [org]; else null. */
        suspend fun <X : OrgAware> load(repo: Repository<X>, id: String?): Stored<X>? = loadInOrg(org, repo, id)

        /** As [ApiMapper.load] for a repository of a base type that is not itself [OrgAware]. */
        @JvmName("loadOfAnyType")
        suspend fun <X : Any> load(repo: Repository<X>, id: String?): Stored<X>? = loadInOrg(org, repo, id)
    }
}

/** The row of [id] in [repo] when its runtime value is [OrgAware] and owned by [org]; else null. */
private suspend fun <X : Any> loadInOrg(org: OrgId?, repo: Repository<X>, id: String?): Stored<X>? {
    if (org == null || id == null) return null

    val stored = repo.findById(id) ?: return null
    val value: Any = stored.value

    return stored.takeIf { value is OrgAware && OrgId.parseOrNull(value.org._id) == org }
}
