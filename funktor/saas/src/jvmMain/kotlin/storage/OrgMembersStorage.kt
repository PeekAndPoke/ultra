package io.peekandpoke.funktor.saas.storage

import io.peekandpoke.funktor.saas.domain.OrgMember
import io.peekandpoke.funktor.saas.domain.Organisation
import io.peekandpoke.funktor.core.security.PermissionsChangedListener
import io.peekandpoke.ultra.datetime.Kronos
import io.peekandpoke.ultra.security.user.UserId
import io.peekandpoke.ultra.vault.Ref
import io.peekandpoke.ultra.vault.Repository
import io.peekandpoke.ultra.vault.Storable
import io.peekandpoke.ultra.vault.Stored
import io.peekandpoke.ultra.vault.addons.SoftDelete
import io.peekandpoke.ultra.vault.value
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * Storage for [OrgMember]s — the org↔user membership collection, unique per (org, userId).
 *
 * The [Null] object is registered by default; selecting a backend via `funktorSaas { useKarango() }`
 * or `useMonko()` swaps in the [Vault] implementation.
 */
interface OrgMembersStorage {

    /** Thrown by [add] when [userId] is already a live member of [org]. */
    class AlreadyMemberException(val org: Ref<Organisation>, val userId: UserId) :
        IllegalStateException("${userId.value} is already a member of ${org._id}")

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

    /**
     * Vault-backed storage, delegating to a backend [Repo] (Karango or Monko). Every write tells [permissionsChanged]
     * about the member, after it landed: their sessions' tokens become stale (funktor auth).
     *
     * Holds no state of its own. funktor auth's listener is per request, so the kontainer builds this per request too
     * (a singleton that injects a dynamic is promoted): one small object, the repo stays a singleton.
     */
    class Vault(
        private val repo: Repo,
        private val permissionsChanged: List<PermissionsChangedListener> = emptyList(),
    ) : OrgMembersStorage {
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

        override suspend fun save(member: Storable<OrgMember>): Stored<OrgMember> {
            return repo.save(member).also { changed(it.value.userId) }
        }
        override suspend fun clear() { repo.removeAll() }

        override suspend fun add(
            org: Stored<Organisation>,
            userId: UserId,
            roles: Set<String>,
            branchIds: Set<String>,
        ): Stored<OrgMember> {
            // A live member first, so a tombstone is never picked while a live row exists
            if (repo.findByOrgAndUser(org.asRef, userId) != null) {
                throw OrgMembersStorage.AlreadyMemberException(org.asRef, userId)
            }

            val retained = repo.findByOrgAndUserIncludingDeleted(org.asRef, userId)

            val added = when {
                // No row: insert. The unique index still rejects a concurrent insert of the same pair.
                retained == null -> repo.insert(
                    OrgMember(org = org.asRef, userId = userId, roles = roles, branchIds = branchIds)
                )

                // Live by now: a concurrent add() reactivated it after the check above
                retained.value().softDelete == null ->
                    throw OrgMembersStorage.AlreadyMemberException(org.asRef, userId)

                // A soft-deleted row still holds the unique (org, userId) slot: reactivate it rather than insert.
                else -> repo.save(
                    retained.modify { it.copy(roles = roles, branchIds = branchIds, softDelete = null) }
                )
            }

            changed(userId)

            return added
        }

        override suspend fun remove(member: Stored<OrgMember>) {
            // Soft-delete: retain the row as an audit record. Reads exclude it (the repos' notDeleted filter).
            repo.save(member.modify { it.withSoftDelete(SoftDelete(deletedAt = Kronos.systemUtc.instantNow())) })

            changed(member.value.userId)
        }

        /** After the write landed, so not cancellable: a lost bump would leave the member's tokens current. */
        private suspend fun changed(userId: UserId) = withContext(NonCancellable) {
            permissionsChanged.forEach { it.permissionsChanged(userId) }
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
     * A pair removed earlier is REACTIVATED: the retained row (same `_id`) gets the given roles and
     * branchIds and its `softDelete` cleared, so the record of the removal is overwritten. Its
     * `createdAt` is kept, and there is still one row per pair.
     *
     * A pair that is already a LIVE member throws [AlreadyMemberException]. Not atomic: serialize adds
     * per org (as `B2bMembersApi` does with a per-org lock), or of concurrent reactivations the last wins.
     */
    suspend fun add(
        org: Stored<Organisation>,
        userId: UserId,
        roles: Set<String> = emptySet(),
        branchIds: Set<String> = emptySet(),
    ): Stored<OrgMember>

    suspend fun save(member: Storable<OrgMember>): Stored<OrgMember>

    /** Soft-deletes the membership (retains an audit row until [add] reactivates it; excluded from all reads). */
    suspend fun remove(member: Stored<OrgMember>)
    suspend fun clear()
}
