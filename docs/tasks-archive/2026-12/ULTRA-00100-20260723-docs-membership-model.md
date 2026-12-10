# ULTRA-00100: Docs follow-up: org membership model (OrgMember collection + getMemberships seam)

> **Status (2026-12-10): DONE.** COLLECTOR for a later documentation pass (capture what changed + anchors; do not write prose here). Created 2026-07-23 per the "framework change → doc task" standing rule.
>
> **Part of:** ULTRA-00260 (Docs backlog epic)

**Type:** documentation
**Triggering change:** the saas org-membership feature (ULTRA-00099 (org membership management)).

## What changed (framework surface — document when the feature stabilizes)

- **`OrgMember` collection** (`funktor/saas`): the first-class org↔user membership entity, unique
  `(org, userId)`, `OrgAware`; `OrgMembersStorage` (Null + Vault + Karango/Monko) via
  `funktorSaas { useKarango()/useMonko() }`. `userId` = the realm-qualified user `_id`.
- **`AuthRealm.getMemberships()` is now the membership seam.** Default is `emptySet()` (org-less
  realms need no override); org realms override it to source memberships from the collection via
  `OrgMembersStorage.sessionMembershipsOf(user._id)`. The session model (`OrgMembership` value
  object → `buildOrgPermissions` → JWT) is unchanged.
- **`HasOrgMemberships` was REMOVED.** Memberships are no longer embedded on the user record; the
  `AuthUser` interface stays data-only. Migration note for consumers: implement `getMemberships` on
  the realm (backed by the `OrgMember` collection or any source) instead of embedding a `memberships`
  field.
- **`OrgRole`** (`ultra/security`): reserved structural roles (`OWNER`/`ADMIN`) + role-set predicates
  (`Set<String>.isOrgOwner/isOrgAdmin/canManageOrgMembers`) + invariant helpers
  (`ownerIdsOf`/`wouldRemoveLastOwner`). Gate authorization via the AuthRule DSL (super-user bypass),
  not the raw predicate.
- **Reusable soft-delete filter** (framework addition): `karango/core/.../aql/softdelete.kt` and
  `monko/core/.../lang/dsl/softdelete.kt` add `notDeleted(entity.softDelete)` for `SoftDeletable`
  entities — vault soft-delete is a model-level convention with NO repo auto-filtering, so reads
  must exclude deleted rows explicitly. `OrgMember` uses it; `remove` soft-deletes (audit + recover).
- **Member-management API pattern** (demo b2b, `B2bMembersApi`): the reference shape for tenant
  member management — URL-org `OrgAwareParam` + `OrgAware` member param (isolation for free),
  owner-only ownership (admins manage members, owners manage ownership), atomic last-owner via a
  per-org lock, `(org,userId)`-immutable role edits, soft-delete removal. STAYS in the b2b demo app
  (member administration is pure b2b) — NOT promoted to `funktor/saas`. Per the layer-placement
  principle (2026-07-24): only cross-cutting pieces that apply to all three apps (ops/b2b/b2b2c) go
  in framework; the shared primitives it composes (`OrgMember`/storage, isolation, `OrgRole`) already
  do. If ops later needs a member view it builds its own in the ops leaf, reusing those primitives.

## Anchors
- `funktor/saas/.../domain/OrgMember.kt`, `.../storage/OrgMembersStorage.kt`, `.../OrgMemberships.kt`
- `funktor/auth/.../AuthRealm.kt` (`getMemberships`), `funktor/auth/.../model/AuthUser.kt`
- `ultra/security/.../user/OrgRole.kt`, `OrgMembership.kt`

## Do NOT
- Do not write prose here — this is the collector; the doc pass writes the pages.
- Docs live in `docs-site/src/pages/ultra/*` + the LLM mirror templates `docs-site/src/data/llms/*.md`
  (never edit `docs-site/public/`).

## Premise check and what was written (2026-12-10, against master)

- Still holds: `OrgMember`, `OrgMembersStorage` (now also `findByOrgAndUserIncludingDeleted`, `add` reactivates a
  removed pair and throws `AlreadyMemberException` on a live one, ULTRA-00141/00142; every write marks the member's
  sessions stale, ULTRA-00136), `OrgRole` and its predicates, `notDeleted` in Karango and Monko.
- Already documented: the `getMemberships` seam with `sessionMembershipsOf` (auth page and mirror; left alone, the
  routes track is changing auth). `HasOrgMemberships` is gone from the code and no page names it, so no migration note.
- Written: `funktor/saas.astro` and the funktor mirror, a "Memberships" section (model, storage calls, remove and add
  semantics, `OrgRole` and the predicates, authorize with the DSL); `vault/repository.astro` and `llms/vault.md`, a
  "Soft delete" section (`SoftDeletable`, no automatic filtering, `notDeleted` in both backends).
- Not written: the demo's `B2bMembersApi` pattern (stays in the demo, as the ticket says).
- `pnpm run build` in `docs-site/`: 119 pages, no errors.

## History

- 2026-10-21: numbered ULTRA-00100 (was `docs/tasks/20260723-docs-membership-model.md`).
- 2026-12-10: premise checked against master; Memberships (saas) and Soft delete (vault) written, page and mirror. DONE-ready, for the coordinator to move.
- 2026-12-10: DONE.
