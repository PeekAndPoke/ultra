package io.peekandpoke.funktor.saas.isolation

import io.ktor.server.application.Application
import io.ktor.server.application.log
import io.peekandpoke.funktor.core.lifecycle.AppLifeCycleHooks
import io.peekandpoke.funktor.core.lifecycle.AppStartFindings
import io.peekandpoke.funktor.saas.domain.Organisation
import io.peekandpoke.ultra.security.user.OrgId
import io.peekandpoke.ultra.vault.Database
import io.peekandpoke.ultra.vault.Ref
import io.peekandpoke.ultra.vault.Storable
import org.slf4j.Logger
import kotlin.reflect.KClass
import kotlin.reflect.full.primaryConstructor

/**
 * Warns at start about stored entity types that look org-owned but do not implement [OrgAware] (ULTRA-00094 item 2).
 *
 * [OrgIsolationBootCheck] forces a route to declare its org only for [OrgAware] entities, so an org-owned entity
 * without the marker gets no signal at all. The detection is heuristic, so this is a WARNING, never an error
 * (maintainer, 2026-12-09): a field typed [Organisation] or [OrgId], or a single reference to one (`Ref`, `Stored`,
 * any `Storable`; not a collection or map of them, maintainer 2026-12-10), or a field named like one
 * ([ORG_FIELD_NAMES]). A base type over [OrgAware] subtypes is [OrgIsolationBootCheck]'s, an error there.
 *
 * Nothing it meets stops the start: a failure, a `StackOverflowError` from a cycle in polymorphic child types
 * included, is a warning naming what could not be checked. Only an `OutOfMemoryError` is rethrown; the start
 * reports that as an error, as for any start check that throws.
 */
class OrgAwareEntityLintOnAppStarting(
    /** Optional: saas runs on its Null storages without a vault; then there is nothing to check. */
    private val database: Database?,
    /** Optional: the saas module also runs in kontainers without funktor core; then the warnings go to the log. */
    private val findings: AppStartFindings?,
) : AppLifeCycleHooks.OnAppStarting {

    /** Why a class looks org-owned; a seam for tests (the kontainer builds this class by its primary constructor). */
    internal var hintOf: (KClass<*>) -> String? = ::orgOwnershipHint

    companion object {
        /** The source of the findings. */
        const val SOURCE = "Org-aware entity lint"

        /** Field names that suggest an owning organisation. */
        internal val ORG_FIELD_NAMES =
            setOf("org", "orgId", "orgRef", "organisation", "organisationId", "organization", "organizationId")

        private val ORG_TYPES: Set<KClass<*>> = setOf(Organisation::class, OrgId::class)

        /**
         * Why [cls] looks org-owned, e.g. "field 'org' references Organisation"; null when it does not, when it
         * implements [OrgAware], or when it cannot be stored itself (abstract, sealed, an interface).
         */
        internal fun orgOwnershipHint(cls: KClass<*>): String? {
            if (isOrgAware(cls)) return null
            if (cls.isAbstract || cls.isSealed || cls.java.isInterface) return null

            val params = cls.primaryConstructor?.parameters.orEmpty()

            params.firstNotNullOfOrNull { param ->
                val type = param.type
                val wrapper = type.classifier as? KClass<*>
                // The type itself, or the argument of a single reference; never a collection's or a map's
                val referenced = when {
                    wrapper == null -> null
                    wrapper == Ref::class || Storable::class.java.isAssignableFrom(wrapper.java) ->
                        type.arguments.firstOrNull()?.type?.classifier

                    else -> wrapper
                }

                (referenced as? KClass<*>)?.takeIf { it in ORG_TYPES }
                    ?.let { "field '${param.name}' references ${it.simpleName}" }
            }?.let { return it }

            params.firstOrNull { it.name in ORG_FIELD_NAMES }
                ?.let { return "field '${it.name}' is named like an organisation reference" }

            return null
        }

        private fun isOrgAware(cls: KClass<*>) = OrgAware::class.java.isAssignableFrom(cls.java)

        private fun nameOf(cls: KClass<*>) = cls.simpleName ?: cls.java.name
    }

    override val executionOrder = AppLifeCycleHooks.ExecutionOrder.StartChecks

    override suspend fun onAppStarting(application: Application) {
        report(application.log)
    }

    /**
     * Reports one warning per entity type that looks org-owned. A repository or class that cannot be checked is a
     * warning naming it; the others are still checked. Whatever escapes that is one warning too.
     */
    internal fun report(log: Logger) {
        attempt(log, "the entities") { reportEach(log) }
    }

    private fun reportEach(log: Logger) {
        val database = database ?: return
        val repositories = attempt(log, "the repositories") { database.getRepositories() } ?: return

        val stored = repositories.flatMap { repo ->
            attempt(log, "repository '${repo.name}'") {
                repo.getAllStoredClasses().map { cls -> cls to repo.name }
            }.orEmpty()
        }

        stored.groupBy({ it.first }, { it.second }).forEach { (cls, repos) ->
            val name = nameOf(cls)
            val hint = attempt(log, "entity '$name'") { hintOf(cls) } ?: return@forEach

            warn(
                log,
                "Entity '$name' (repository ${repos.joinToString { "'$it'" }}) looks org-owned ($hint) but does " +
                        "not implement OrgAware, so no route resolving it is forced to declare its org: a " +
                        "cross-org IDOR risk. Implement OrgAware on '$name', or ignore this if it is not org-owned.",
            )
        }
    }

    /** Runs [block]; a failure is one warning naming [what] (its stack trace in the log), answered with null. */
    @Suppress("TooGenericExceptionCaught")
    private fun <T> attempt(log: Logger, what: String, block: () -> T): T? = try {
        block()
    } catch (e: Throwable) {
        // Throwable: reflection fails with Errors too (KotlinReflectionInternalError), getChildren with a
        // StackOverflowError on a childTypes cycle; only an OutOfMemoryError is rethrown
        if (e is OutOfMemoryError) throw e

        val message = "could not check $what (${e::class.simpleName}), see the log"

        log.warn("$SOURCE: $message", e)
        findings?.warning(SOURCE, message)

        null
    }

    private fun warn(log: Logger, message: String) = when (val findings = findings) {
        null -> log.warn("$SOURCE: $message")
        else -> findings.warning(SOURCE, message)
    }
}
