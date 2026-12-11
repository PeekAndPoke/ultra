# ULTRA-00044: Cross-realm authorization boundary + security tests

> **Status (2026-12-10): DONE.** D3 implemented (operator access, see Implementation); strict gate pending.
>
> Earlier: **(2026-07-22): PAUSED.** IN PROGRESS (2026-07-22) — the near-term primitive is BUILT: `AuthRule.forUserType(type)`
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

- [x] Token from realm A → a realm-B-only endpoint ⇒ **401/403** (6 pairs). Done 2026-12-10: `CrossRealmMatrixTest`. Until the primitive lands,
      these fail — that's the point; they lock the boundary once built.
- [ ] **Role-name collision:** a `b2b` user with role `"admin"` → a `b2b2c` endpoint gated on
      `"admin"` ⇒ rejected (realm boundary must dominate a matching role string).
- [ ] **Cross-realm refresh:** `refreshToken` with a realm-A token against realm B ⇒ rejected
      (`expectedUserType` guard) — regression-lock the one guard that exists.
- [ ] **Cross-realm org-selection:** an `OrgSelectionToken` minted in realm A used at realm B's
      `select-org` ⇒ rejected (`findByToken` is realm-scoped — assert it).
- [ ] **Same email, different realms:** the same email seeded in all three stores; a token from one
      realm must act only as that realm's identity, never grant the others' access.
- [x] **Operator scope:** operator token → tenant mutation endpoint ⇒ behaviour matches the decision
      above (blocked, or allowed-and-audited). Settled 2026-12-10 by D3 "B": allowed for an operator, NOT audited
      (see "Known consequences"); `OrgIsolationOperatorE2eSpec` covers the caller-binding.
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

### Maintainer decisions (2026-12-10)

- Choice 1: "A: fail closed (Rec.)" (unconfigured: no OrgsApi, nobody crosses orgs, a super-user is bound to its
  selected org, 404 elsewhere).
- Choice 2: "A: pass the User (Rec.)" (`RouteParamsGuard.guard(params, caller: User)`, breaking, CHANGELOG).
- Choice 3: "A: super-user + type (Rec.)".

### What breaks (CHANGELOG Breaking lines)

- funktor saas: the organisations API (`OrgsApi`) is served only when `operatorAccess(userType)` is configured, and
  then only to super-users of that user type. Fix: add `operatorAccess(userType = ...)` to the saas config.
- funktor saas: a super-user no longer passes `OrgAwareParam` routes of other orgs unless it is a super-user of the
  configured operator user type; others are bound to their selected org (404 elsewhere).
- funktor rest: `RouteParamsGuard.guard` receives the caller (`User`) instead of `UserPermissions`
  (`caller.permissions` has what it had).
- funktor saas: `OrgsApi` and `OrgsApiFeature` take a `SaasOperatorAccess`; a hand-registered `OrgsApiFeature` needs
  `operatorAccess(userType)` or fails kontainer validation.
- funktor saas: a super-user with NO selected org now gets 404 on every `OrgAwareParam` route (unless it is an
  operator).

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

## Implementation (2026-12-10, routes track)

- funktor rest: `RouteParamsGuard.guard(params: Any, caller: User)`; the dispatch (`deniedByGuards`, routing.kt) passes
  `ctx.user`.
- funktor saas: `SaasOperatorAccess(userType)` (isolation/SaasOperatorAccess.kt), `isOperator(caller)` = super-user AND
  `caller.record.type == userType`. `FunktorSaasBuilder.operatorAccess(userType)` registers it and `OrgsApiFeature`;
  the saas module no longer registers `OrgsApiFeature` by itself. `OrgsApi(access)` floor: `isSuperUser()` plus
  `forUserType(access.userType)`.
- `OrgIsolationGuard(operatorAccess: SaasOperatorAccess?)`: caller-binding is `permissions.org == requested` unless the
  caller is an operator; `hasOrganisation` (which lets every super-user through) is no longer used. Org-consistency
  is unchanged and applies to operators too.
- Blueprints: funktor-demo `operatorAccess(OperatorUserModel.USER_TYPE)`; funktor/all test blueprint
  `operatorAccess(TestUser.USER_TYPE)` (its `OrgsApiSpec` and `StoredParamMigrationE2eSpec` super-users are that type).
- Demo: `B2b2cMeApi` (`GET /api/b2b2c/me`, floor `forUserType(B2b2cUser)`) with `B2b2cMeApiClient` in common.
- Deviation from the plan: the admin super-user at another org's `B2bMembersApi` gets 401, not 404, because that
  floor (`forUserType(B2bUser)`) refuses first. The 404 of a non-operator super-user is proven on a route with an
  `authenticated()` floor in funktor/all, on both backends.

### Tests

- saas `OrgIsolationSpec`: operator passes any org (none or another selected); bound to the selected org: super-user
  of another type, super-user with no type, operator type without super-user, unconfigured super-user of the operator
  type, unconfigured super-user with no selected org; a non-operator super-user still passes inside its selected org;
  an operator is still subject to org-consistency.
- funktor/all `OrgIsolationE2eSpec` (unconfigured app, karango + monko): a super-user crosses no org (404), works in its
  selected org (200); `/api/orgs` is not served (404). New `OrgIsolationOperatorE2eSpec` (configured app, karango +
  monko): operator crosses orgs (200, another or no org selected); super-user of another type and operator type
  without super-user get 404; `/api/orgs`: operator 200, super-user of another type 401, operator type without
  super-user 401.
- funktor-demo `CrossRealmMatrixTest`: real sign-ins in realms operators, b2b, b2b2c and admin-user; each realm-only
  endpoint answers its realm (200) and refuses the six other-realm pairs (401, counted); the admin super-user gets 401
  at the operator console and at `/api/orgs`, the operator 200 at `/api/orgs`.
- Mutants (all RED, restore cmp-identical): AA1 type check dropped from `isOperator` (saas unit; AA1e e2e both
  backends); AA2 super-user check dropped (saas unit); AA3 binding back to `hasOrganisation` (saas unit; AA3e e2e, 4
  failures); AA4e `OrgsApiFeature` plus an operator access registered by the module without config (3 failures);
  AA5e / AA5d `forUserType` dropped from the `OrgsApi` floor (funktor/all and demo); AA6d `B2b2cMeApi` floor weakened
  to `authenticated()` (demo matrix).
- Suites (one run under the heavy lock, XML counts): rest 157/0/0 (19 files), saas 85/0/0 (9), funktor/all 822/0/0
  (79; +6), demo 68/0/0 (15; +1), codegen 105/0/0 (9); demo common compiles for JS.
- Database: no storage change, so no MatrixTest2d; the e2e still runs both backends because the guard reads entities
  of both.

### CHANGELOG lines

The Breaking lines under "What breaks" above, plus under Added:

- funktor saas: `operatorAccess(userType)` in the saas config names the user type that operates the SaaS (the
  organisations API, cross-org access).

### Known consequences of D3 "B: configurable" (pooled for the maintainer by the coordinator)

- An operator passes caller-binding on every `OrgAwareParam` route of any org, mutations included, and nothing
  audits it.
- Role rules (`forRole`, `forAnyRole`) pass for a super-user, so an operator also passes an org route's role rules.

### Docs made false (for the DOCS follow-up; docs-site not edited here)

- `rest.astro:189` and `funktor.md:213`: the `OrgsApi` example with the floor `isSuperUser()` only.
- `rest.astro:299`, `rest.astro:315-316` and `funktor.md:294`: `guard(params, permissions)`, now `guard(params, caller)`.
- `saas.astro:19-26` and `funktor.md:883-887`: the wiring paragraph says `useKarango()` registers the `orgs` API;
  now only `operatorAccess(userType)` does.
- `saas.astro:70` and `funktor.md:923`: "authorize with the auth rule DSL so super-users pass"; a super-user that is
  not an operator no longer passes another org's `OrgAwareParam` routes.
- `operatorAccess(userType)` is not documented anywhere yet.

### Gate

| Round | Rung | Date | Verdict | Fixes (MINOR / NIT) | Commit |
|---|---|---|---|---|---|
| 1 | 2 (strict) | 2026-12-10 | CLEAN, all three charters | KDocs (binding text, `[caller]`, `dispatchPhase2` KDoc placement); two CHANGELOG lines; demo matrix: admin super-user at every realm endpoint, real 401 outcomes counted; `operatorAccess` with a second type fails (`SaasOperatorAccessSpec`, mutant AB1 RED); docs list; known consequences | 55c78efe5 |
| 2 | 3 (strict) | 2026-12-10 | CLEAN, all three charters; gate done | CHANGELOG count wording; `operatorAccess` KDoc narrowed to one saas config block; two more false-docs entries; ULTRA-00099 note; mutants AB2 (blank type) and AB3 (`isSuperUser()` dropped from the `OrgsApi` floor); `withClue` in the unit matrix; matrix boxes ticked | this batch |

Suites after round 1: rest 157/0/0 (19 files), saas 88/0/0 (10), funktor/all 822/0/0 (79), demo 68/0/0 (15).
After round 2's batch: mutants AB2 and AB3 RED (cmp-identical restore); saas 88/0/0 (10), funktor/all 822/0/0 (79).
ULTRA-00044 gate done; status stays IN REVIEW until the coordinator merges.

## History

- 2026-12-10: merged into master (`ca80bc96a`); master suites saas 88, rest 157, funktor/all 822, demo 68, all
  green. CHANGELOG lines added (the no-selected-org line folded into the second Breaking line). DOCS follow-up:
  ULTRA-00395. DONE.

- 2026-10-21: numbered ULTRA-00044 (was `docs/tasks/20260719-cross-realm-authz-and-tests.md`).
- 2026-12-10, maintainer (SaaS D3): "B: configurable (Rec.)": `OrgsApi` gets a configurable floor (or is not mounted
  automatically), and the org guard lets cross-org access through only for a configured operator user type;
  per-realm signing keys (option C) later. Today a super-user of any realm passes `OrgsApi` (floor `isSuperUser()`)
  and every org route that does not pin the user type.
- 2026-12-10: plan written (config `operatorAccess(userType)`, unconfigured fails closed, guard receives the caller,
  operator = super-user of the configured type, 6-pair matrix with a small b2b2c demo endpoint); sent to the coordinator.
- 2026-12-10, maintainer: 1 "A: fail closed (Rec.)"; 2 "A: pass the User (Rec.)"; 3 "A: super-user + type (Rec.)".
- 2026-12-10: implemented (routes track); mutants AA1 to AA6d RED; sent to the coordinator for the strict gate.
- 2026-12-10: gate round 1 CLEAN; MINOR batch done (own commit); round 2 (rung 3) next.
- 2026-12-10: gate round 2 (rung 3) CLEAN, gate done; last MINOR batch committed.
- 2026-12-10: DONE.
