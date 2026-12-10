# ULTRA-00044: Cross-realm authorization boundary + security tests

> **Status (2026-07-22): PAUSED.** IN PROGRESS (2026-07-22) — the near-term primitive is BUILT: `AuthRule.forUserType(type)`
> (+ `AuthRuleBuilder.forUserType`) landed in funktor/rest and guards `OperatorApi`
> (`forAll(isSuperUser(), forUserType(OperatorUserModel.USER_TYPE))`). First boundary tests are live in
> `OperatorApiTest`: admin-realm super-user ⇒ 401, b2b user ⇒ 401 at the operator console. Confirmed
> exploit that forced this: the seeded admin fixture (`isSuperUser=true`, shared signing key) could
> read the operators-only dashboard. Remaining: apply the rule to the other realm-specific surfaces,
> the full pair matrix below, and the per-realm-key decision. (2026-07-19: design gap flagged.)
>
> **Part of:** ULTRA-00249 (SaaS organisations epic)

**Test bed:** the three-realm `funktor-demo` (operators / b2b / b2b2c) — write these as `AppUnderTest`
e2e tests that authenticate as one realm and assert rejection at another realm's endpoints.

## The gap (current behaviour)

- All realms share ONE JWT signing key (`funktor.auth.jwt.signingKey`), so any valid JWT passes the
  shared `authenticate(AUTH_JWT, AUTH_ANON)` gate on ANY endpoint. `jwtCaller` does not check the
  issuing realm.
- Authorization is permission-based (`AuthRule`s on roles/permissions/isSuperUser/org) — realm-agnostic.
  Realm B rejects a realm A user only if the permission check excludes them, NOT because of realm.
- Only existing cross-realm guard: `refreshToken`'s `expectedUserType` check.
- Discriminator available but unenforced: the JWT `type` claim (`*Model.USER_TYPE`).

## Recommended primitive (build before/with the tests)

1. Near-term: a `forUserType(type)` / `forRealm(realmId)` `AuthRule` checking the token `type` claim,
   applied per `ApiFeature` (e.g. an `OperatorApiFeature` requires `type == OperatorUserModel.USER_TYPE`).
2. Stronger: per-realm signing keys + per-host `jwtCaller` (host `ops.*` only accepts operator tokens)
   → wrong-realm tokens fail signature verification outright.

## Decision to make

Are operators omnipotent (super-user satisfies every gate on every app), or should even operators be
blocked from tenant-user endpoints except via an explicit, audited **impersonation** path? Recommend
the latter for anything that mutates tenant data.

## Security-test matrix (write against funktor-demo)

Realms: `operators`, `b2b`, `b2b2c`. For every ordered pair (issuer ≠ target):

- [ ] Token from realm A → a realm-B-only endpoint ⇒ **401/403** (6 pairs). Until the primitive lands,
      these fail — that's the point; they lock the boundary once built.
- [ ] **Role-name collision:** a `b2b` user with role `"admin"` → a `b2b2c` endpoint gated on
      `"admin"` ⇒ rejected (realm boundary must dominate a matching role string).
- [ ] **Cross-realm refresh:** `refreshToken` with a realm-A token against realm B ⇒ rejected
      (`expectedUserType` guard) — regression-lock the one guard that exists.
- [ ] **Cross-realm org-selection:** an `OrgSelectionToken` minted in realm A used at realm B's
      `select-org` ⇒ rejected (`findByToken` is realm-scoped — assert it).
- [ ] **Same email, different realms:** the same email seeded in all three stores; a token from one
      realm must act only as that realm's identity, never grant the others' access.
- [ ] **Operator scope:** operator token → tenant mutation endpoint ⇒ behaviour matches the decision
      above (blocked, or allowed-and-audited).
- [ ] Baseline crypto: forged/tampered signature ⇒ 401; expired JWT ⇒ 401 (already covered by
      `AuthApiSpec` for one realm — extend across realms).

## Cross-references

- ULTRA-00039 (redteam saas orgs) (org IDOR / isSuperUser escalation) — overlaps; this is the
  realm-level superset.
- ULTRA-00035 (auth orgs foundation) (realm ≠ tenant; `type` claim; refresh guard).
- ULTRA-00045 (demo restructure three apps) (the three realms this suite runs against).

## Plan (2026-12-10, routes track; maintainer decision D3 "B: configurable")

### Today (master 1ef36ed52)

- `OrgsApi` floor is `isSuperUser()` (`funktor/saas/src/jvmMain/kotlin/api/OrgsApi.kt:16`); `OrgsApiFeature` is always
  registered (`funktor/saas/src/jvmMain/kotlin/index_jvm.kt`). A super-user token of ANY realm (all share one signing
  key) passes it: the demo's admin realm (`AdminUsersRepo.kt:63`) mints such tokens.
- `OrgIsolationGuard` binds the request org with `permissions.hasOrganisation(org)` (`OrgIsolationGuard.kt:69`),
  which is `isSuperUser || org == selected` (`UserPermissions.kt:53-54`): a super-user of any realm passes every
  `OrgAwareParam` route of any org, unless the route pins the user type (the demo's `B2bMembersApi` does).
- The guard sees only `UserPermissions` (`RouteParamsGuard.guard(params, permissions)`); the user type lives on
  `User.record.type` (the JWT `type` claim), so the guard cannot tell an operator from another realm's super-user.

### Config shape

```kotlin
funktor(
    saas = {
        useKarango()
        // Cross-org access and the OrgsApi only for super-users of this user type
        operatorAccess(userType = OperatorUserModel.USER_TYPE)
    },
)
```

`operatorAccess(userType)` registers a `SaasOperatorAccess(userType)` singleton and the `OrgsApiFeature`.

- With it: `OrgsApi`'s floor is `forAll(isSuperUser(), forUserType(userType))`; the guard lets a caller through to an
  org other than its selected one only when it is a super-user AND its user type is `userType`.
- Without it: `OrgsApi` is not registered (not served), and no caller crosses orgs: a super-user is bound to its
  selected org like any user (no selected org: every `OrgAwareParam` route answers 404).

### Choices beyond the maintainer's words (each with a recommendation)

1. **Unconfigured default (expensive: apps that rely on today's behaviour break).** A: not mounted, no cross-org
   (fail closed). B: keep today's `isSuperUser()` floor and bypass until configured (fail open). Recommendation: A,
   the maintainer's "(or is not mounted automatically)" applied to both.
2. **The guard needs the caller's user type (public API of funktor/rest).** A: `RouteParamsGuard.guard(params,
   caller: User)` replaces `guard(params, permissions)` (breaking for custom guards; `User` carries `permissions`).
   B: a second method with a default that delegates (source compatible, two ways to implement). Recommendation: A:
   the interface is weeks old, its one framework implementation is `OrgIsolationGuard`; two methods invite a guard
   that implements the wrong one.
3. **What makes an operator.** A: super-user AND the configured user type. B: the user type alone. Recommendation: A
   (an operator-realm support user without super-user rights stays bound to its org).

### What breaks (CHANGELOG Breaking lines)

- funktor saas: the organisations API (`OrgsApi`) is served only when `operatorAccess(userType)` is configured, and
  then only to super-users of that user type. Fix: add `operatorAccess(userType = ...)` to the saas config.
- funktor saas: a super-user no longer passes `OrgAwareParam` routes of other orgs unless it is a super-user of the
  configured operator user type; others are bound to their selected org (404 elsewhere).
- funktor rest: `RouteParamsGuard.guard` receives the caller (`User`) instead of `UserPermissions`
  (`caller.permissions` has what it had).

### Tests

- Unit (saas, `OrgIsolationSpec`): operator super-user passes another org; a super-user of another type, an operator
  without super-user, and a super-user with no config are bound to their selected org; no config and no selected
  org: 404.
- E2e (funktor/all, Karango; no storage change): `OrgsApi` not served without the config (404 for a super-user);
  with it, a super-user of the operator type gets 200 and one of another type 401.
- E2e cross-realm matrix (funktor-demo, three realms `operators`, `b2b`, `b2b2c`): for each ordered pair (6), a token
  of realm A at a realm-B-only endpoint is refused. Realm-only endpoints: operators `OperatorApi`, b2b
  `B2bMembersApi`, b2b2c: none exists today, a small `B2b2cMeApi` (floor `forUserType(B2b2cUser)`) is added to the
  demo for the matrix. Plus: the admin realm's super-user at `OrgsApi` (401) and at another org's `B2bMembersApi`
  route (404).
- Mutants: the user-type check dropped from the guard; `isSuperUser` dropped from the operator test; `OrgsApi`
  registered without the config; the floor's `forUserType` dropped.
- The demo and the funktor/all test blueprint configure `operatorAccess`.

Not in this ticket: per-realm signing keys (option C, later); the other matrix items above (role-name collision,
cross-realm refresh and org-selection, same email) stay as listed for a later pass.

## History

- 2026-10-21: numbered ULTRA-00044 (was `docs/tasks/20260719-cross-realm-authz-and-tests.md`).
- 2026-12-10, maintainer (SaaS D3): "B: configurable (Rec.)": `OrgsApi` gets a configurable floor (or is not mounted
  automatically), and the org guard lets cross-org access through only for a configured operator user type;
  per-realm signing keys (option C) later. Today a super-user of any realm passes `OrgsApi` (floor `isSuperUser()`)
  and every org route that does not pin the user type.
- 2026-12-10: plan written (config `operatorAccess(userType)`, unconfigured fails closed, guard receives the caller,
  operator = super-user of the configured type, 6-pair matrix with a small b2b2c demo endpoint); sent to the coordinator.
