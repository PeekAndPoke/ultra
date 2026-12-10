# ULTRA-00039: Red-team: SaaS organisations (Phase O1)

> **Status (2026-07-24): NOT STARTED.** COLLECTED — do NOT execute during feature work; run in a dedicated pentest session
>
> **Part of:** ULTRA-00259 (Red-team sessions epic)

**Feature task:** ULTRA-00038 (saas organisation storage)
**Scope:** `funktor/saas` — `Organisation`/`Branch` entity, `OrgsStorage`, `OrgsApiFeature`,
`ensureOrganisation` startup hook.

> **Update (2026-12-10, triage):** ULTRA-00136 (session revocation) is merged; lines that wait on it are stale. Real
> today: an org with no owner (created in the ops app, nothing in the product adds one), and a super-user of
> another realm passing `OrgsApi` (floor `isSuperUser()`) and any org route that does not pin the user type.

## Attack scenarios to attempt

### Access control on the CRUD API (`OrgsApi`, all `isSuperUser()`)
- [ ] Non-super-user JWT (regular member) calls list/get/create/update — must be denied, not just
      hidden. Confirm 401/403, no data leak in the error body.
- [ ] Anonymous calls to every endpoint — must be 401 (list+create confirmed in tests; verify get/update).
- [ ] API-key caller with crafted permissions — can it reach org CRUD?

### IDOR / id handling
- [ ] `GET/PUT /api/orgs/{id}` with a `_key` for an org in a different collection or a forged
      `collection/key` — does `findById`/`DOCUMENT(repo, id)` leak or cross repos? Test id values
      containing `/`, `..`, AQL/Mongo metacharacters.
- [ ] Enumerate orgs by guessing `_key`s (are keys sequential/predictable?).

### Tenant isolation (becomes critical once O2 membership scoping lands)
- [ ] After O2: a tenant admin of org A attempts read/update of org B via id — must fail.
- [ ] Branch-id spoofing: create/update an org with branch ids colliding with another org's.

### Data-integrity / storage
- [ ] Slug uniqueness under concurrency (cross-JVM) — two creates with the same slug; confirm the
      unique index rejects the loser and no partial/duplicate rows.
- [ ] `ensureBySlug` race: many concurrent callers (simulate multi-JVM boot) — exactly one org, no
      exception surfaced (the catch→re-read path holds).
- [ ] Oversized/hostile payloads: huge `branches` list, very long slug/name, unicode/control chars.

### Startup hook
- [ ] `ensureOrganisation` mis-config (empty slug, duplicate default across realms) — does boot fail
      safe or create garbage? Confirm an `AppStartException` path vs silent bad state.

### Org membership management (OrgMember collection — from the 2026-07-23 Increment-1a review)
- [ ] **Last-owner removal RACE**: two parallel requests (remove owner u1 + demote owner u2) both
      pass a check-then-act `wouldRemoveLastOwner` → org ends with ZERO owners (owner-locked, no
      principal passes `canManageOrgMembers`). Confirm the Increment-2 mutation path is atomic.
- [ ] **Cross-org MOVE via `save` identity mutation**: a change-roles endpoint that echoes a
      client body through `OrgMembersStorage.save` — try to reassign `OrgMember.org`/`userId` to
      another org/user (only the `(org,userId)` unique collision is caught by storage).
- [ ] **Ownerless-org lockout**: create an org (or accept an invite) without seeding an `OWNER`
      `OrgMember` → permanently unmanageable org.
- [ ] **Orphan-row enumeration**: delete a user, then confirm no stale `OrgMember` rows still surface
      in `findByOrg` (operator/admin member lists) or inflate seat counts (cascade not yet built).
- [ ] **Cross-org member enumeration/mutation**: as a tenant admin of org A, hit
      `/orgs/{B}/members[/{member}]` — the `OrgIsolationGuard` (via `OrgMember` being `OrgAware`)
      must 404 both the caller-binding and the member∈org check.
- [ ] **Role escalation via changeRoles**: a non-owner/admin (or a member of another org) attempts
      to grant themselves `OWNER`/`ADMIN`.
- [ ] **Stale token after removal**: a removed member keeps acting until their ~1h JWT expires
      (documented v1 behavior) — confirm no LONGER-lived acceptance.
- [ ] **Removed-member RESURRECTION race** (Increment-2a review): a `changeRoles` racing a `remove`
      on the same member — does the change-roles write back a pre-delete snapshot (`softDelete=null`)
      and un-delete the member? (Mitigated: the handler re-loads the target INSIDE the per-org lock,
      `notDeleted`-filtered → 404. Attack the mitigation: any other write path that bypasses the lock
      or `findByOrgAndUser`.)
- [ ] **Admin-takeover via OWNER grant** (Increment-2a review): a b2b ADMIN promotes itself/a
      confederate to OWNER, then demotes/removes the real owners. (Mitigated: owner-only ownership —
      granting OWNER or demoting/removing a current owner requires the CALLER be an owner → 403.
      Attack: bypass the caller-owner check, or reach ownership via a non-`changeRoles` path.)
- [ ] **Demoted-owner self-repromote** (Increment-2a review): a just-demoted owner (row now `{admin}`,
      JWT still carries `owner` for ~1h) calls `changeRoles` on SELF back to `{owner}` — `callerIsOwner`
      from the STALE token passes the owner-only gate. So demotion alone does not strip ownership until
      token expiry; only REMOVAL is immediately effective (accepted gap #4; docs say "remove, don't
      demote, to revoke now"). Attack: chain demote→re-promote to retain ownership across refreshes.

### Increment 2b (b2b Members page — client-side gating) — from the 2026-07-24 review

- [ ] **Client last-owner guard bypass**: a tampered b2b client (guard removed, or a direct
      `Apis.members.remove` / `changeRoles` call) attempts to orphan the org — confirm the server 400
      (`wouldOrphanOrg` under the per-org lock) holds under (a) a genuine two-tab two-owners race and
      (b) the b2b2c-co-owner case where the b2b-scoped list UNDER-counts owners (client would allow;
      server must still reject or correctly permit per the full cross-realm count).
- [ ] **Rapid double-submit** (two tabs / injected latency) of `remove` / `changeRoles` for the same
      member — confirm the per-org lock + reload-inside-lock make a genuine duplicate idempotent
      server-side (the double-fire guard is only client-side; the `FadingModal.doClose` idempotency fix
      is client-side too).
- [ ] **OkCancelModal OK-then-Cancel** during the 500ms fade fires `onResult` twice (Ok then Cancel) —
      pre-existing kraft behavior, unrelated to 2b's mutations (the confirm-remove flow gates on `ifOk`,
      so harmless there). Confirm no confirm-flow anywhere treats a trailing Cancel as a meaningful signal.

### Increment "Add member" (b2b add-by-email + reactivation) — from the 2026-07-24 review

- [ ] **Cross-org add**: a hostile b2b admin of org A calls `POST /orgs/{B}/members` (direct API /
      tampered client) — must 404 via the `OrgAwareParam` guard (caller-binding on `{org}`). e2e covers
      `single@`→globex; also probe a forged `{org}` not in `accessibleOrgs` and the super-user edge.
- [ ] **b2b-user existence enumeration oracle**: add-by-email returns 404 (unknown/non-b2b) vs 409/200
      (real b2b user), letting a trusted org admin probe which emails are registered b2b users
      REALM-WIDE (not just their org). Inherent to add-by-email; decide whether a generic "cannot add"
      response is warranted (harms UX) or accept.
- [ ] **Reactivation hijack**: attempt to reactivate/hijack a soft-deleted row of a DIFFERENT org, or
      reassign `org`/`userId` via the add path. (Mitigated: `findByOrgAndUserIncludingDeleted` scoped by
      org+userId; the reactivate `copy()` touches only roles/branchIds/softDelete; `(org,userId)`
      immutable. Attack the mitigation: any add/save path that bypasses the org+userId scoping.)
- [ ] **Ownership laundering via remove→re-add**: as an admin, try to gain owner by removing an owner
      then re-adding them / adding self as owner. (Mitigated: removing an owner requires owner, and
      granting OWNER on add requires owner → a soft-deleted-owner slot can only exist if an owner made
      it. Attack: any path to a soft-deleted owner slot creatable by a non-owner.)
- [ ] **Add-role injection**: add a member with arbitrary/unknown role strings (no server allowlist) —
      confirm no privileged role (owner is gated; `isSuperUser` is not derivable from OrgMember roles)
      can be smuggled that another surface honors. (Shared with `changeRoles`; role-catalog validation
      deferred, backlog §4.)
- [ ] **Unsolicited membership**: add any existing b2b user to your org with no invite/consent step —
      confirm it grants the admin nothing over the target and cannot exfiltrate other orgs' data
      (invite/accept consent flow is deferred to the invite leaf).
- [ ] **Add double-submit / TOCTOU**: two concurrent adds of the same `(org,userId)` — confirm the
      per-org lock + unique index prevent a double-insert / inconsistent reactivate (409 or single row).

## Added from ULTRA-00141 (2026-11-30)

- **A removed or demoted owner or admin with a still-valid token** (gap #4): try list, add (also adding a second
  account as owner, and re-adding itself), change roles and remove on `B2bMembersApi`. Expected since ULTRA-00141:
  403 on every route, decided on the stored membership. Then try the same on every OTHER org-scoped API: they still
  decide on the token until ULTRA-00136 (permission version) lands.

## Notes
- Current CRUD is platform-super-user only; per-tenant authorization does not exist yet, so the
  cross-org isolation items are pre-registered for after O2/O3 add memberships + org-scoped rules.
- The OrgMember membership items are pre-registered for after Increment 2 (member-management API)
  lands; collected here, NOT executed during feature work.

## Added 2026-12-10 (ULTRA-00044, configurable operator access)

The "super-user of another realm" line above is closed by ULTRA-00044 (operator = super-user AND the configured user
type; unconfigured apps serve no `OrgsApi` and nobody crosses orgs). Attack the new rule:
- an API-key caller whose resolver hands out the operator user type;
- a mistyped or doubled `operatorAccess` (fails closed, silently);
- operator writes on tenant data: unaudited by design (decision D3 B); check what an operator can change;
- a non-operator super-user inside its OWN selected org passes every role rule (`hasRole` passes for super-users);
- other `isSuperUser()`-only floors (insights, logging, depot, background jobs, introspection) and stack traces in
  error answers stay realm-agnostic: read another org's data through them.

## History

- 2026-10-21: numbered ULTRA-00039 (was `docs/tasks/20260718-redteam-saas-orgs.md`).
- 2026-11-30: stale-token scenario added from ULTRA-00141.
