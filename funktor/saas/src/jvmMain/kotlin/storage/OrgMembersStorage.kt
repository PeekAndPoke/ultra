package io.peekandpoke.funktor.saas.storage

import io.peekandpoke.funktor.saas.domain.OrgMember
import io.peekandpoke.funktor.saas.domain.Organisation
import io.peekandpoke.ultra.datetime.Kronos
import io.peekandpoke.ultra.security.user.UserId
import io.peekandpoke.ultra.vault.Ref
import io.peekandpoke.ultra.vault.Repository
import io.peekandpoke.ultra.vault.Storable
import io.peekandpoke.ultra.vault.Stored
import io.peekandpoke.ultra.vault.addons.SoftDelete

/**
 * Storage for [OrgMember]s — the org↔user membership collection, unique per (org, userId).
 *
 * The [Null] object is registered by default; selecting a backend via `funktorSaas { useKarango() }`
 * or `useMonko()` swaps in the [Vault] implementation.
 */
interface OrgMembersStorage {

    /** No-op storage — reads return empty, writes fail loudly. Active until a backend is selected. */
    class Null : OrgMembersStorage {
        override suspend fun findByUser(userId: UserId): List<Stored<OrgMember>> = emptyList()
        override suspend fun findByOrg(org: Ref<Organisation>): List<Stored<OrgMember>> = emptyList()
        override suspend fun findByOrgAndUser(org: Ref<Organisation>, userId: UserId): Stored<OrgMember>? = null
        override suspend fun findByOrgAndUserIncludingDeleted(org: Ref<Organisation>, userId: UserId): Stored<OrgMember>? =
            null

        override suspend fun add(
            org: Stored<Organisation>,
            userId: UserId,
            roles: Set<String>,
            branchIds: Set<String>,
        ): Stored<OrgMember> = notConfigured()

        override suspend fun save(member: Storable<OrgMember>): Stored<OrgMember> = notConfigured()
        override suspend fun remove(member: Stored<OrgMember>) { notConfigured() } // a write — fail loud
        override suspend fun clear() { /* noop — mirrors OrgsStorage.Null */ }

        private fun notConfigured(): Nothing =
            error("OrgMembersStorage backend not configured — call useKarango() or useMonko() on funktorSaas { }")
    }

    /** Vault-backed storage, delegating to a backend [Repo] (Karango or Monko). */
    class Vault(private val repo: Repo) : OrgMembersStorage {
        interface Repo : Repository<OrgMember> {
            suspend fun findByUser(userId: UserId): List<Stored<OrgMember>>
            suspend fun findByOrg(org: Ref<Organisation>): List<Stored<OrgMember>>
            suspend fun findByOrgAndUser(org: Ref<Organisation>, userId: UserId): Stored<OrgMember>?
            suspend fun findByOrgAndUserIncludingDeleted(org: Ref<Organisation>, userId: UserId): Stored<OrgMember>?
        }

        override suspend fun findByUser(userId: UserId) = repo.findByUser(userId)
        override suspend fun findByOrg(org: Ref<Organisation>) = repo.findByOrg(org)
        override suspend fun findByOrgAndUser(org: Ref<Organisation>, userId: UserId) =
            repo.findByOrgAndUser(org, userId)

        override suspend fun findByOrgAndUserIncludingDeleted(org: Ref<Organisation>, userId: UserId) =
            repo.findByOrgAndUserIncludingDeleted(org, userId)

        override suspend fun save(member: Storable<OrgMember>) = repo.save(member)
        override suspend fun clear() { repo.removeAll() }

        override suspend fun add(
            org: Stored<Organisation>,
            userId: UserId,
            roles: Set<String>,
            branchIds: Set<String>,
        ): Stored<OrgMember> {
            val retained = repo.findByOrgAndUserIncludingDeleted(org.asRef, userId)

            // A soft-deleted row still holds the unique (org, userId) slot: reactivate it rather than insert.
            if (retained != null && retained.value().softDelete != null) {
                return repo.save(
                    retained.modify { it.copy(roles = roles, branchIds = branchIds, softDelete = null) }
                )
            }

            // No row, or a LIVE one: insert, and the unique index rejects a duplicate of a live member.
            return repo.insert(
                OrgMember(org = org.asRef, userId = userId, roles = roles, branchIds = branchIds)
            )
        }

        override suspend fun remove(member: Stored<OrgMember>) {
            // Soft-delete: retain the row as an audit record. Reads exclude it (the repos' notDeleted filter).
            repo.save(member.modify { it.withSoftDelete(SoftDelete(deletedAt = Kronos.systemUtc.instantNow())) })
        }
    }

    /** Every organisation the given [userId] belongs to. Backs the realm `getMemberships()` hook. */
    suspend fun findByUser(userId: UserId): List<Stored<OrgMember>>

    /** Every member of the given [org]. */
    suspend fun findByOrg(org: Ref<Organisation>): List<Stored<OrgMember>>

    /** The single membership of [userId] in [org], or `null`. */
    suspend fun findByOrgAndUser(org: Ref<Organisation>, userId: UserId): Stored<OrgMember>?

    /**
     * The single membership of [userId] in [org] INCLUDING a soft-deleted one, or `null`. Unlike
     * [findByOrgAndUser] this does NOT hide soft-deleted rows — reactivation/audit paths need to see
     * the retained `(org, userId)` slot that the unique index still holds.
     */
    suspend fun findByOrgAndUserIncludingDeleted(org: Ref<Organisation>, userId: UserId): Stored<OrgMember>?

    /**
     * Adds [userId] to [org] with the given [roles] and [branchIds].
     *
     * A pair removed earlier is REACTIVATED: the retained row (same `_id`) gets its `softDelete`
     * cleared and the given roles and branchIds, so there is still one row per pair. Its `createdAt`
     * is kept. A pair that is already a LIVE member throws (the unique `(org, userId)` index).
     */
    suspend fun add(
        org: Stored<Organisation>,
        userId: UserId,
        roles: Set<String> = emptySet(),
        branchIds: Set<String> = emptySet(),
    ): Stored<OrgMember>

    suspend fun save(member: Storable<OrgMember>): Stored<OrgMember>

    /** Soft-deletes the membership (retains an audit row; excluded from all reads). */
    suspend fun remove(member: Stored<OrgMember>)
    suspend fun clear()
}
