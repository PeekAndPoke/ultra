package io.peekandpoke.funktor.saas.storage

import io.peekandpoke.funktor.core.security.PermissionsChangedListener
import io.peekandpoke.funktor.saas.domain.Organisation
import io.peekandpoke.funktor.saas.domain.normalizeSlug
import io.peekandpoke.ultra.vault.Repository
import io.peekandpoke.ultra.vault.Storable
import io.peekandpoke.ultra.vault.Stored
import io.peekandpoke.ultra.vault.value
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * Storage for [Organisation]s.
 *
 * The [Null] object is registered by default; selecting a backend via `funktorSaas { useKarango() }`
 * or `useMonko()` swaps in the [Vault] implementation.
 */
interface OrgsStorage {

    /** No-op storage — reads return empty, writes fail loudly. Active until a backend is selected. */
    class Null : OrgsStorage {
        override suspend fun findAll(): List<Stored<Organisation>> = emptyList()
        override suspend fun findById(id: String): Stored<Organisation>? = null
        override suspend fun findBySlug(slug: String): Stored<Organisation>? = null
        override suspend fun create(organisation: Organisation): Stored<Organisation> = notConfigured()
        override suspend fun ensureBySlug(slug: String, name: String): Stored<Organisation> = notConfigured()
        override suspend fun save(organisation: Storable<Organisation>): Stored<Organisation> = notConfigured()
        override suspend fun clear() { /* noop */ }

        private fun notConfigured(): Nothing =
            error("OrgsStorage backend not configured — call useKarango() or useMonko() on funktorSaas { }")
    }

    /**
     * Vault-backed storage, delegating to a backend [Repo] (Karango or Monko). A save tells [permissionsChanged] about
     * every live member of the org ([members]): the token carries what it knows of the org (plan, status), so their
     * sessions' tokens become stale (funktor auth).
     */
    class Vault(
        private val repo: Repo,
        private val members: OrgMembersStorage.Vault.Repo? = null,
        private val permissionsChanged: List<PermissionsChangedListener> = emptyList(),
    ) : OrgsStorage {
        interface Repo : Repository<Organisation> {
            suspend fun findBySlug(slug: String): Stored<Organisation>?
        }

        override suspend fun findAll(): List<Stored<Organisation>> = repo.findAll().toList()
        override suspend fun findById(id: String): Stored<Organisation>? = repo.findById(id)
        override suspend fun findBySlug(slug: String): Stored<Organisation>? = repo.findBySlug(slug)
        override suspend fun create(organisation: Organisation): Stored<Organisation> = repo.insert(organisation)
        override suspend fun save(organisation: Storable<Organisation>): Stored<Organisation> {
            return repo.save(organisation).also { changed(it) }
        }

        /** After the write landed, so not cancellable: a lost bump would leave the members' tokens current. */
        private suspend fun changed(org: Stored<Organisation>) = withContext(NonCancellable) {
            if (permissionsChanged.isEmpty()) return@withContext

            members?.findByOrg(org.asRef)?.map { it.value.userId }?.distinct()?.forEach { userId ->
                permissionsChanged.forEach { it.permissionsChanged(userId) }
            }
        }
        override suspend fun clear() { repo.removeAll() }

        override suspend fun ensureBySlug(slug: String, name: String): Stored<Organisation> {
            val normalized = normalizeSlug(slug)
            require(normalized.isNotBlank()) { "ensureBySlug requires a non-blank slug" }

            repo.findBySlug(normalized)?.let { return it }

            return try {
                repo.insert(Organisation(slug = normalized, name = name))
            } catch (ex: Exception) {
                // Lost a create race against another caller/JVM — the unique slug index rejected the
                // insert. The winner's row now exists, so re-read it; rethrow if it genuinely isn't there.
                repo.findBySlug(normalized) ?: throw ex
            }
        }
    }

    suspend fun findAll(): List<Stored<Organisation>>
    suspend fun findById(id: String): Stored<Organisation>?
    suspend fun findBySlug(slug: String): Stored<Organisation>?
    suspend fun create(organisation: Organisation): Stored<Organisation>

    /**
     * Idempotently ensures an organisation with the given [slug] exists, creating it with [name] if
     * absent. Returns the existing or newly-created organisation. Safe to call on every startup.
     */
    suspend fun ensureBySlug(slug: String, name: String): Stored<Organisation>
    suspend fun save(organisation: Storable<Organisation>): Stored<Organisation>
    suspend fun clear()
}
