# ULTRA-00094: Route-check extension-point follow-ups (param-names, entity linter, branch isolation)

> **Status (2026-07-22): NOT STARTED.** (created 2026-07-22) — spun out of ULTRA-00090 (two phase auth consistent params)
>
> **Part of:** ULTRA-00250 (Route auth and error disclosure epic)

**Type:** framework / hardening
**Depends on:** the `RouteBootCheck` / `RouteParamsGuard` extension points landed in part 3.

Part 3 introduced two pluggable extension points and moved the boot-resident route checks onto them:

- `RouteBootCheck` (funktor/rest) — run at app-start by `ValidateRoutesOnAppStarting`.
- `RouteParamsGuard` (funktor/rest) — run in phase 2 per request by the dispatch.

These three items were deliberately deferred so part 3 stayed reviewable.

## 0. Incoming-converter convertibility boot check → folded into the module-builder redesign

Surfaced by part 4 (ULTRA-00089 (stored param migration)): a `Stored<T>` route param whose entity `T`
has no registered repository (e.g. saas loaded without `useKarango()`/`useMonko()`) cannot convert and
500s at request time instead of failing boot. `ConverterCompatBootCheck` only validates the OUTGOING
converter (which passes by shape). Rather than ship a standalone incoming-convertibility boot check,
the user's steer (2026-07-23) is to fix the configuration model: a self-validating composable module
builder where each builder asserts its own invariants at boot. See
ULTRA-00098 (funktor module config builder). Fold this check in there.

## 1. Migrate `validateUriPattern` onto `RouteBootCheck`

`TypedRoute.validateUriPattern` (funktor/core `TypedRoute.kt`) checks that every non-optional route
param appears in the URI pattern — but it runs in the `TypedRoute` **init (construction)**, not at
boot. Move it to a `UriParamsBootCheck : RouteBootCheck` so ALL route validation converges on the
one runner (the user's "push all the other checks into the same structure").
NOTE: this is a behavior shift (construction-time failure → boot-time failure) — verify nothing
relies on the earlier failure point, and keep the message actionable.

### Item 1: OPEN DECISION (2026-12-10, routes track; not implemented)

Checked before implementing: moving the check is a behaviour change for existing apps and removes the check for
callers outside the boot runner. Nobody has decided that yet.

What the code does today: `TypedRoute.Plain`, `WithParams` and `WithParamsAndBody` call `validateUriPattern()` in
`init` (`funktor/core/src/jvmMain/kotlin/broker/TypedRoute.kt:84-131`, check at `:170`). It throws
`IllegalStateException("Route '...': misses route parameters [...] for route object '...'")` the moment a route is
built.

Who builds a `TypedRoute` without an app boot, and would lose the check if it moved to a `RouteBootCheck`:

- `funktor/codegen` (`RestApiTsContributor`) reads `feature.getRouteGroups()` without starting the app. Its fixture
  `funktor/codegen/src/test/kotlin/rest_fixtures.kt:85-91` documents that it relies on this rule: "that rule is also
  why every QUERY parameter is optional in the emitted signature".
- `TypedRoute` is public in funktor/core; app code may build one directly (rendering links through
  `TypedRouteRenderer`). `RouteBootCheck.validate(route: ApiRoute<*>)` only sees `ApiRoute`s, so such routes would
  never be checked.
- Unit tests that construct `ApiRoutes` without booting.

Example of the change for an app (a non-optional `id` missing from the pattern):

```kotlin
data class ItemParams(val id: String)               // not optional
val item = route { get<ItemParams, ApiResponse<Item>>("/items").handle { ... } }
```

Today: the `ApiRoutes` constructor throws while the kontainer builds it (a wrapped `IllegalStateException`), and
codegen refuses too. Moved (option A): the app gets as far as `ValidateRoutesOnAppStarting`, which lists every bad
route in one message; codegen, which does not boot the app, would no longer refuse the route and would treat
`id` as a query parameter without a default, against the fixture's stated assumption (not run, read from the
code).

Options:

- A. Move: delete the `init` calls, add `UriParamsBootCheck : RouteBootCheck`. All route checks run in one place
  with one aggregated message. Cost: a behaviour change (failure point moves from construction to boot); codegen
  and direct `TypedRoute` users lose the check unless codegen calls the check itself; tests that relied on the
  constructor throwing must change.
- B. Both: keep the constructor check, and register a `UriParamsBootCheck` that runs the same rule. Since a bad
  route already throws at construction, the boot check never sees one: dead code that only lists the rule in the
  runner.
- C. Keep it at construction, close item 1 with this reasoning, and improve the message only (it prints the full
  `KClass` of the params object; name the missing parameters and say "add {id} to the pattern or give it a
  default").

Recommendation: C. The rule is an invariant of the `TypedRoute` value itself, like a `require` in a constructor; it
needs no app context, unlike the boot checks that do (auth chain, outgoing converter, org isolation). Construction
is the earliest possible failure and covers every consumer, codegen included. A and B buy a single place to list
checks at the price of a later failure (A) or dead code (B). C changes nothing for existing apps and nothing is
expensive to reverse.

## 2. Entity `OrgAware` linter

Marking a domain entity `OrgAware` (funktor/saas) is the developer's opt-in; the boot check only
forces the PARAM side once an org-owned entity is actually resolved. A dev who forgets to mark an
org-owned entity `OrgAware` gets no signal. Add a lint/boot rule that flags entity types that look
org-owned (e.g. have an `org`/`orgId` field, or a `Ref<Organisation>`) but do not implement
`OrgAware`. Likely a detekt rule and/or a startup scan over the vault repositories.

## 3. Branch-level (sub-org) isolation (user request, 2026-07-22)

Extend the saas isolation from organisations to **branches** (the sub-tenants embedded in an
`Organisation.branches`). The mechanics are near-identical to org isolation:

- `OrgBranchAware` on entities (the entity's owning branch) + `BranchScopedParam` on route params
  (the addressed branch), mirroring `OrgAware` / `OrgAwareParam`.
- A `BranchIsolationBootCheck : RouteBootCheck` (branch-owned entity ⟹ params must declare the
  branch) and a `BranchIsolationGuard : RouteParamsGuard` (caller-binding to the caller's accessible
  branch(es) via `UserPermissions.hasBranch` / `hasAnyBranch`, + branch-consistency via
  `hasSameIdAs` on the branch reference).
- Compose with org isolation: a branch belongs to an org, so a branch-scoped route is typically also
  org-scoped; decide whether `BranchScopedParam` implies `OrgAwareParam` or they stack.
- Same 404-hidden failure semantics, both DB backends in the e2e.

## 4. User-level isolation — same mechanism as org isolation (user idea, 2026-07-23)

Extend the `RouteParamsGuard`/`RouteBootCheck` mechanism from ORGS to per-USER-owned resources
(orders, payments, profile, …). Near-identical shape — this is the payoff of the pluggable design:
- `CallerOwned` on entities (the owning user id) + `CallerOwnedParam` on route params (or infer the
  owner directly from the resolved entity — no url param needed since the owner is the caller).
- A `CallerOwnershipGuard : RouteParamsGuard` binding `entity.ownerId == caller.userId` (super-user
  policy TBD), and a boot check forcing coverage where a `CallerOwned` entity is resolved.
- Compose with org isolation (an order belongs to a user AND an org).
- **Deferred: think it through after this workstream** (user's call). Likely its own task.

## 5. Cross-org operations over-protected (user, 2026-07-23)

The single-org `OrgAwareParam`/`OrgIsolationGuard` model has no vocabulary for a legitimate
CROSS-org operation — e.g. moving an entity from org A to org B with both ids in the uri. The guard
binds caller's selected org == the one addressed org == every entity's org; a move has three orgs
(caller authority, source, target) and the entity is mid-transition. Anchoring `org` on the target
404s (entity still belongs to source — even for super-user, since org-consistency does not
short-circuit on `isSuperUser`); anchoring on the source leaves target-access unguarded. And
boot-forcing makes it unavoidable — an `OrgAware` entity forces single-org `OrgAwareParam`.

Direction (an explicit, greppable OPT-OUT, not a weakening of the common path):
- `CrossOrgParam { val orgs: List<Stored<Organisation>> }` (source + target).
- `OrgIsolationBootCheck`: an `OrgAware` entity ⟹ params must be `OrgAwareParam` OR `CrossOrgParam`.
- `OrgIsolationGuard` abstains on `CrossOrgParam` (single-org consistency N/A); either a dedicated
  `CrossOrgGuard` requires the caller may access EVERY declared org (under one-active-org that means
  super-user / operator-scoped — correct: cross-tenant moves are an operator function), or the route
  takes explicit authz. A skill/linter should flag a `CrossOrgParam` that isn't operator-floored.

## 6. Round-2 security hardening notes (from the part-3 gate)

Documented inline in the code KDoc; tracked here for hardening + red-team follow-up:

- **Fail-open without the saas module (MEDIUM).** `OrgIsolationBootCheck` + `OrgIsolationGuard` are
  registered ONLY by `Funktor_Saas`. An app that marks entities `OrgAware` but omits the saas module
  gets no isolation AND no boot warning. Documented on `OrgAware` KDoc. Consider a REST-core boot
  assertion that fails start when a marker-typed param has no covering guard. Red-team: boot an app
  with an `OrgAware` route but no saas module; expect (today) silent no-protection.
- **Polymorphic/base-typed params (MEDIUM, low likelihood).** Boot-forcing detects org-ownership by
  the DECLARED `Stored<X>` type arg, so `Stored<Base>` (Base not `OrgAware`, concrete rows are) is
  not boot-forced. The guard now checks the RUNTIME value, so it catches this IF the params are
  `OrgAwareParam`; a base-typed param that also omits `OrgAwareParam` is unguarded. The entity-linter
  (item 2) is the backstop. Red-team: a base-typed entity route param.
- **Body-embedded entity refs (INFO).** Org-isolation covers only URL-resolved `Stored`/`Storable`
  params (converter `findById`); a `Stored<OrgAware>` deserialized from a request BODY is not
  guarded (and not converter-loaded, so no pre-auth oracle). Red-team: body-trust IDOR.

## Acceptance

- Each item is its own reviewed change (they are independent). Reference this doc from the part-3
  index when scheduling.

## Maintainer decisions (2026-12-09)

- The OrgAware entity linter (item 2) is a boot WARNING, not a failure (detection is heuristic).
- Branch isolation, cross-org moves (`CrossOrgParam`) and the general owner-in-URI rule: parked until an app needs them.

## History

- 2026-10-21: numbered ULTRA-00094 (was `docs/tasks/20260722-route-check-followups.md`).
- 2026-12-10: item 1 checked on wt/routes; open decision written (move vs keep at construction), recommendation C; not implemented.
