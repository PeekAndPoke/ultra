# ULTRA-00229: `forCall` estimates `Partial` by default

> **Status (2026-12-09): DONE.** IN REVIEW: implemented on wt/routes, waiting for the review gate
>
> **Part of:** ULTRA-00250 (Route auth and error disclosure epic)

**Plan:** none — follow-up of the apiacl review (ULTRA-00181 (kotlin apiacl naming alignment),
"Parked for the maintainer")
**Security-critical:** no — the access matrix is advisory; the server still enforces every rule

## Why

`forCall`'s `checkFn` sees the request's params and body, so it is argument-dependent by construction, yet its
estimate defaults to `Granted` (`funktor/rest/src/jvmMain/kotlin/auth/AuthRule.kt:51`, `AuthRuleBuilder.kt:84`). An
ownership check written with it therefore reads as full access: `canFullyAccess` is true for every user, and
`canPartiallyAccess` never fires.

## Spec

- [x] Default `estimateFn = { ApiAccessLevel.Partial }` in both `forCall`s. A user-only `forCall` ("is admin") now (done 2026-12-09)
      reads `Partial`; its author passes `estimateFn` to say `Granted`.
- [x] Audit every `forCall` in the repo (funktor modules, saas, demo): pass an explicit `estimateFn` where the rule (done: no `forCall` in any main code, see Implementation)
      depends on the caller only. Let the compiler/grep list be a lower bound — check `forAll`/`forAny` sub-builders too.
- [x] Rewrite the now-wrong sentences: `ApiAcl.kt` KDoc, `ultra/codegen/.../ts/runtime/acl.ts`, the docs page (KDoc in `ApiAcl.kt` and `acl.ts` done; the docs page and LLM mirror part SUPERSEDED: the docs follow-up is written against settled code, see Docs statements)
      (`docs-site/src/pages/ultra/funktor/auth.astro`) and LLM mirror (`docs-site/src/data/llms/funktor.md`) — "the
      built-in rules never produce `Partial`" stops being true.
- [x] Tests: `ApiRouteEstimateAccessSpec` pins the default; the access-matrix e2e shows an ownership route as (done: `ForCallEstimateSpec` pins the default, `AuthApiSpec` is the access-matrix e2e)
      `Partial`. Mutation: the default back to `Granted` must go red.

## Implementation (2026-12-09, wt/routes)

- `funktor/rest/src/jvmMain/kotlin/auth/AuthRule.kt` and `AuthRuleBuilder.kt`: both `forCall`s default
  `estimateFn = { ApiAccessLevel.Partial }`; their KDoc says so and tells a caller-only rule to pass its own.
  The sub-builders of `forAll {}` / `forAny {}` inherit the builder's `forCall` (mutant 2 below proves it).
- Audit: `grep -rn forCall` over every `.kt`, `.ts`, `.md` and `.astro` outside `build/`. No `forCall` in main code
  of any module: only the two definitions and tests in funktor/rest (`ApiRouteEstimateAccessSpec`, all with an
  explicit `estimateFn`; `AuthPhaseSpec`, which checks phases, not estimates). Nothing in funktor/saas, funktor/auth
  or funktor-demo. So no call site needed an explicit `estimateFn`, and no live route's matrix entry changes.
- `funktor/rest/src/commonMain/kotlin/acl/ApiAcl.kt`: the `canFullyAccess` and `canPartiallyAccess` KDoc rewritten
  (`forCall` now yields `Partial` by default; `Granted` from it only with an explicit `estimateFn`).
- `ultra/codegen/src/main/resources/ts/runtime/acl.ts` (KDoc only, coordinator's go of 2026-12-09):
  `canFullyAccess` and `canPartiallyAccess` no longer say `forCall` estimates `Granted` or that `Partial` "reads
  false for every funktor route today".
- NOT done: the `docs-site` page and LLM mirror (listed below for the docs follow-up).

### Test evidence

- `ForCallEstimateSpec` (4, new, `funktor/rest/src/jvmTest/kotlin/auth/`): `AuthRule.forCall` estimates `Partial`
  for a user and a superuser; an explicit `estimateFn` still decides (`Granted`, `Denied`); an ownership route
  built with `ApiRoutes` + `authorize { forCall(...) }` behind an `authenticated()` floor reads `Partial` for a
  user and `Denied` for anonymous; `forCall` inside `forAny {}` (next to a role the user lacks) and `forAll {}`
  reads `Partial`. `estimateAccess` on the mounted route is exactly what `ApiAccessDescriptor.describeForUser`
  calls per route.
- RED before: mutants 1 and 2 put the old default back.
- Mutation check (cp backup, mutate, run, restore, cmp):
  - `AuthRule.forCall` default back to `Granted` → red ("estimates Partial by default"; rest 138 tests, 1 failure)
  - `AuthRuleBuilder.forCall` default back to `Granted` → red (the ownership route and the forAny/forAll tests;
    2 failures)
- Green after restore: `:funktor:rest:jvmTest` 138 tests, 0 failures, 0 errors.
- End to end over HTTP (coordinator's go of 2026-12-09 for funktor/all test sources): the funktor/all test app
  registers `AccessMatrixProbeFeature` (`funktor/all/src/jvmTest/kotlin/AccessMatrixProbeApi.kt`): an ownership
  route `authorize { forCall("owns the thing") { ... } }` and a caller-only `forCall` with an explicit
  `estimateFn`, both behind an `authenticated()` floor. `AuthApiSpec` asks `GET /auth/my-api-access`:
  - regular user: the ownership route is `Partial`, the caller-only one is `Denied` (filtered out);
  - super user: every entry `Granted` except the ownership route, which is `Partial` (the old "all Granted"
    assertion now excludes exactly that route);
  - super user: the caller-only `forCall` with `estimateFn` is `Granted`.
- Mutation on the e2e (cp backup, mutate, run, restore, cmp), `--tests io.peekandpoke.funktor.AuthApiSpec`, the
  XML holding only `AuthApiSpec`:
  - `AuthRuleBuilder.forCall` default back to `Granted` → red (25 tests, 2 failures: the super user and the
    regular user ownership tests)
  - `AuthRule.forCall` default back to `Granted` → green, as expected: the `authorize {}` DSL passes the builder's
    own default, so this mutant is not visible over HTTP; `ForCallEstimateSpec` kills it (mutant 1 above).
- `:ultra:codegen:test` 331 tests, 0 failures, 0 errors.
- `:funktor:all:jvmTest`, full module: 304 tests, 35 failures, all in 17 Monko specs ("Before Spec Error",
  `MongoTimeoutException` / "Connection refused" on localhost:27017, `ensureRepositories failed`): the local
  MongoDB went down during the run and is still down (no docker access to restart it). Every spec with a failure
  names Mongo in its XML; no failure elsewhere. `AuthApiSpec` 25 / 0 / 0. Needs a rerun with Mongo up.

### Proposed CHANGELOG

- Breaking: funktor-rest: `forCall` estimates `Partial` unless given an `estimateFn`. A route guarded by it now
  reads `canFullyAccess == false` and `canPartiallyAccess == true` in the access matrix (`canAccess` is
  unchanged); a caller-only `forCall` ("is admin") passes `estimateFn` to say `Granted`. (ULTRA-00229)

### Docs statements now false

- `docs-site/src/data/llms/funktor.md:466-468`: "`forCall` estimates `Granted` unless given an `estimateFn`, so an
  ownership check written with it reads as full access".
- `docs-site/src/data/llms/funktor.md:470-472`: "`Partial` comes only from a rule that estimates it ... Do not gate
  on `canPartiallyAccess` expecting the branch to run."
- `docs-site/src/pages/ultra/funktor/auth.astro:477-479` ("`forCall` given an `estimateFn` ... the built-in rules
  never do, so do not gate on `canPartiallyAccess`") and `:482-485` ("A `forCall` rule estimates `Granted` unless it
  is given an `estimateFn`").
- `CHANGELOG.md:1780` describes the old default; history, leave it.

### QUESTIONs

- None. The default applies to superusers too (a superuser reads `Partial` on a default `forCall` route), which
  follows the ticket's words; a route that should read `Granted` for them says so in its `estimateFn`.

### Review ledger

| Round | Sev | path:line | Claim | Disposition | Reason |
|---|---|---|---|---|---|
| 1 | none | | Clean round: 0 CRITICAL, 0 MAJOR from all three reviewers | | |
| 1 | MINOR | this ticket | The maintainer decision of 2026-10-19 was lost from the status line; Spec items not ticked | FIXED | "Maintainer decisions" section restored; items 1, 2, 4 ticked, item 3 docs part SUPERSEDED |

### Follow-up (recorded, no code)

- The per-role matrix estimates the Anonymous column with a logged-in stand-in user (`funktor/rest/src/jvmMain/kotlin/ApiRoute.kt:73-79`,
  `funktor/inspect/src/jvmMain/kotlin/introspection/services/ApiAccessDescriptor.kt:117`), so `authenticated()`-floored
  routes read `Granted` for Anonymous. Found in this ticket's gate; needs its own ticket.

## Maintainer decisions

- 2026-10-19 (relayed by Mission-Control): "yes, Partial". `forCall` estimates `Partial` by default.

## History

- 2026-10-21: numbered ULTRA-00229 (was `docs/tasks/20261019-forcall-estimate-partial.md`).
- 2026-12-09: implemented on wt/routes (`forCall` defaults to `Partial`, KDoc, `ForCallEstimateSpec`); IN REVIEW.
- 2026-12-09: gate round 1 clean; MINOR batch (maintainer decision restored, checklist ticked, follow-up recorded).
- 2026-12-09: full runs with MongoDB up (items 1 to 3): funktor-all 701 / 0 / 0, funktor-demo server 57 / 0 / 0 (fixtures through `AppSpec` on the real path), core 800 / 0 / 0, rest 138 / 0 / 0, testing 4 / 0 / 0, codegen 331 / 0 / 0.
- 2026-12-09: DONE.
- 2026-12-09: merged to master (6f293441d), CHANGELOG entry written, archived. DOCS follow-up: proposed to the maintainer (a new ticket only after asking).
