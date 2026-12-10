# ULTRA-00094: Route-check extension-point follow-ups (param-names, entity linter, branch isolation)

> **Status (2026-12-10): PAUSED.** Items 1, 2 and 6 (first note) done and merged (`0390aaf88`, `e551ec134`);
> items 3 to 5 parked (they wait on branches, ULTRA-00249). Docs: ULTRA-00393 (item 2), ULTRA-00394 (items 1, 6). (created 2026-07-22) Spun out of ULTRA-00090 (two phase auth consistent params)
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

What the code did (corrected in round 1: `Sse`, not `Plain`): `TypedRoute.Sse`, `WithParams` and `WithParamsAndBody` call `validateUriPattern()` in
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
- Web routes built with the framework's own `Routes` DSL (`funktor/core` `broker/Routes.kt`, `route(...)` builds a
  `TypedRoute`): a `Routes` subclass outside the REST `ApiFeature`s is no longer checked at all (added in round 2).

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

### Item 1: decided A (maintainer, 2026-12-10); plan

- `TypedRoute`: the `init` calls of `validateUriPattern()` are deleted; the rule stays as one public function,
  `missingUriParams()` (non-optional constructor params not in the pattern), so every caller runs the same rule.
  The `TypedRoute` KDoc says the rule is checked at start (and by codegen), no longer at construction.
- funktor/rest: `UriParamsBootCheck : RouteBootCheck`, registered by the rest module next to
  `ConverterCompatBootCheck`. One error per bad route naming the missing params: "add {id} to the pattern or give
  it a default". The runner lists every bad route in the one start message.
- funktor/codegen: `RestApiTsContributor` runs `missingUriParams()` itself and refuses to generate for a bad route,
  so the fixture's assumption (every query parameter is optional) stays true.
- Tests: unit tests of the rule and the check; a route that used to throw at construction is built now; an e2e
  start refused with the error; a codegen refusal; mutants.
- CHANGELOG, Breaking (behaviour): a route whose non-optional params are missing from its pattern no longer fails
  at construction (`ApiRoutes` init) but at start; codegen refuses it. Not storage: one backend is enough.

### Item 1: implemented (2026-12-10, wt/routes)

- `funktor/core` `TypedRoute`: the three `init { validateUriPattern() }` blocks are gone; `missingUriParams()`
  returns the names of the non-optional constructor params of the params class that are not in the pattern. The
  class KDoc says the rule is checked at start by `UriParamsBootCheck` and by codegen.
- `funktor/rest` `UriParamsBootCheck`, registered in `index_jvm.kt` with the other boot checks (after
  `AuthChainBootCheck`): one error per bad route, e.g. "Route 'GET /x': params 'P' have 'a', 'b' neither in the
  pattern nor optional. Fix: add {a} to the pattern or give it a default, add {b} to the pattern or give it a
  default." The runner joins all of them into the one start error.
- `funktor/codegen` `RestApiTsContributor.paramsOf`: `check(missing.isEmpty())`, "Route '...' (...) has parameters
  'x' neither in the pattern nor optional; the app would not start with it. Fix: add {x} to the pattern or give it a
  default." Fixture `FxMissingParamApiRoutes`.
- Tests: `ValidateRoutesOnAppStartingSpec` (the route is built without throwing; the exact message for three
  missing params; passing cases; the runner lists every bad route), `RestApiTsContributorSpec` (codegen refuses),
  e2e `UriParamsStartRefusedE2eSpec` in funktor/all (the start refused with the exact message).
- No existing test relied on the constructor throwing: the old text "misses route parameters" occurs nowhere else.
- Mutants (all RED, restored, cmp-identical): V1 `UriParamsBootCheck` reports nothing: rest 2 of 151, e2e 1 of 1
  (V1e); V2e its registration removed: e2e 1 of 1; V3 the codegen check disabled: codegen 1 of 105; V4 optional params
  counted as missing (`missingUriParams` filter dropped): rest 1 of 151.
- Suites for items 1 and 6 together (XML counts): core 815/0/0 (2 skipped), rest 151/0/0, codegen 105/0/0, saas
  84/0/0, all 815/0/0 (with the three new e2e specs), demo 67/0/0.
- CHANGELOG line (Breaking, behaviour): "funktor: a route whose non-optional params are neither in its URI pattern
  nor optional no longer fails when the `ApiRoutes` are constructed; the app start refuses it (`UriParamsBootCheck`,
  one message naming every bad route and the fix), and funktor codegen refuses to generate for it.
  `TypedRoute.missingUriParams()` exposes the rule. Routes built with the `Routes` DSL (`funktor/core`
  `broker/Routes.kt`) outside the REST `ApiFeature`s are no longer checked at all." (Round 2 added the last sentence.)

## 2. Entity `OrgAware` linter

Marking a domain entity `OrgAware` (funktor/saas) is the developer's opt-in; the boot check only
forces the PARAM side once an org-owned entity is actually resolved. A dev who forgets to mark an
org-owned entity `OrgAware` gets no signal. Add a lint/boot rule that flags entity types that look
org-owned (e.g. have an `org`/`orgId` field, or a `Ref<Organisation>`) but do not implement
`OrgAware`. Likely a detekt rule and/or a startup scan over the vault repositories.

### Item 2: implemented (2026-12-10, wt/routes)

Superseded in part below: the type matching (round 2, decision 2: single references only), the failure handling
(rounds 1 and 2), and the base over `OrgAware` subtypes (round 1 warned, round 2 moved it to the boot check as an
error, decision 1). The round sections below are current.

Per the maintainer decision (2026-12-09): a boot WARNING, never a failure.

- `funktor/saas/src/jvmMain/kotlin/isolation/OrgAwareEntityLintOnAppStarting.kt` (new): an
  `AppLifeCycleHooks.OnAppStarting` at `StartChecks`, registered by `Funktor_Saas` (one line in `index_jvm.kt`). It walks
  `Database.getRepositories()` and every stored class of each (`getAllStoredClasses`, polymorphic children included),
  and warns about a concrete class that does not implement `OrgAware` but has a primary-constructor field typed
  `Organisation` or with `Organisation` as a type argument (`Ref<Organisation>`, `Stored<Organisation>`), or a field
  named `org`, `orgId`, `organisation`, `organisationId`, `organization` or `organizationId`. One warning per class,
  naming the class, its repositories, the field and the fix. A detekt rule was not built: the boot scan sees what
  the app really stores, polymorphic children included.
- The warning goes to `AppStartFindings` (logged once at start, never stops it). `findings` is an optional
  dependency: `funktorSaas` also runs in kontainers without funktor core (the saas module's own test kontainer),
  where a hard dependency made the kontainer inconsistent; there the warning goes to the log. A lint that throws is
  one warning ("could not run"), never an error.
- QUESTION: no opt-out. An entity that is not org-owned but has an `orgId` field (e.g. a reference to some other
  system's org) warns at every start. An opt-out (an annotation, or a config list) is new public API, so not added;
  cheap to add later if the warning proves noisy.
- QUESTION: only primary-constructor fields are read, the shape of every vault entity in this repo.
- The polymorphic note of item 6: a stored base that is not `OrgAware` while some subtypes are is warned about
  (round 1, MAJOR), once per repository: "Entity base 'Doc' (repository 'x') is not OrgAware but its subtypes
  Invoice are: a route param Stored<Doc> is not forced to declare its org. ...". The precondition of the unguarded
  `Stored<Base>` route param is visible from the entities alone; the lint warns about the base whether or not a
  route uses it.
- QUESTION (maintainer): the names matched are exact (`org`, `orgId`, `orgRef`, `organisation`, `organisationId`,
  `organization`, `organizationId`). Wider matching (any name containing "org", `tenant`, `company`) finds more and
  warns more falsely; left as it is until you decide.
- Tests: `OrgAwareEntityLintSpec` (funktor/saas, 6): each detection path (`Ref`, `Stored`, the type itself, two
  names), no flag for an `OrgAware`, a plain or an abstract class, one warning per flagged class with its repository
  and no error, a failing lint is a warning, runs at `StartChecks`. `OrgAwareEntityLintE2eSpec` (funktor/all): a real
  start with a Karango and a Monko repository of entities that look org-owned (by type, by name) and one `OrgAware`
  entity: the app starts, no error, exactly the two warnings, none for the marked entity.
- Test evidence: `:funktor:saas:jvmTest` 66/0/0; `OrgAwareEntityLintE2eSpec` 1/0/0 (XML counts).
- Mutants (all RED, restored, cmp-identical): O1 OrgAware exemption removed (saas 2 of 66 fail); O2 type branch
  dropped (2 of 66); O3 name branch dropped (1 of 66); O4 warning raised as `findings.error` (e2e 1 of 1); O5
  registration removed from `Funktor_Saas` (e2e 1 of 1).
- Docs: nothing became false (`saas.astro:64-79`, `funktor.md:715-720` describe the marked case). For the DOCS
  follow-up: the warning and its heuristic.

### Item 2, round 1 fixes (2026-12-10)

Superseded in part by round 2: the base warning is gone (decision 1), `List<OrgId>` no longer warns (decision 2),
and only an `OutOfMemoryError` is rethrown.

- MAJOR: `orgAwareSubtypes(root, stored)`; per repository, a root stored class that is not `OrgAware` over
  `OrgAware` subtypes is one warning naming them.
- `OrgId` (ultra/security) is recognised as a field type and as a type argument; `orgRef` joins the names.
- Each repository and each class is checked in its own `attempt`: a failure is one warning naming it ("could not
  check repository 'x' (E), see the log"), its stack trace in the log, and the rest is still checked. No
  `CancellationException` clause (`report` does not suspend); a `VirtualMachineError` is rethrown. The source is
  no longer repeated in the message.
- `ORG_FIELD_NAMES` and `orgOwnershipHint` are internal.
- KDocs of `OrgAware` (`OrgIsolation.kt`) and `OrgIsolationBootCheck` name the lint and what it covers; no
  "follow-up" or "future scope" left.
- Tests: `OrgAwareEntityLintSpec` (funktor/saas): `OrgId` and `List<OrgId>`, `orgRef`, the base warning (exact
  text, once), no warning for an `OrgAware` base or one without `OrgAware` subtypes, one warning for a class
  stored by two repositories naming both, the could-not-run text, a broken repository named while the next is
  still checked. The value-echo test of `executionOrder` is deleted. `OrgAwareEntityLintE2eSpec`: a Karango
  repository of a sealed base with one `OrgAware` subtype; the start's lint warnings are exactly three (the
  framework's own entities add none).
- Mutants (all RED, restored, cmp-identical): Q1 base branch dropped (`orgAwareSubtypes` empty): saas 1 of 70, e2e
  1 of 1; Q2 no grouping (one entry per repository): saas 1; Q3 `OrgId` not a type: saas 1; Q4 no catch per
  repository: saas 1; Q5 `orgRef` dropped: saas 1; Q6 the source back in the message: saas 2. A first Q2
  (`groupBy({ it }, ...)`) did not compile and was replaced; it counts for nothing.
- Green (XML counts, under the heavy-build lock, after the last change): `:funktor:saas:jvmTest` 70 / 0 / 0,
  `:funktor:all:jvmTest` 782 / 0 / 0.

### Item 2, round 2 fixes (2026-12-10)

- Decision 1: `OrgIsolationBootCheck` refuses the start for a `Stored<X>` or `Storable<X>` param (its existing
  scope; `Ref` params are not resolved from the URL) of params that are not `OrgAwareParam`, when X or any of
  `PolymorphicParentUtil.getChildren(X)` is `OrgAware`. The error names the route, the param and the `OrgAware`
  subtypes: "... resolve org-owned (OrgAware) entities (doc (OrgAware subtypes of 'Doc': Invoice)) but ...". The
  lint's base warning (`orgAwareSubtypes`, `warnBase`, and its dead `it != root`) is gone.
- `getChildren` and its recursion (`Polymorphic.kt:232-233`): decided fail closed, explained. A failure listing
  the subtypes (a `StackOverflowError` from a `childTypes` cycle, or reflection failing, e.g. on an inaccessible
  companion) is a start error naming the param and the error: "the subtypes of params 'P' (c (StackOverflowError))
  cannot be listed, so whether they are org-owned is unknown ...". Only an `OutOfMemoryError` is rethrown. The
  lint meets the same recursion in `getAllStoredClasses`: there it is a warning naming the repository.
- Decision 2: the lint counts the field type itself and the argument of a single reference (`Ref`, any
  `Storable`: `Stored`, `New`); `LazyRef` no longer exists (merged into `Ref`). A `List<OrgId>`,
  `List<Ref<Organisation>>` or `Map<String, OrgId>` does not warn.
- The lint rethrows only `OutOfMemoryError`; a `StackOverflowError` is a warning. One outer attempt around the
  whole report, so a failure outside the per-repository and per-class attempts (reading `repo.name`) is one
  warning too. The KDoc says so.
- `funktorSaas()` and `Database`: made optional (`Database?`). Saas runs on its Null storages without a vault;
  then the lint has nothing to check and says nothing.
- `OrgIsolation.kt` KDoc scoped: with saas the boot check covers base-typed params; without saas nothing is
  checked and nothing warns, pointing to item 6 (first note).
- Tests, `OrgAwareEntityLintSpec`: every `ORG_FIELD_NAMES` entry as a literal through the detection; `OrgId`
  single, and no warning for a list or map of org references; a sealed class with a constructor (`isSealed`); a
  class whose check throws (`IllegalStateException`, `StackOverflowError`) named while the next is still checked
  (through the internal `hintOf` seam: the kontainer builds the class by its primary constructor); a failure
  outside the inner attempts (a repository whose name throws); the `findings == null` arm through a capturing
  logger, the source named once; no `Database`; a base over `OrgAware` subtypes gives no lint warning.
  `OrgIsolationSpec`: a base-typed `Stored` and `Storable` param over an `OrgAware` subtype two levels down fails
  naming route, param and subtype; the same in `OrgAwareParam` passes; a base without `OrgAware` subtypes passes; a
  `childTypes` cycle fails explained. `OrgBaseParamRefusedE2eSpec` / `OrgBaseParamBoundE2eSpec` (funktor/all): a
  real start refused with an `AppStartException` naming route and param; the `OrgAwareParam` route starts with no
  error. `OrgAwareEntityLintE2eSpec`: two lint warnings in the whole start, none for the base.
- ULTRA-00095 lines 31 and 33 call the lint a follow-up; not this track's ticket, the coordinator fixes them on
  master.
- Mutants (all RED, restored, cmp-identical): S1 subtypes ignored in the boot check: saas 2 of 77, e2e 1 of 2
  (the refused start); S2 the boot check rethrows a `StackOverflowError`: saas 1; S3 collection arguments counted
  again: saas 1; S4 the lint rethrows every `VirtualMachineError`: saas 1; S5 no outer attempt: saas 1; S6 the
  `isSealed` exemption dropped: saas 1; S7 a missing `Database` dereferenced: saas 1; S8 the source dropped from the
  log-only warning: saas 1.
- Green (XML counts, under the heavy-build lock, after the last change): `:funktor:saas:jvmTest` 77 / 0 / 0,
  `:funktor:all:jvmTest` 784 / 0 / 0. `:funktor:rest:jvmTest` not run: nothing in funktor/rest changed.

### Item 2, round 3 fixes (2026-12-10)

- MAJOR, within the maintainer's mechanism (no converter change): `OrgIsolationBootCheck(database: Database?)`
  decides by what the resolving repository can return: `getRepositoryStoringOrNull(X)` and all its
  `getAllStoredClasses()`, not only X's subtypes. Without a `Database` or a repository for X it takes the root of
  X's polymorphic ancestors (sealed or with a `Polymorphic.Parent` companion) and all its children. Each set adds
  the parents' `defaultType`. The error names the source: "doc (repository 'x' also returns OrgAware Invoice)" or
  "(the hierarchy of 'Doc' also returns ...)". Under `OrgAwareParam` the guard checks the runtime value, so a
  foreign `OrgAware` row in such a slot answers 404.
- "cannot be listed": the cycle explanation only for a `StackOverflowError`; otherwise the exception class and its
  message ("reflection on 'X' failed" without one). `@Suppress("TooGenericExceptionCaught")` added. A null
  `simpleName` falls back to the Java class name.
- KDocs: `OrgIsolationBootCheck` and `OrgIsolation.kt` say exactly this. Item 6 text names the boot check.
- NITs: the lint spec asserts `ORG_FIELD_NAMES` equals the literal set; the unused `OalByOrgRef` is gone.
- Tests, `OrgIsolationSpec`: scenario A (an open intermediate under a Parent root) and B (a sibling), each refused
  with a repository and without one; a hierarchy part kept in its own repository without `OrgAware` rows passes
  with the `Database` and is refused without it; an `OrgAware` `defaultType` outside `childTypes` counts; an
  `IllegalAccessException` (a private class's companion) refuses naming the exception, not a cycle.
  `OrgBaseParamBootCheckE2eSpec` (funktor/all): A and B refused at a real start (Karango), and bound by
  `OrgAwareParam` they start and, on Karango and on Monko, an own row answers 200 while a foreign `OrgAware`
  Invoice in the intermediate slot and in the sibling slot answers 404.
- Mutants (all RED, restored, cmp-identical): T1 the repository ignored (always the hierarchy): saas 2 of 81; T2
  the hierarchy from X itself, not its root: saas 2; T3 default types dropped: saas 1; T4 only the repository's
  subclasses of X: saas 1; T5 every failure explained as a cycle: saas 1; T6e the round-2 logic
  (`getChildren(X)`) back: e2e 3 of 3 (A, B and the sealed base refused at start). A first T6e run used a wildcard
  `--tests` filter that matched nothing ("No tests found"); it counts for nothing and was rerun with class names.
- Green (XML counts, under the heavy-build lock, after the last change): `:funktor:saas:jvmTest` 81 / 0 / 0,
  `:funktor:all:jvmTest` 788 / 0 / 0 (all six `OrgBaseParam*` cases in it). A targeted run with a wildcard
  `--tests` filter had looked green while the round-2 e2e still asserted the old message; the full run caught it
  and the assertion was fixed before the run above.

### Item 2, round 4 fixes (2026-12-10)

- Default types are closed to a fixpoint: each default adds itself, its `getChildren` and their own defaults, each
  class once (a default that names itself ends). In both arms.
- The hierarchy arm takes the union over ALL polymorphic ancestors of X, not only the topmost: a non-sealed top
  whose companion does not list a lower Parent's subtree no longer hides it. The KDoc says the arm exists for
  custom converters (the vault converter cannot load X without a repository). With a `Database` but no repository
  for X the error says "no repository stores 'X'; the hierarchy of '...' holds OrgAware ...".
- KDocs: an `OutOfMemoryError` is rethrown to the runner (`ValidateRoutesOnAppStarting` for the boot check, the
  StartChecks band of the app start for the lint), which reports it as a start error. Checked in the code.
- The lint's null `simpleName` falls back to the Java class name, as in the boot check. `OrgIsolationSpec`
  formatting.
- For the DOCS follow-up: under `OrgAwareParam` the guard refuses a FOREIGN org's row in any slot, but an own-org
  row of another type (an Invoice id in a `Stored<Memo>` slot of the same repository) passes it and reaches the
  handler as the wrong type (a 500 on use, or an id-only use); not cross-org, and following the maintainer's
  answer it is the route's `ConsistentParam` that checks the params fit together.
- Tests (`OrgIsolationSpec`): a sealed default over an `OrgAware` subtype outside `childTypes` is refused; a
  default naming itself passes and ends; a sibling under a lower Parent not listed by the top is refused without a
  `Database`, and with one but no repository the error says so.
- Mutants (all RED, restored, cmp-identical): U1 a default's children dropped: saas 1 of 84; U2 only the topmost
  ancestor: saas 1; U3 the "no repository" wording never chosen: saas 1. Not mutated: the visited set (a mutant
  would hang, not fail; the self-default test bounds it by finishing).
- Green (XML counts, under the heavy-build lock, after the last change): `:funktor:saas:jvmTest` 84 / 0 / 0,
  `:funktor:all:jvmTest` 788 / 0 / 0.

### Items 3, 4, 5: parked

Branch isolation (3), user-level isolation (4) and cross-org moves (5) are parked by the maintainer decision of
2026-12-09 ("parked until an app needs them"). Not started.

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
  `OrgAwareParam`; a base-typed param that also omits `OrgAwareParam` is unguarded. Since item 2 round 3
  the boot check refuses it: it decides by everything the resolving repository can return. Red-team: a
  base-typed entity route param.
- **Body-embedded entity refs (INFO).** Org-isolation covers only URL-resolved `Stored`/`Storable`
  params (converter `findById`); a `Stored<OrgAware>` deserialized from a request BODY is not
  guarded (and not converter-loaded, so no pre-auth oracle). Red-team: body-trust IDOR.

### Item 6, first note: OPEN DECISION (2026-12-10, routes track; not implemented)

The fail-open without the saas module: an app that marks entities `OrgAware` but does not install `funktorSaas`
gets neither `OrgIsolationBootCheck` nor `OrgIsolationGuard`, and no signal. (Apps built through funktor/all's
`funktor(...)` always install it; the risk is an app composing modules by hand.) The new lint of item 2 does not
help: it is registered by the same module.

Closing it means a check OUTSIDE the saas module that knows which param markers need a guard, which is new public
API in funktor/rest or funktor/core. Example of the gap:

```kotlin
// funktor-saas on the classpath, but kontainer { funktorCore(); funktorRest(); /* no funktorSaas() */ }
data class InvoiceParams(override val org: Stored<Organisation>, val invoice: Stored<Invoice>) : OrgAwareParam
// Today: the app starts, the route serves any org's invoice to anyone its auth floor admits.
```

Options:

- A. A guard registry in funktor/rest: a marker interface that needs a guard is annotated
  (`@RequiresRouteGuard` on `OrgAwareParam`), each `RouteParamsGuard` declares the markers it covers, and
  `ValidateRoutesOnAppStarting` fails the start (an ERROR) when a route's params implement an annotated marker that
  no registered guard covers. Fail closed; touches funktor/rest (annotation, a `covers` member on
  `RouteParamsGuard`) and funktor/saas.
- B. The same detection, but a WARNING.
- C. Document only (the `OrgAware` KDoc already says it): no code.

Recommendation: A. The situation it refuses is a cross-org IDOR by construction, which only a misconfigured app
can reach, so failing its start breaks nothing that works safely today. B leaves the hole open on a line in the
log; C relies on reading the KDoc. Cost of A: new public API on `RouteParamsGuard`, a breaking change for any
custom guard if the member has no default (give it a default of "covers nothing" to keep it source compatible).

### Item 6, first note: decided A (maintainer, 2026-12-10); plan

- funktor/rest: `@RequiresRouteGuard`, an annotation for marker interfaces of route params. `RouteParamsGuard` gets
  `val covers: Set<KClass<*>>` with a default of nothing (source compatible).
  `ValidateRoutesOnAppStarting` gets the registered guards and fails the start (an error) when a route's params
  implement an annotated marker that no registered guard covers (a guard covers a marker when the marker is one of
  its `covers` or a subtype of one).
- funktor/saas: `OrgAwareParam` is annotated `@RequiresRouteGuard`; `OrgIsolationGuard` covers `OrgAwareParam`.
- Tests: unit tests of the coverage rule; e2e: a hand-composed kontainer without `funktorSaas` and an
  `OrgAwareParam` route refuses to start, with saas it starts. Mutants.
- CHANGELOG: Breaking (behaviour) for apps that compose modules by hand without saas and serve `OrgAwareParam`
  routes (they no longer start); Added: the annotation and `covers`. Not storage: one backend is enough.

### Item 6, first note: implemented (2026-12-10, wt/routes)

As first committed (9b921589e); round 1 changed the coverage rule, its home and the message (see the round 1 fixes).

- `funktor/rest`: `RequiresRouteGuard` (runtime annotation on classes); `RouteParamsGuard.covers` defaults to
  `emptySet()`; `ValidateRoutesOnAppStarting` takes `guards: Lazy<List<RouteParamsGuard>>` and, per route, reports
  every annotated marker among the params class and its supertypes that no guard covers (`marker.isSubclassOf(c)`
  for some `c` in some `covers`): "Route 'GET /x': params 'P' implement 'M', which needs a route guard
  (@RequiresRouteGuard), but no registered RouteParamsGuard covers it, so the route would go unchecked. Fix:
  install the module that registers its guard."
- `funktor/saas`: `OrgAwareParam` is `@RequiresRouteGuard`; `OrgIsolationGuard.covers = setOf(OrgAwareParam::class)`.
  The `OrgAware` / `OrgAwareParam` KDocs say a route with such params does not start without the saas module.
- Tests: `ValidateRoutesOnAppStartingSpec` (no guard, a guard with empty `covers`, a guard covering something else:
  each the exact error; a guard covering the marker or a supertype of it passes; unmarked params need none; the
  default `covers` is empty); e2e in funktor/all: `OrgAwareParamWithoutSaasRefusedE2eSpec` (a hand-composed
  kontainer without `funktorSaas` and an `OrgAwareParam` route: start refused with the exact message) and
  `OrgAwareParamWithSaasStartsE2eSpec` (the same kontainer with `funktorSaas` starts without start errors).
- Docs made false (for the DOCS follow-up; docs-site is not edited here): `docs-site/src/data/llms/funktor.md`
  lines 867-868 and the Aside of `docs-site/src/pages/ultra/funktor/saas.astro` (lines 136-138) say a blueprint
  without saas gets the interfaces and no checks; now an `OrgAwareParam` route refuses to start without saas. No docs mention the
  construction-time check of item 1.
- Mutants (all RED, restored, cmp-identical): W1 the coverage check not run: rest 1 of 151, e2e without saas 1 of 2
  (W1e); W2 `isSubclassOf` replaced by equality: rest 1 of 151 (the supertype case); W3e `OrgIsolationGuard.covers`
  empty: e2e with saas 1 of 2; W4e `@RequiresRouteGuard` removed from `OrgAwareParam`: e2e without saas 1 of 2.
- CHANGELOG lines. Breaking (behaviour): "funktor: an app composed by hand without `funktorSaas` no longer starts
  when a route's params implement `OrgAwareParam`; before, the route ran without the org check. An app with its own
  guard for `OrgAwareParam` is refused too until that guard declares the marker in `RouteParamsGuard.covers` (the
  start message says how). `funktor(...)` always installs saas and is unaffected." Breaking (behaviour): "funktor
  rest: a route whose body type (or a type argument of it) implements a `@RequiresRouteGuard` marker no longer
  starts, whatever the guards: guards never see bodies; move the marker to the params." Added: "funktor rest: `@RequiresRouteGuard` for marker interfaces of route
  params, `RouteParamsGuard.covers` (default: nothing) and `RequiredGuardsBootCheck`: the start fails when a route's
  params implement a marked interface that no registered guard lists in `covers` (exact class), and when a route's
  body implements one (guards never see bodies). `RouteBootCheck.validateAll` (default: `validate` per route) lets a
  check report one error over several routes." (Rounds 1 and 2 changed these lines.)

### Items 1 and 6, round 1 fixes (2026-12-10)

The ledger is under Review record. Each finding was checked against the code before acting; S-X1 did not survive
(`Sse` already called `validateUriPattern` at the parent commit, so SSE routes are not newly checked).

- I1 (MAJOR): coverage is exact, `marker in covers` over all registered guards. A guard covering a supertype (`Any`,
  a parent marker) no longer covers an annotated marker; the spec case that asserted the opposite is inverted.
  `RouteParamsGuard.covers` KDoc: "every marker it enforces, by exact class".
- D-M6: the rule moved out of the runner into `RequiredGuardsBootCheck(guards) : RouteBootCheck`, registered in
  `Funktor_Rest` after `UriParamsBootCheck`; `ValidateRoutesOnAppStarting` loses its `guards` parameter and is a thin
  runner again. To report one error over several routes, `RouteBootCheck` gets `validateAll(routes)`, by default
  `routes.flatMap { validate(it) }` (source compatible); the runner calls it once per check with all routes, so the
  errors are grouped by check, then by route.
- I7: one error per uncovered marker, listing its routes with the right number: "Marker 'M' (@RequiresRouteGuard) is
  implemented by the params of 2 routes ('GET /a' (params 'P'), ...), but no registered RouteParamsGuard covers it,
  so these routes would go unchecked. Fix: install the module that registers its guard (see the marker's KDoc; for
  OrgAwareParam: funktorSaas), or declare the marker in your own guard's RouteParamsGuard.covers." The
  `OrgAwareParam` KDoc names `funktorSaas` and its `OrgIsolationGuard`.
- S-M5 (added by the gate, not by a maintainer decision; the coordinator pools it for the maintainer's
  confirmation): a route whose body type (or a type argument of it, e.g. `List<X>`) implements a marker refuses the start,
  whatever the guards: "Route 'POST /x': body 'B' implements 'M' (@RequiresRouteGuard), but markers on a body are
  never guarded; move it to the params."
- S-M2: tests for a marker reached through an unannotated intermediate interface and through an abstract base class,
  and for two guards of which only the second covers. Annotated params classes are kept as markers of their own (an
  app may mark a single params class; the annotation targets classes), with a test.
- I2, I3: `UriParamsBootCheck` KDoc gives the real reason (a param outside the pattern travels as a query param,
  codegen emits query params as optional, so a required one is easy to leave out and the call fails); the spec KDoc
  names all four REST checks.
- I5: the open-decision text said `Plain`; it was `Sse` (corrected above). I6: re-read the XML: core and all both
  have 815 tests (14 and 77 result files), a coincidence, not a copy.
- Mutants (all RED, restored, cmp-identical): X1 coverage by supertype again: rest 1 of 156; X2 direct supertypes
  only: rest 1; X3 the params class itself not a marker: rest 1; X4 only the first guard read: rest 1; X5 the body
  check dropped: rest 1; X6 body type arguments ignored: rest 1; X7 the runner calls `validate` per route instead of
  `validateAll`: rest 1; X8e `RequiredGuardsBootCheck` not registered: e2e without saas 1 of 2; W3e and W4e re-run on
  the new check: RED as before.
- Suites after round 1 (XML counts, result files in brackets): core 815/0/0, 2 skipped (14), rest 156/0/0 (19),
  codegen 105/0/0 (9), saas 84/0/0 (9), all 815/0/0 (77), demo 67/0/0 (14).
- Residuals (recorded, not fixed; for the ULTRA-00095 red-team list, which the coordinator carries on master):
  item 6 is closed for `OrgAwareParam` routes only: a route with a `Stored<X : OrgAware>` param that is not
  `OrgAwareParam`, in an app without saas, still starts (S-M3; `OrgIsolationBootCheck` lives in saas; extending the
  rule is a maintainer question). Routes mounted outside `ApiFeature`s (the public `Route.handle` in `routing.kt`)
  are not start-checked at all (S-M4, pre-existing; a request-time fail-closed check is a maintainer question).

The other two notes of item 6 (base-typed params, body-embedded refs) stay red-team scenarios. Base-typed params
are covered by `OrgIsolationBootCheck` since item 2 round 3 (an error, not a warning): a `Stored<X>` param whose
resolving repository can return an `OrgAware` row (a base, an open intermediate, a sibling) must be
`OrgAwareParam`. Body-embedded refs it does not cover.

## Acceptance

- Each item is its own reviewed change (they are independent). Reference this doc from the part-3
  index when scheduling.

## Maintainer decisions (2026-12-09)

- The OrgAware entity linter (item 2) is a boot WARNING, not a failure (detection is heuristic).
- Branch isolation, cross-org moves (`CrossOrgParam`) and the general owner-in-URI rule: parked until an app needs them.

## Review record

### Item 2, round 1 ledger (2026-12-10; rung 1; NOT clean: 1 MAJOR)

Commit 5e84135a2 was never gated; the coordinator ran round 1. Each finding checked against the code before acting.

| Round | Sev | path:line | Claim | Disposition | Reason |
|---|---|---|---|---|---|
| 1 | MAJOR (domain M1 = security S1) | `isolation/OrgAwareEntityLintOnAppStarting.kt:40-41` | A stored base that is not `OrgAware` over `OrgAware` subtypes gets no warning, yet `OrgIsolationBootCheck.kt:20-21`, `OrgIsolation.kt:22-27` and item 6 name the lint as the backstop for exactly that shape (`Stored<Base>` param without `OrgAwareParam`: a silent cross-org read). | CONFIRMED, fix | Abstract and sealed classes return null at :41, and nothing compares a repository's root with its subtypes. "The lint sees entities, not routes" was wrong: the precondition is visible from the entities alone. |
| 1 | MINOR | `OrgIsolation.kt:22-27`, `OrgIsolationBootCheck.kt:20-21`, ticket | The KDocs and the ticket still say "linter (follow-up)" and "future scope". | CONFIRMED, fix | |
| 1 | MINOR | `orgOwnershipHint` | `OrgId` (ultra/security) is not recognised as a type or a type argument; `orgRef` is not among the names. | CONFIRMED, fix | Wider name matching: QUESTION for the maintainer. |
| 1 | MINOR | `report` | One throw anywhere ends the whole lint; the failing class is not named. | CONFIRMED, fix | Caught per repository and per class. |
| 1 | MINOR | `report` | The `CancellationException` clause is dead: `report` does not suspend. | CONFIRMED, fix | |
| 1 | MINOR | companion | `ORG_FIELD_NAMES` and `orgOwnershipHint` are public API for no caller. | CONFIRMED, fix (internal) | |
| 1 | MINOR | `OrgAwareEntityLintSpec` "runs with the start checks" | Echoes a value, proves no behaviour. | CONFIRMED, deleted | A behaviour test needs a start that fails another check; the e2e start already shows the warning in a real start. |
| 1 | MINOR | `report` (`groupBy`) | One warning per class over overlapping repositories is untested. | CONFIRMED, fix (test and mutant) | |
| 1 | MINOR | `OrgAwareEntityLintE2eSpec` | Asserts only the fixture's warnings, not the total of the start: framework noise would go unseen. | CONFIRMED, fix | |
| 1 | MINOR | `report` | The could-not-run message names the source twice ("Org-aware entity lint: Org-aware entity lint could not run"). | CONFIRMED, fix | |
| 1 | MINOR | ticket | The status line still says NOT STARTED. | CONFIRMED, fix | |

### Item 2, round 2 ledger (2026-12-10; rung 2; CLEAN in all three charters)

0 CRITICAL, 0 MAJOR. The MINORs below were each checked against the code at 18a7c1440.

| Round | Sev | path:line | Claim | Disposition | Reason |
|---|---|---|---|---|---|
| 2 | MINOR | `OrgIsolation.kt:23-25` | Unscoped: reads as if base-typed params were always covered; without saas nothing is checked and nothing warns. | CONFIRMED, fix | |
| 2 | MINOR | `OrgAwareEntityLintOnAppStarting` (`attempt`) | `VirtualMachineError` is rethrown, so a `StackOverflowError` from `getChildren` (no cycle guard, `Polymorphic.kt:232-233`) stops the start unexplained; `repo.name` and `nameOf` run outside any attempt. | CONFIRMED, fix | |
| 2 | MINOR | `OrgAwareEntityLintSpec` | No table over all `ORG_FIELD_NAMES`; the per-class attempt, the `findings == null` arm and the `isSealed` exemption are untested. | CONFIRMED, fix | |
| 2 | MINOR | `orgAwareSubtypes` | `it != root` is dead (the root is not `OrgAware` there). | CONFIRMED, gone with the base warning (decision 1) | |
| 2 | MINOR | ticket | The Item 2 bullets superseded by round 1 read as current; ULTRA-00095 lines 31 and 33 call the lint a follow-up. | CONFIRMED; Item 2 marked; ULTRA-00095 is not this track's, the coordinator fixes it on master | |
| 2 | MINOR | `index_jvm.kt` (`funktorSaas`) | The lint needs a `Database` in the kontainer. | CONFIRMED, decided below (Item 2, round 2 fixes) | |

### Item 2, round 3 ledger (2026-12-10; rung 2; NOT clean: 1 MAJOR)

Each finding checked against the code at be8fbe709 before acting.

| Round | Sev | path:line | Claim | Disposition | Reason |
|---|---|---|---|---|---|
| 3 | MAJOR (security) | `OrgIsolationBootCheck.kt` (`getChildren(inner)`); `Polymorphic.kt:240-247`; `broker/vault/vault.kt:31` | The check decides by `getChildren(X)`, but the converter loads `Stored<X>` through `getRepositoryStoring(X).findById`: ANY row of that repository (`Repository.stores` accepts subtypes, nothing checks the row is an X). Missed: (A) an open or abstract intermediate without its own Parent companion over `OrgAware` rows (`getChildren(Billing)` is empty); (B) a sibling `Stored<Memo>` in a repository that also stores an `OrgAware` Invoice: an Invoice id loads into the Memo param. Both a silent cross-org read. | CONFIRMED, fix | `getChildren` seeds only from the class's own companion and its sealed subclasses (`Polymorphic.kt:240-247`); the converter resolves by repository. No converter change (maintainer, below). |
| 3 | MINOR | `OrgIsolationBootCheck.kt` ("cannot be listed") | The message explains a childTypes cycle whatever the failure was. | CONFIRMED, fix | |
| 3 | MINOR | `OrgIsolationBootCheck.kt` | No `@Suppress("TooGenericExceptionCaught")` as on the lint's catch. | CONFIRMED, fix | |
| 3 | MINOR | ticket item 6 | The base-typed-params text names the lint as the backstop; it is the boot check now. | CONFIRMED, fix | |
| 3 | MINOR | `OrgIsolationBootCheck.kt` | A `Polymorphic.Parent.defaultType` outside `childTypes` is never considered. | CONFIRMED, fix | |
| 3 | NIT | `OrgAwareEntityLintSpec` | "exactly these" is not asserted; unused fixtures remain. | CONFIRMED, fix | |
| 3 | NIT | `OrgIsolationBootCheck.kt` | A null `simpleName` prints "null". | CONFIRMED, fix | Falls back to the class name. |

### Item 2, round 4 ledger (2026-12-10; rung 2; CLEAN in all three charters)

0 CRITICAL, 0 MAJOR. Each MINOR checked against the code at 71fd48e69 before acting.

| Round | Sev | path:line | Claim | Disposition | Reason |
|---|---|---|---|---|---|
| 4 | MINOR (two reviewers) | `OrgIsolationBootCheck.kt` (`returnable`) | A `defaultType` is added, but not its own children nor its own `defaultType`: a sealed default over an `OrgAware` subtype is missed. | CONFIRMED, fix | Closed to a fixpoint with a visited set. |
| 4 | MINOR | `OrgIsolationBootCheck.kt` (`rootsOf`) | Only the topmost ancestor's children count: a non-sealed top whose companion does not list a lower Parent's subtree misses it. The arm's purpose (custom converters) and the "no repository" case are not said. | CONFIRMED, fix | Union over all polymorphic ancestors. |
| 4 | MINOR | `OrgIsolationBootCheck.kt:32`, `OrgAwareEntityLintOnAppStarting.kt` KDoc | "Only an `OutOfMemoryError` is rethrown" does not say where it goes. | CONFIRMED, fix | `ValidateRoutesOnAppStarting.report` and the StartChecks band of `AppLifeCycleBuilder` turn it into a start error. |
| 4 | MINOR | `OrgAwareEntityLintOnAppStarting.nameOf` | A null `simpleName` prints the KClass, unlike the boot check. | CONFIRMED, fix | |
| 4 | NIT | `OrgIsolationSpec.kt:207-208` | Formatting of the A/B test's pairs. | CONFIRMED, fix | |
| 4 | MINOR | ticket | Under `OrgAwareParam` an own-org row of another type passes the guard and reaches the handler as the wrong type; not cross-org; unsaid. | CONFIRMED, one sentence for the DOCS follow-up | Follows from the maintainer's ConsistentParam answer. |

### Items 1 and 6, round 1 ledger (2026-12-10; rung 1; NOT clean: 1 MAJOR)

Copied from the coordinator's ledger (commit 9b921589e).

Verdict: UNCLEAN (implementation charter: 1 MAJOR). Domain and security: clean.

| Id | Sev | Finding | Verified | Action |
|---|---|---|---|---|
| I1 = S-M1 = D-M1 | MAJOR | coverage by supertype (`isSubclassOf`, ValidateRoutesOnAppStarting.kt:88): `covers = {Any}` or a parent marker's guard silences an annotated marker | CONFIRMED (read :88) | exact match; spec :231 inverted; new mutant |
| S-M2 = D-M3 = I4 | MINOR | no test with marker via intermediate interface / abstract base; no multi-guard case | CONFIRMED by reading the fixtures | add cases, mutate `superclasses`, `listOf(params)+`, one-guard-only |
| I2 = D-M2 | MINOR | UriParamsBootCheck KDoc "never rendered nor matched" false | CONFIRMED (renderer renders as query) | reword |
| I3 = D-N1 | MINOR | spec KDoc "two REST checks" | CONFIRMED | fix |
| I5 | MINOR | ticket says Plain had the init check; it was Sse | CONFIRMED (parent commit :85) | fix ticket |
| I6 | NIT | identical 815 counts for core and all | to check | re-read XML, correct |
| S-M6 = D-M5 = I7 | NIT/MINOR | message: no "or declare it in your guard's covers", number, once per route | CONFIRMED | add the alternative, name saas for OrgAwareParam via the marker KDoc hint, one error per marker listing its routes |
| D-M6 | MINOR | coverage rule inside the "thin runner" | CONFIRMED | move into `RequiredGuardsBootCheck : RouteBootCheck`, registered next to UriParamsBootCheck |
| S-M3 = D-M4 | MINOR | entity side of item 6 (Stored<X:OrgAware> without OrgAwareParam, no saas) still open | CONFIRMED | record residual in ticket and red-team list (ULTRA-00095); extension is a maintainer question |
| S-M5 | MINOR | a body implementing a marker is never guarded | CONFIRMED (guards get params only) | refuse at start: body type implementing a @RequiresRouteGuard marker ("move it to the params") |
| S-M4 | MINOR | routes mounted outside ApiFeatures are not checked (pre-existing) | CONFIRMED (routing.kt Route.handle public) | record for red team; request-time fail-closed check is a maintainer question |
| S-X1 | MINOR | SSE checked for the first time | NOT CONFIRMED: Sse had validateUriPattern at parent :85 | none |

### Items 1 and 6, round 2 ledger (2026-12-10; rung 2; CLEAN in all three charters)

0 CRITICAL, 0 MAJOR on 063ef5af9. MINOR batch from the coordinator, done without a further gate (the coordinator
checks the diff): CHANGELOG lines for the body refusal, the `Routes` DSL and own `OrgAwareParam` guards; the
`Routes` DSL in the "who loses the check" list; S-M5 marked as a gate addition; KDocs say only the declared body type
and its type arguments are inspected; an e2e for a body implementing `OrgAwareParam` with saas; the two-route
message pinned as a literal; the unused default of `RequiredGuardsBootCheck.guards` dropped.
Evidence: mutant Y1e (the body check dropped): the new e2e `OrgAwareBodyRefusedE2eSpec` fails 1 of 1 (RED,
restored, cmp-identical). Suites (XML counts, result files in brackets): rest 156/0/0 (19), saas 84/0/0 (9), all
816/0/0 (78).

## Maintainer decisions (2026-12-10)

- Item 1: "A: move to boot check" (against the recommendation C). Delete the init calls of validateUriPattern in
  TypedRoute, add UriParamsBootCheck : RouteBootCheck with one aggregated message listing every bad route, missing
  params named ("add {id} to the pattern or give it a default"). Because codegen and direct TypedRoute users lose
  the construction check: make funktor/codegen call the same rule itself (refuse to generate for a bad route,
  keeping the fixture's assumption true), and say in the TypedRoute KDoc that the rule is checked at start. Tests
  that relied on the constructor throwing change. CHANGELOG Breaking (behaviour): the failure point moves from
  construction to start.
- Item 6 (first note): "A: fail the start (Rec.)". @RequiresRouteGuard annotation on marker interfaces (on
  OrgAwareParam), RouteParamsGuard gets a `covers` member with a default of nothing (source compatible),
  OrgIsolationGuard covers OrgAwareParam, ValidateRoutesOnAppStarting fails the start when a route's params
  implement an annotated marker no registered guard covers. E2e: a hand-composed kontainer without funktorSaas and
  an OrgAwareParam route refuses to start; with saas it starts.

- Round 3, asked whether to add an instance check to the converter: "The mechanism to check this is the
  ConsistentParam interface. So the route param should implement this and check that all params in the route fit
  together. This is why the route layout should always follow the pattern "from biggest to finest", like
  /org/{org}/invoice/{invoice}. And isConsistent() would check something like: invoice.org hasSameIdAs org". So: no
  converter change; the boot check forces `OrgAwareParam` whenever the resolving repository can return an
  `OrgAware` row.

- Decision 1, "Exact boot-check error (Rec.)": `OrgIsolationBootCheck` refuses the start when a route param
  `Stored<X>` (keeping the check's existing scope) is not `OrgAwareParam` and X or ANY of
  `PolymorphicParentUtil.getChildren(X)` (transitive) is `OrgAware`. An error, like the existing rule. The lint's
  base warning (`orgAwareSubtypes`, `warnBase`) is dropped as surplus.
- Decision 2, "Single refs only (Rec.)": the lint counts the field type itself and the argument of single-reference
  wrappers (`Ref`, `Stored`, `LazyRef`, `Storable` if present), not `Collection`/`Map` arguments; `List<OrgId>` no
  longer warns.

## History

- 2026-10-21: numbered ULTRA-00094 (was `docs/tasks/20260722-route-check-followups.md`).
- 2026-12-10: item 1 checked on wt/routes; open decision written (move vs keep at construction), recommendation C; not implemented.
- 2026-12-10: item 2 implemented on wt/routes (start warning); items 3 to 5 parked by decision; item 6 first note: open decision, recommendation A.
- 2026-12-10: item 2 round 1 (rung 1) NOT clean: MAJOR, a base over `OrgAware` subtypes was not warned about; it
  and the MINORs fixed on wt/routes; round 2 at rung 2 next. IN REVIEW.
- 2026-12-10: round 2 (rung 2) CLEAN; maintainer decisions "Exact boot-check error" and "Single refs only" and the
  MINORs done on wt/routes. Decision 1 adds a start refusal: gate round 3 (rung 2) next. IN REVIEW.
- 2026-12-10: round 3 NOT clean (security MAJOR: the converter loads any row of the repository, the check looked
  only at subtypes); maintainer: no converter change, the ConsistentParam / OrgAwareParam mechanism; fixed on
  wt/routes by deciding per resolving repository. Round 4 (rung 2) next. IN REVIEW.
- 2026-12-10: round 4 (rung 2) CLEAN in all three charters; its MINORs fixed on wt/routes (default closure, all
  ancestors, KDocs, DOCS note). The coordinator checks the diff and merges.
- 2026-12-10: master merged into wt/routes (fast-forward to a70991c98); items 1 and 6 (first note) implemented per
  the maintainer decisions (A, A): `UriParamsBootCheck` and the codegen refusal; `@RequiresRouteGuard` and
  `RouteParamsGuard.covers`. Suites green, 10 mutants RED. Gate next. IN REVIEW.
- 2026-12-10: items 1 and 6 round 1 (rung 1) NOT clean (MAJOR: coverage by supertype); ledger copied; fixed on
  wt/routes (exact coverage, `RequiredGuardsBootCheck`, body refusal, message per marker, tests, KDocs, residuals).
  Round 2 next. IN REVIEW.
- 2026-12-10: round 2 (rung 2) CLEAN in all three charters; the coordinator's MINOR batch done on wt/routes (CHANGELOG
  lines, `Routes` DSL note, body KDocs, body e2e with saas, literal two-route message). The coordinator checks the
  diff and merges.
- 2026-12-10: items 1 and 6 merged into master (`e551ec134`; core 815, rest 156, codegen 105, saas 84, all 816,
  demo 67, all green). Status PAUSED: items 3 to 5 parked. DOCS follow-up ULTRA-00394.
