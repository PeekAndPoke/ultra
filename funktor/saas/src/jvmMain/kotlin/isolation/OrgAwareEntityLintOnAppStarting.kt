package io.peekandpoke.funktor.saas.isolation

import io.ktor.server.application.Application
import io.ktor.server.application.log
import io.peekandpoke.funktor.core.lifecycle.AppLifeCycleHooks
import io.peekandpoke.funktor.core.lifecycle.AppStartFindings
import io.peekandpoke.funktor.saas.domain.Organisation
import io.peekandpoke.ultra.vault.Database
import org.slf4j.Logger
import kotlin.coroutines.cancellation.CancellationException
import kotlin.reflect.KClass
import kotlin.reflect.full.primaryConstructor

/**
 * Warns at start about stored entity types that look org-owned but do not implement [OrgAware] (ULTRA-00094 item 2).
 *
 * [OrgIsolationBootCheck] forces a route to declare its org only for [OrgAware] entities, so an org-owned entity
 * without the marker gets no signal at all. The detection is heuristic, so this is a WARNING, never an error
 * (maintainer, 2026-12-09): a field typed [Organisation] or a reference to it, or a field named like one
 * ([ORG_FIELD_NAMES]).
 */
class OrgAwareEntityLintOnAppStarting(
    private val database: Database,
    /** Optional: the saas module also runs in kontainers without funktor core; then the warnings go to the log. */
    private val findings: AppStartFindings?,
) : AppLifeCycleHooks.OnAppStarting {

    companion object {
        /** The source of the findings. */
        const val SOURCE = "Org-aware entity lint"

        /** Field names that suggest an owning organisation. */
        val ORG_FIELD_NAMES = setOf("org", "orgId", "organisation", "organisationId", "organization", "organizationId")

        /**
         * Why [cls] looks org-owned, e.g. "field 'org' references Organisation"; null when it does not, when it
         * implements [OrgAware], or when it cannot be stored itself (abstract, sealed, an interface).
         */
        fun orgOwnershipHint(cls: KClass<*>): String? {
            if (OrgAware::class.java.isAssignableFrom(cls.java)) return null
            if (cls.isAbstract || cls.isSealed || cls.java.isInterface) return null

            val params = cls.primaryConstructor?.parameters.orEmpty()

            params.firstOrNull { param ->
                val type = param.type
                type.classifier == Organisation::class ||
                        type.arguments.any { it.type?.classifier == Organisation::class }
            }?.let { return "field '${it.name}' references Organisation" }

            params.firstOrNull { it.name in ORG_FIELD_NAMES }
                ?.let { return "field '${it.name}' is named like an organisation reference" }

            return null
        }
    }

    override val executionOrder = AppLifeCycleHooks.ExecutionOrder.StartChecks

    override suspend fun onAppStarting(application: Application) {
        report(application.log)
    }

    /** Reports one warning per entity type that looks org-owned; a lint that cannot run is a warning too. */
    @Suppress("TooGenericExceptionCaught")
    internal fun report(log: Logger) {
        val hints = try {
            database.getRepositories()
                .flatMap { repo -> repo.getAllStoredClasses().map { cls -> cls to repo.name } }
                .groupBy({ it.first }, { it.second })
                .mapNotNull { (cls, repos) -> orgOwnershipHint(cls)?.let { Triple(cls, repos, it) } }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            log.warn("$SOURCE could not run", e)
            warn(log, "$SOURCE could not run (${e::class.simpleName}), see the log")
            return
        }

        hints.forEach { (cls, repos, hint) ->
            val name = cls.simpleName ?: cls.toString()

            warn(
                log,
                "Entity '$name' (repository ${repos.joinToString { "'$it'" }}) looks org-owned ($hint) but does " +
                        "not implement OrgAware, so no route resolving it is forced to declare its org: a " +
                        "cross-org IDOR risk. Implement OrgAware on '$name', or ignore this if it is not org-owned.",
            )
        }
    }

    private fun warn(log: Logger, message: String) = when (val findings = findings) {
        null -> log.warn("$SOURCE: $message")
        else -> findings.warning(SOURCE, message)
    }
}
