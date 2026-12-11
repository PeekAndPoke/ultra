package io.peekandpoke.funktor.saas

import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.routing.RoutingContext
import io.peekandpoke.funktor.core.kontainer
import io.peekandpoke.funktor.core.lifecycle.AppLifeCycleHooks
import io.peekandpoke.funktor.core.security.PermissionsChangedListener
import io.peekandpoke.funktor.saas.api.OrgsApiFeature
import io.peekandpoke.funktor.saas.domain.normalizeSlug
import io.peekandpoke.funktor.saas.isolation.ApiMapper
import io.peekandpoke.funktor.saas.isolation.OrgAwareBodyBootCheck
import io.peekandpoke.funktor.saas.isolation.OrgAwareEntityLintOnAppStarting
import io.peekandpoke.funktor.saas.isolation.OrgIsolationBootCheck
import io.peekandpoke.funktor.saas.isolation.OrgIsolationGuard
import io.peekandpoke.funktor.saas.isolation.SaasOperatorAccess
import io.peekandpoke.funktor.saas.storage.OrgMembersStorage
import io.peekandpoke.funktor.saas.storage.OrgsStorage
import io.peekandpoke.funktor.saas.storage.karango.KarangoOrgMembersRepo
import io.peekandpoke.funktor.saas.storage.karango.KarangoOrgsRepo
import io.peekandpoke.funktor.saas.storage.monko.MonkoOrgMembersRepo
import io.peekandpoke.funktor.saas.storage.monko.MonkoOrgsRepo
import io.peekandpoke.karango.vault.KarangoDriver
import io.peekandpoke.monko.MonkoDriver
import io.peekandpoke.ultra.kontainer.KontainerAware
import io.peekandpoke.ultra.kontainer.KontainerBuilder
import io.peekandpoke.ultra.kontainer.module
import io.peekandpoke.ultra.vault.hooks.TimestampedHook

fun KontainerBuilder.funktorSaas(
    builder: FunktorSaasBuilder.() -> Unit = {},
) = module(Funktor_Saas, builder)

inline val KontainerAware.funktorSaas: OrgsStorage get() = kontainer.get()
inline val ApplicationCall.funktorSaas: OrgsStorage get() = kontainer.funktorSaas
inline val RoutingContext.funktorSaas: OrgsStorage get() = call.funktorSaas

inline val KontainerAware.funktorOrgMembers: OrgMembersStorage get() = kontainer.get()
inline val ApplicationCall.funktorOrgMembers: OrgMembersStorage get() = kontainer.funktorOrgMembers
inline val RoutingContext.funktorOrgMembers: OrgMembersStorage get() = call.funktorOrgMembers

inline val KontainerAware.apiMapper: ApiMapper get() = kontainer.get()
inline val ApplicationCall.apiMapper: ApiMapper get() = kontainer.apiMapper
inline val RoutingContext.apiMapper: ApiMapper get() = call.apiMapper

val Funktor_Saas = module { builder: FunktorSaasBuilder.() -> Unit ->
    // Organisation storage — no-op until a backend is selected
    singleton(OrgsStorage::class, OrgsStorage.Null::class)

    // Org membership storage (the org↔user collection) — no-op until a backend is selected
    singleton(OrgMembersStorage::class, OrgMembersStorage.Null::class)

    // The organisations API is registered by `operatorAccess` only (ULTRA-00044)

    // Org-isolation: the boot check (RouteBootCheck) forces OrgAwareParam on org-owned routes; the
    // guard (RouteParamsGuard) enforces caller-binding + entity-org consistency at request time.
    singleton(OrgIsolationBootCheck::class)
    singleton(OrgIsolationGuard::class)
    // A request body must carry ids, not org-owned entities; ApiMapper loads them per request (ULTRA-00386)
    singleton(OrgAwareBodyBootCheck::class)
    dynamic(ApiMapper::class)
    // Warns at start about entities that look org-owned but are not OrgAware (heuristic, never an error)
    singleton(OrgAwareEntityLintOnAppStarting::class)

    /////////////////////////////////////////////////////////////////////////////////
    // Apply external configuration
    FunktorSaasBuilder(this).apply(builder)
}

class FunktorSaasBuilder internal constructor(private val kontainer: KontainerBuilder) {

    /** The user type of the first [operatorAccess] call. */
    private var operatorType: String? = null

    fun useKarango(
        orgsRepoName: String = "saas_organisations",
        orgMembersRepoName: String = "saas_org_members",
    ) {
        with(kontainer) {
            singleton(KarangoOrgsRepo::class) { driver: KarangoDriver, timestamped: TimestampedHook ->
                KarangoOrgsRepo(
                    driver = driver,
                    timestamped = timestamped,
                    repoName = orgsRepoName,
                )
            }

            singleton(OrgsStorage::class) {
                    repo: KarangoOrgsRepo,
                    members: KarangoOrgMembersRepo,
                    permissionsChanged: List<PermissionsChangedListener>,
                ->
                OrgsStorage.Vault(repo = repo, members = members, permissionsChanged = permissionsChanged)
            }

            singleton(KarangoOrgsRepo.Fixtures::class)

            singleton(KarangoOrgMembersRepo::class) { driver: KarangoDriver, timestamped: TimestampedHook ->
                KarangoOrgMembersRepo(
                    driver = driver,
                    timestamped = timestamped,
                    repoName = orgMembersRepoName,
                )
            }

            singleton(OrgMembersStorage::class) {
                    repo: KarangoOrgMembersRepo,
                    permissionsChanged: List<PermissionsChangedListener>,
                ->
                OrgMembersStorage.Vault(repo = repo, permissionsChanged = permissionsChanged)
            }

            singleton(KarangoOrgMembersRepo.Fixtures::class)
        }
    }

    fun useMonko(
        orgsRepoName: String = "saas_organisations",
        orgMembersRepoName: String = "saas_org_members",
    ) {
        with(kontainer) {
            singleton(MonkoOrgsRepo::class) { driver: MonkoDriver, timestamped: TimestampedHook ->
                MonkoOrgsRepo(
                    name = orgsRepoName,
                    driver = driver,
                    timestamped = timestamped,
                )
            }

            singleton(OrgsStorage::class) {
                    repo: MonkoOrgsRepo,
                    members: MonkoOrgMembersRepo,
                    permissionsChanged: List<PermissionsChangedListener>,
                ->
                OrgsStorage.Vault(repo = repo, members = members, permissionsChanged = permissionsChanged)
            }

            singleton(MonkoOrgsRepo.Fixtures::class)

            singleton(MonkoOrgMembersRepo::class) { driver: MonkoDriver, timestamped: TimestampedHook ->
                MonkoOrgMembersRepo(
                    name = orgMembersRepoName,
                    driver = driver,
                    timestamped = timestamped,
                )
            }

            singleton(OrgMembersStorage::class) {
                    repo: MonkoOrgMembersRepo,
                    permissionsChanged: List<PermissionsChangedListener>,
                ->
                OrgMembersStorage.Vault(repo = repo, permissionsChanged = permissionsChanged)
            }

            singleton(MonkoOrgMembersRepo.Fixtures::class)
        }
    }

    /**
     * Super-users of [userType] operate the SaaS (ULTRA-00044): the organisations API ([OrgsApiFeature]) is served to
     * them only, and only they pass `OrgAwareParam` routes of an org other than their selected one. Without this call
     * the organisations API is not served and nobody crosses orgs: a super-user is bound to its selected org.
     * One operator user type per saas config block: a second call with another type fails. A call in another
     * `funktorSaas` block is not seen by this check.
     */
    fun operatorAccess(userType: String) {
        val access = SaasOperatorAccess(userType = userType)

        check(operatorType == null || operatorType == userType) {
            "operatorAccess(userType = '$userType'): already called with userType '$operatorType'; " +
                    "an app has one operator user type"
        }
        operatorType = userType

        with(kontainer) {
            instance(access)
            singleton(OrgsApiFeature::class)
        }
    }

    /**
     * Ensures an organisation with the given [slug]/[name] exists on every app startup — the
     * single-tenant / default-org story: users then always resolve exactly one org and never see
     * an org picker.
     *
     * Registers an [EnsureOrganisationOnAppStarting] hook. Calling this more than once replaces the
     * previously configured default organisation.
     */
    fun ensureOrganisation(slug: String, name: String) {
        val normalized = normalizeSlug(slug)
        require(normalized.isNotBlank()) { "ensureOrganisation requires a non-blank slug" }

        with(kontainer) {
            singleton(EnsureOrganisationOnAppStarting::class) { orgs: OrgsStorage ->
                EnsureOrganisationOnAppStarting(orgs = orgs, slug = normalized, name = name)
            }
        }
    }
}

/**
 * Startup hook that idempotently ensures a default organisation exists (see
 * [FunktorSaasBuilder.ensureOrganisation]). Runs at [AppLifeCycleHooks.ExecutionOrder.Normal], i.e.
 * after the repositories have been ensured. It does not run when a start check found an error. Log-only on purpose:
 * a failure is logged by the lifecycle and reports no start finding.
 */
class EnsureOrganisationOnAppStarting(
    private val orgs: OrgsStorage,
    private val slug: String,
    private val name: String,
) : AppLifeCycleHooks.OnAppStarting {
    override suspend fun onAppStarting(application: Application) {
        orgs.ensureBySlug(slug = slug, name = name)
    }
}
