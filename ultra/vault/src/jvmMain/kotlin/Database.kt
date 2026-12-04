package io.peekandpoke.ultra.vault

import io.peekandpoke.ultra.common.Lookup
import io.peekandpoke.ultra.common.SimpleLookup
import io.peekandpoke.ultra.vault.hooks.HookCheck
import io.peekandpoke.ultra.vault.hooks.HookCheckReport
import io.peekandpoke.ultra.vault.hooks.HookMarkers
import io.peekandpoke.ultra.vault.hooks.VaultHookMarkers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlin.reflect.KClass

/**
 * Registry of all [Repository] instances, and the entry point for looking them up.
 *
 * Repositories can be found by their own class, by their [Repository.name] or by the entity type
 * they store. The latter two searches walk the full repository list, so their results are cached in
 * [repoClassLookup] (by type, misses included; by name, only names that resolve, see [SharedRepoClassLookup]) —
 * a kontainer singleton, while [Database] itself is dynamic (see [Ultra_Vault]).
 *
 * [hookMarkers] are all registered [HookMarkers]; [validateHooks] checks the repositories against their pairs.
 */
class Database(
    private val repositories: Lookup<Repository<*>>,
    private val repoClassLookup: SharedRepoClassLookup,
    private val hookMarkers: Lazy<List<HookMarkers>>,
) {
    companion object {
        /** The default of `onFailure`: failures are only collected into the final [VaultException]. */
        private val NO_REPORT: (Repository<*>, Throwable) -> Unit = { _, _ -> }

        /** A database without any repositories, e.g. as a placeholder in tests. */
        val withNoRepos = Database(
            repositories = SimpleLookup { emptyList() },
            repoClassLookup = SharedRepoClassLookup(),
            hookMarkers = lazy { listOf(VaultHookMarkers()) },
        )

        /**
         * Creates a standalone database outside of a kontainer, e.g. for tests.
         *
         * [repos] is evaluated lazily on the first lookup and the result is kept, so repositories
         * added afterwards are not picked up. [hookMarkers] defaults to the pairs vault ships.
         */
        fun of(
            hookMarkers: List<HookMarkers> = listOf(VaultHookMarkers()),
            repos: () -> List<Repository<*>>,
        ) = Database(
            repositories = SimpleLookup(repos),
            repoClassLookup = SharedRepoClassLookup(),
            hookMarkers = lazy { hookMarkers },
        )
    }

    /** All registered repositories. */
    fun getRepositories(): List<Repository<*>> {
        return repositories.all()
    }

    /**
     * Creates every repository in the database and sets up its indexes.
     *
     * One failing repository does not stop the others: [onFailure] hears of each failure as it happens, and afterwards
     * a [VaultException] names every one that failed.
     */
    suspend fun ensureRepositories(onFailure: (Repository<*>, Throwable) -> Unit = NO_REPORT) {
        forEachRepository("ensureRepositories", onFailure) { repo ->
            repo.ensure()
        }
    }

    /** Reports missing and excess indexes per repository, without changing anything. */
    suspend fun validateIndexes(): List<VaultModels.IndexesInfo> {
        return repositories.all().map { repo ->
            repo.validateIndexes()
        }
    }

    /**
     * Checks every repository's stored type against the marker-to-hook pairs of all [HookMarkers], without changing
     * anything.
     *
     * A marker without its hook is an error, a hook without its marker a warning. A Funktor app runs this at start
     * and does not start on an error.
     */
    fun validateHooks(): HookCheckReport {
        return HookCheck.check(
            repositories = repositories.all(),
            pairs = hookMarkers.value.flatMap { it.pairs },
        )
    }

    /**
     * Brings indexes in line with their definitions, then reports the state as [validateIndexes] would.
     *
     * Missing indexes are created. An index whose fields changed is dropped and re-created, so this is not
     * purely additive; one whose type or options changed is kept and logged as a warning (it shows as
     * missing and excess in the result; [recreateIndexes] rebuilds it). Indexes that are not defined at
     * all are left untouched, so `excessIndexes` in the result is informational here; only
     * [recreateIndexes] clears those.
     *
     * One failing repository does not stop the others: [onFailure] hears of each failure as it happens, and afterwards
     * a [VaultException] names every one that failed.
     */
    suspend fun ensureIndexes(onFailure: (Repository<*>, Throwable) -> Unit = NO_REPORT): List<VaultModels.IndexesInfo> {
        forEachRepository("ensureIndexes", onFailure) { repo ->
            repo.ensureIndexes()
        }

        return validateIndexes()
    }

    /**
     * Drops and re-creates all indexes and reports the resulting state, as [validateIndexes] would.
     *
     * One failing repository does not stop the others: [onFailure] hears of each failure as it happens, and afterwards
     * a [VaultException] names every one that failed.
     */
    suspend fun recreateIndexes(onFailure: (Repository<*>, Throwable) -> Unit = NO_REPORT): List<VaultModels.IndexesInfo> {
        forEachRepository("recreateIndexes", onFailure) { repo ->
            repo.recreateIndexes()
        }

        return validateIndexes()
    }

    /**
     * Runs [block] for every repository, telling [onFailure] of each failure as it happens, then throws a
     * [VaultException] naming those that failed: the first error is its cause, the others are suppressed in it.
     * Cancellation of the caller is rethrown at once.
     */
    private suspend fun forEachRepository(
        operation: String,
        onFailure: (Repository<*>, Throwable) -> Unit,
        block: suspend (Repository<*>) -> Unit,
    ) {
        val all = repositories.all()
        val failures = mutableListOf<Pair<Repository<*>, Throwable>>()

        all.forEach { repo ->
            try {
                block(repo)
            } catch (e: Throwable) {
                if (e is CancellationException && !currentCoroutineContext().isActive) throw e

                failures.add(repo to e)
                onFailure(repo, e)
            }
        }

        if (failures.isEmpty()) return

        throw VaultException(
            "$operation failed for ${failures.size} of ${all.size} repositories: " +
                    failures.joinToString(", ") { "'${it.first.name}'" } + ". The others completed.",
            failures.first().second,
        ).apply {
            failures.drop(1).forEach { addSuppressed(it.second) }
        }
    }

    /** Checks whether any repository stores the given [type]. */
    fun <T : Any> hasRepositoryStoring(type: KClass<T>): Boolean {
        return getRepositoryStoringOrNull(type) != null
    }

    /** Gets the repository storing the given [type], or throws a [VaultException]. */
    fun <T : Any> getRepositoryStoring(type: KClass<T>): Repository<T> {
        return getRepositoryStoringOrNull(type)
            ?: throw VaultException("No repository stores the type '$type'")
    }

    /**
     * Gets the first repository whose [Repository.stores] accepts [type], or null.
     *
     * Both hits and misses are cached, so a type that resolved to nothing once keeps resolving to
     * nothing for the lifetime of [repoClassLookup].
     */
    fun <T : Any> getRepositoryStoringOrNull(type: KClass<T>): Repository<T>? {

        val cls = repoClassLookup.getOrPut(type) {
            repositories.all()
                .firstOrNull { it.stores(type) }
                ?.let { it::class }
        }

        return cls?.let {
            @Suppress("UNCHECKED_CAST")
            getRepository(it) as Repository<T>
        }
    }

    /**
     * Gets the repository registered under exactly [cls], or throws a [VaultException].
     *
     * The match is on the runtime class, not on subtypes — a super class of a registered repository
     * does not resolve.
     */
    fun <T : Repository<*>> getRepository(cls: KClass<T>): T {
        return repositories.getOrNull(cls)
            ?: throw VaultException("No repository of class '$cls' is registered.")
    }

    /** Gets the repository registered under exactly [T], or throws a [VaultException]. */
    inline fun <reified T : Repository<*>> getRepository() = getRepository(T::class)

    /** Gets the repository with the given [Repository.name], or throws a [VaultException]. */
    fun getRepository(name: String): Repository<*> {
        return getRepositoryOrNull(name)
            ?: throw VaultException("No repository with name '$name' was found")
    }

    /** Gets the repository with the given [Repository.name], or null. */
    internal fun getRepositoryOrNull(name: String): Repository<*>? {
        val cls = repoClassLookup.getOrPut(name) {
            repositories.all().firstOrNull { it.name == name }?.let { it::class }
        }

        return cls?.let { getRepository(it) }
    }
}
