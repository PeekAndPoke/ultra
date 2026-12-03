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
     * Vault-backed storage, delegating to a backend [Repo] (Karango or Monko). A save that changes what a token carries
     * about the org (anything but its name and slug: plan, status, branches) tells [permissionsChanged] about every
     * live member ([members]) in one call: their sessions' tokens become stale (funktor auth).
     *
     * "Changed" compares the row read before the save with the row read back after it, so a concurrent save that
     * landed is seen too. The residue is the lost update: a save that overwrites a concurrent one made between those
     * two reads leaves tokens refreshed in that moment carrying the overwritten value, until the next bump.
     *
     * A bump that fails (the save has landed) is thrown, not retried: repair it with
     * `authSystem.permissionsChanged(null, memberIds)`, not by saving again (an unchanged save bumps nobody).
     *
     * Listeners without [members] fail the construction; the storage is built per request once a listener is per
     * request (funktor auth's is), so in custom wiring that check runs per request.
     */
    class Vault(
        private val repo: Repo,
        private val members: OrgMembersStorage.Vault.Repo? = null,
        private val permissionsChanged: List<PermissionsChangedListener> = emptyList(),
    ) : OrgsStorage {
        init {
            // Listeners without a way to find the members would bump nobody, silently
            require(members != null || permissionsChanged.isEmpty()) {
                "OrgsStorage.Vault needs the org members repo to tell the permission listeners about org changes"
            }
        }

        interface Repo : Repository<Organisation> {
            suspend fun findBySlug(slug: String): Stored<Organisation>?
        }

        override suspend fun findAll(): List<Stored<Organisation>> = repo.findAll().toList()
        override suspend fun findById(id: String): Stored<Organisation>? = repo.findById(id)
        override suspend fun findBySlug(slug: String): Stored<Organisation>? = repo.findBySlug(slug)
        override suspend fun create(organisation: Organisation): Stored<Organisation> = repo.insert(organisation)

        override suspend fun save(organisation: Storable<Organisation>): Stored<Organisation> {
            if (permissionsChanged.isEmpty()) return repo.save(organisation)

            val before = repo.findById(organisation._id)
            val saved = repo.save(organisation)
            // Read back: what is stored now, a concurrent save included
            val after = repo.findById(saved._id) ?: saved

            if (before == null || carriesChange(before.value, after.value)) changed(saved)

            return saved
        }

        /** True when [after] differs from [before] in anything a token carries: all but the name, slug and stamps. */
        private fun carriesChange(before: Organisation, after: Organisation): Boolean =
            before.copy(
                name = after.name, slug = after.slug, createdAt = after.createdAt, updatedAt = after.updatedAt,
            ) != after

        /** After the write landed, so not cancellable: a lost bump would leave the members' tokens current. */
        private suspend fun changed(org: Stored<Organisation>) = withContext(NonCancellable) {
            if (permissionsChanged.isEmpty()) return@withContext

            val userIds = members?.findByOrg(org.asRef)?.map { it.value.userId }?.toSet().orEmpty()

            permissionsChanged.notifyAll(userIds)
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
