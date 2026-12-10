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

## History

- 2026-10-21: numbered ULTRA-00044 (was `docs/tasks/20260719-cross-realm-authz-and-tests.md`).
- 2026-12-10, maintainer (SaaS D3): "B: configurable (Rec.)": `OrgsApi` gets a configurable floor (or is not mounted
  automatically), and the org guard lets cross-org access through only for a configured operator user type;
  per-realm signing keys (option C) later. Today a super-user of any realm passes `OrgsApi` (floor `isSuperUser()`)
  and every org route that does not pin the user type.
