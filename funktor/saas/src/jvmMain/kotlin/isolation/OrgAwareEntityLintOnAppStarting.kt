package io.peekandpoke.funktor.saas.isolation

import io.ktor.server.application.Application
import io.ktor.server.application.log
import io.peekandpoke.funktor.core.lifecycle.AppLifeCycleHooks
import io.peekandpoke.funktor.core.lifecycle.AppStartFindings
import io.peekandpoke.funktor.saas.domain.Organisation
import io.peekandpoke.ultra.security.user.OrgId
import io.peekandpoke.ultra.vault.Database
import org.slf4j.Logger
import kotlin.reflect.KClass
import kotlin.reflect.full.primaryConstructor

/**
 * Warns at start about stored entity types that look org-owned but do not implement [OrgAware] (ULTRA-00094 item 2).
 *
 * [OrgIsolationBootCheck] forces a route to declare its org only for [OrgAware] entities, so an org-owned entity
 * without the marker gets no signal at all. The detection is heuristic, so this is a WARNING, never an error
 * (maintainer, 2026-12-09): a field typed [Organisation] or [OrgId], or with one as a type argument, or a field
 * named like one ([ORG_FIELD_NAMES]).
 *
 * It also warns about a repository's base type that is not [OrgAware] while some of its subtypes are: a route param
 * `Stored<Base>` is not forced to declare its org (the backstop named by [OrgIsolationBootCheck]).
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
                val org = (listOf(type.classifier) + type.arguments.map { it.type?.classifier })
                    .firstOrNull { it in ORG_TYPES } as? KClass<*>

                org?.let { "field '${param.name}' references ${it.simpleName}" }
            }?.let { return it }

            params.firstOrNull { it.name in ORG_FIELD_NAMES }
                ?.let { return "field '${it.name}' is named like an organisation reference" }

            return null
        }

        /** The [OrgAware] subtypes of the base [root] among [stored], when [root] itself is not [OrgAware]. */
        internal fun orgAwareSubtypes(root: KClass<*>, stored: Collection<KClass<*>>): List<KClass<*>> =
            if (isOrgAware(root)) emptyList() else stored.filter { it != root && isOrgAware(it) }

        private fun isOrgAware(cls: KClass<*>) = OrgAware::class.java.isAssignableFrom(cls.java)

        private fun nameOf(cls: KClass<*>) = cls.simpleName ?: cls.toString()
    }

    override val executionOrder = AppLifeCycleHooks.ExecutionOrder.StartChecks

    override suspend fun onAppStarting(application: Application) {
        report(application.log)
    }

    /**
     * Reports one warning per entity type that looks org-owned and one per base over [OrgAware] subtypes. A
     * repository or class that cannot be checked is a warning naming it; the others are still checked.
     */
    internal fun report(log: Logger) {
        val repositories = attempt(log, "the repositories") { database.getRepositories() } ?: return

        val stored = repositories.flatMap { repo ->
            attempt(log, "repository '${repo.name}'") {
                val classes = repo.getAllStoredClasses()
                val root = repo.storedType.type.classifier as KClass<*>

                orgAwareSubtypes(root, classes).takeIf { it.isNotEmpty() }?.let { subtypes ->
                    warnBase(log, root = nameOf(root), repo = repo.name, subtypes = subtypes.map { nameOf(it) })
                }

                classes.map { cls -> cls to repo.name }
            }.orEmpty()
        }

        stored.groupBy({ it.first }, { it.second }).forEach { (cls, repos) ->
            val name = nameOf(cls)
            val hint = attempt(log, "entity '$name'") { orgOwnershipHint(cls) } ?: return@forEach

            warn(
                log,
                "Entity '$name' (repository ${repos.joinToString { "'$it'" }}) looks org-owned ($hint) but does " +
                        "not implement OrgAware, so no route resolving it is forced to declare its org: a " +
                        "cross-org IDOR risk. Implement OrgAware on '$name', or ignore this if it is not org-owned.",
            )
        }
    }

    private fun warnBase(log: Logger, root: String, repo: String, subtypes: List<String>) = warn(
        log,
        "Entity base '$root' (repository '$repo') is not OrgAware but its subtypes ${subtypes.joinToString()} are: " +
                "a route param Stored<$root> is not forced to declare its org. Declare OrgAware on '$root', or make " +
                "such routes OrgAwareParam.",
    )

    /** Runs [block]; a failure is one warning naming [what] (its stack trace in the log), answered with null. */
    @Suppress("TooGenericExceptionCaught")
    private fun <T> attempt(log: Logger, what: String, block: () -> T): T? = try {
        block()
    } catch (e: Throwable) {
        // Throwable: reflection fails with Errors too (KotlinReflectionInternalError); never a JVM in trouble
        if (e is VirtualMachineError) throw e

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
