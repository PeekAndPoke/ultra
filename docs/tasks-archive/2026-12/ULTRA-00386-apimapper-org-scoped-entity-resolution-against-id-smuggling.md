# ULTRA-00386: ApiMapper: org-scoped entity resolution against id smuggling (design)

> **Status (2026-12-10): DONE.** Decided (A, D1 to D6 as recommended); implemented on the routes track, strict gate pending.
>
> **Part of:** ULTRA-00250 (Epic: Route auth and error disclosure)

## Why this exists

Entity ids carried in a request BODY bypass the URL-parameter org guard (ULTRA-00097 item 2, ULTRA-00095 scenario 6). The maintainer's approach, proven in another project: an **ApiMapper**. Every entity an API handler touches is resolved through it. It is created per call with the org of the calling user, provided through kontainer, and consumes the provider of the current user record. Every lookup is "filter by org and id":

```kotlin
fun ApiMapper.getSomeEntity(id: String) = someEntityRepo.findByOrgAndId(org = org, id = id)
```

An id from another org, smuggled in a body, then finds nothing.

## Decide before implementing

The maintainer (2026-12-09): a DESIGN first, written by the routes track; no code until the maintainer approves it. The design settles: where it lives (funktor/core or funktor/saas, since org is a saas concept); how repositories expose `findByOrgAndId` (vault, Karango, Monko); how handlers are kept from bypassing it (a boot check like the route checks?); how cross-org operator actions are expressed; how it relates to the URL-parameter guard and the OrgAware linter (ULTRA-00094).

## Plan summary for the maintainer (2026-12-10, routes track; to agree before any code)

What today's code does with an id in a body (master e551ec134), which the plan must close:
- `Ref<X>` in a body: resolved lazily through `findById` of any org (`ultra/vault/.../slumber/RefCodec.kt:56-74`). A
  foreign id loads the foreign row.
- `Stored<X>` in a body: not loaded at all; built from the client's JSON (`StoredAwaker.kt:23-33`), so `_id`, `org`
  and every field are what the client sent.
- A plain `String` id in a body: the handler calls `repo.findById(id)` itself; nothing checks the org.
- URL params are covered (`OrgIsolationGuard`, `OrgIsolationBootCheck`); since 2026-12-10 a body that implements a
  guard marker refuses the start (`RequiredGuardsBootCheck.kt:43`).

Decisions, the expensive-to-reverse first:

**D1. What a request body may carry for an org-owned entity (expensive: it breaks apps that do it today).**
Example: `data class MoveInvoice(val invoice: Ref<Invoice>, val target: Ref<Project>)` posted to
`/orgs/{org}/invoices/move`.
- A: the start refuses a body type that holds `Ref<X>` or `Stored<X>` with `X : OrgAware`, walking the body's
  properties (unlike the marker check, which reads only the declared type); bodies carry ids (`String` or typed ids)
  that the handler resolves through the ApiMapper.
- B: make `RefCodec` org-aware: during a request it resolves through the caller's org and returns nothing for a
  foreign id; `Stored<X>` in bodies stays as it is.
- C: no structural rule; docs and the review skill only.
- Recommendation: A. It turns the leak into a start error with a fix text, keeps the vault codec free of request
  state, and removes the client-built `Stored` trap. B hides a request-scoped org inside a general codec and does
  not fix `Stored`. C leaves the hole open by default.

**D2. Where the org comes from, and what a superuser gets (expensive: every handler inherits it).**
Example: a superuser with no selected org calls `POST /orgs/acme/invoices/move`.
- A: the session's selected org (`UserPermissions.org`), the same source as `OrgIsolationGuard`; a caller without a
  selected org gets an ApiMapper that finds nothing. A superuser gets no implicit bypass; cross-org operator work uses
  an explicitly named operator mapper (ties to ULTRA-00094 item 5, parked).
- B: the route's `{org}` param (already caller-bound by the guard), so a superuser acts within the org in the URL.
- C: superusers bypass the org filter everywhere.
- Recommendation: B where the route is `OrgAwareParam` (the org is then bound and consistent with the URL), else A.
  C makes every superuser token a cross-org skeleton key.

**D3. Where it lives and its shape (medium: public API).**
- funktor/saas (org, `OrgAware`, `Organisation` live there): `class ApiMapper(org, database)`, created per call by
  kontainer from the current user (a `dynamic` service, like `RestCodec`), with one generic loader
  `suspend fun <X : OrgAware> load(repo: Repository<X>, id: String?): Stored<X>?` and app-side named extensions:

```kotlin
// before: any org's invoice
val invoice = invoiceRepo.findById(body.invoiceId) ?: return notFound()
// after: a foreign id finds nothing, answered like a missing row
val invoice = mapper.load(invoiceRepo, body.invoiceId) ?: return notFound()
fun ApiMapper.getInvoice(id: String) = load(invoiceRepo, id)
```

**D4. How the org filter runs in storage (medium: per backend).**
- A: `findById`, then `entity.org hasSameIdAs org` in memory, a foreign row returns null. One code path for Karango
  and Monko; same comparison as `OrgIsolationGuard`.
- B: a `findByOrgAndId` query per backend (Karango AQL, Monko filter).
- Recommendation: A for single ids (identical result, no per-backend code; the row is loaded but never returned);
  B only later, for list queries, where in-memory filtering would page wrongly.

**D5. Bypass (cheap to change later).** Handlers can still call `repo.findById`. Options: convention, docs and a
review-skill rule; or hiding repositories of `OrgAware` types from handlers (large change). Recommendation:
convention plus D1's start check; hiding repositories is out of proportion.

**D6. Foreign vs missing (cheap).** Both return null; the handler answers 404, identical to a genuine miss, as the
URL guard does.

Tests the work will need: e2e on both backends (`MatrixTest2d`): a body carrying another org's id finds nothing;
the D1 start refusal with its exact message; mutants on the org comparison and the start check.

## Plan (2026-12-10, routes track; decided A, D1 to D6 as recommended)

### D1: start refusal (funktor/saas `OrgAwareBodyBootCheck`, a `RouteBootCheck`)

- Walks the declared body type: its type arguments, the primary-constructor parameters of each class (what the body
  codec fills from the client), and for polymorphic classes (sealed, or `Polymorphic.Parent`) their children and
  default types. Each class once (cycle-safe). Classes of `kotlin.*` and `java.*` are not entered; their type
  arguments are (`List<Ref<X>>`, `Map<String, Stored<X>>`).
- Refuses every `Storable` subtype (`Ref`, `Stored`, `New`, `Storable`) whose X is org-owned, by the same rule as the
  params check (`OrgIsolationBootCheck`): X is `OrgAware`, or the repository storing X, else X's polymorphic hierarchy,
  can return an `OrgAware` row. That rule moves into one shared internal helper used by both checks.
- One error per route, naming the paths, for example (text as built, after gate rounds 1 and 2):
  "Route 'POST /orgs/{org}/invoices/move': body 'MoveInvoice' carries org-owned (OrgAware) entities (invoice:
  Ref<Invoice>, lines[]: Stored<Line>), but an entity in a request body is never org-checked: a Ref loads the row its
  id names, in any collection and any org; a Stored or New is built from the client's JSON. Fix: carry the id (a
  String) and load it in the handler with ApiMapper.load(repo, id)."
  For a refused `New` it ends "...ApiMapper.load(repo,
  id); for a New, carry the fields and build the entity in the handler, with the org from apiMapper.org."
- A failure to list the types (as in the params check) refuses the start with an error naming it (fail closed).

### D2, D3, D6: `ApiMapper` (funktor/saas, `isolation/ApiMapper.kt`)

```kotlin
class ApiMapper(userProvider: UserProvider, operatorAccess: SaasOperatorAccess?) {
    /** The session's selected org; null finds nothing. */
    val org: OrgId?
    /** The row of [id] when it is OrgAware and belongs to [org]; else null. (As built: one `<X : Any>` per class.) */
    suspend fun <X : Any> load(repo: Repository<X>, id: String?): Stored<X>?
    /** For an operator (ULTRA-00044) a loader bound to [org]; null for everyone else. */
    fun operatorIn(org: Stored<Organisation>): OperatorMapper?
}
inline val RoutingContext.apiMapper: ApiMapper  // plus ApplicationCall, KontainerAware
```

- Registered as `dynamic(ApiMapper::class)` by the saas module, so each request gets its own with its caller.
- The org: decided "the route's `{org}`, else the session's selected org". On an `OrgAwareParam` route the guard
  already passes a non-operator only when `{org}` IS the selected org, so the selected org gives the same org on
  every request a handler sees; an operator crossing orgs gets the route's org only through `operatorIn(params.org)`,
  the explicit operator mapper the decision asks for. So the mapper needs no access to the params.
- A superuser that is not an operator gets the plain mapper of its selected org (no bypass).
- D6: missing and foreign both give null; the handler answers 404.

Example handler, before and after:

```kotlin
// before: any org's invoice
val invoice = invoiceRepo.findById(body.invoiceId) ?: return@handle ApiResponse.notFound()
// after: a foreign id finds nothing, answered like a missing row
val invoice = apiMapper.load(invoiceRepo, body.invoiceId) ?: return@handle ApiResponse.notFound()
```

### D4: storage

`repo.findById(id)`, then the runtime value must be `OrgAware` with `OrgId.parseOrNull(value.org._id) == org`; else
null. One code path for both backends; list queries are not part of this ticket.

### D5: bypass

Handlers can still call `repo.findById`: convention plus the D1 check. A CHANGELOG line and the saas KDoc name
ApiMapper as the way to load body ids.

### What breaks (CHANGELOG Breaking lines)

- funktor saas: a route whose request body holds `Ref`, `Stored`, `New` or `Storable` of an org-owned type refuses
  the start: X is `OrgAware`, or the repository storing X, or X's polymorphic hierarchy, can return an `OrgAware` row.
  The value of a `Stored`, `New` or `Storable` is walked too. Fix: carry the id and load it with
  `ApiMapper.load(repo, id)`.
- funktor saas: EVERY `Ref` in a request body (and every `Storable`, treated like a `Ref`, fail closed) refuses the
  start once any repository of the app can return an `OrgAware` row (with a saas storage backend: `OrgMember` is
  `OrgAware`), and without a `Database`: a `Ref` id names its own collection, whatever its declared type.
- funktor saas: X's own hierarchy (X, its children, its default types) counts besides what X's repository lists.
- funktor saas: the saas module needs a `UserProvider` (`ultraSecurity(...)`; `funktor(...)` installs it) for the
  per-request `ApiMapper`; a kontainer with `funktorSaas` but without it fails kontainer validation.
- funktor saas: a body whose types cannot be listed refuses the start: `Ref<*>` or another star projection, a
  `Polymorphic.Parent` childTypes cycle, a generic `Stored<T>`.

Added: funktor saas `ApiMapper` (per-call, org-scoped loading of ids from request bodies:
`suspend fun <X : Any> load(repo: Repository<X>, id: String?): Stored<X>?`, which returns a row only when it is
`OrgAware` and in the org, also for a base-type repository; `operatorIn` for operators)
with the `apiMapper` accessors on `KontainerAware`, `ApplicationCall` and
`RoutingContext`; `OrgAwareBodyBootCheck` (registered by the saas module).

### Tests

- funktor/all e2e, both backends through `MatrixTest2d` (backend x caller/id shape): a body id of the own org loads
  (200); a foreign org's id, a missing id and a non-OrgAware row answer 404 identically; a caller without a selected
  org gets 404; a super-user that is not an operator gets 404 for a foreign id; an operator gets the foreign row only
  through `operatorIn`; `operatorIn` is null for a non-operator.
- Start refusal: one refused-start spec per shape (direct `Ref<X>`, `Stored<X>` nested in a property, `List<New<X>>`,
  a sealed body whose child holds one, a base type whose repository returns OrgAware), each with the exact message;
  a body with plain ids starts.
- Mutants: the org comparison dropped; the `OrgAware` runtime check dropped; `operatorIn` without the operator test;
  the walker not entering ctor params / type args / polymorphic children; the check not registered.

## Implementation (2026-12-10, routes track)

- `isolation/OrgOwnedTypes.kt` (internal): the "can X be an OrgAware row" rule, moved out of `OrgIsolationBootCheck`
  unchanged; both checks use it.
- `isolation/OrgAwareBodyBootCheck.kt`: the D1 walker as planned, registered by the saas module after the guard.
- `isolation/ApiMapper.kt`: `load(repo, id)`, `org`, `operatorIn(org)` returning `ApiMapper.OperatorMapper?`;
  `dynamic(ApiMapper::class)` in the saas module; accessors `apiMapper` on `KontainerAware`, `ApplicationCall`,
  `RoutingContext`. The `UserProvider` parameter is non-null (read lazily); the saas storage specs install
  `ultraSecurity` (gate round 1).
- `load`: one `suspend fun <X : Any> load(repo: Repository<X>, id: String?)` per class (gate round 2 dropped the
  `X : OrgAware` overload and `@JvmName`); only a row whose runtime value is `OrgAware` and in the org loads, so a
  base-type repository works too (gate round 1, D-m4).
- Round 1 corrected an earlier claim here: dropping `org == null` from the early return is NOT equivalent. A row whose
  org id is a bare key ("acme") parses to null, equal to a caller's missing org; the mutant then serves it (AE8, AE8e
  RED on both backends).
- Test visibility: `createOrgIsolationBlueprint`, `OPERATOR_TYPE`, `isoToken` (OrgIsolationE2eSpec) and `startError`
  (RouteStartChecksE2eSpec) are now `internal`, shared with the new specs.

### Tests

- saas `OrgAwareBodyBootCheckSpec` (first 8, after rounds 1 and 2: 15): plain ids start; the exact message for
  `Ref<BbThing>`; nested property (`inner.s`), property type arguments (`lines[]`, `things[]` of a Map), the body's
  own type arguments (`List<New<BbThing>>`, with the New fix text); a sealed body's child (`body(Move).t`); a base
  type whose hierarchy returns OrgAware; a self-referencing body starts; `BbPlainRef` (a Ref of a non-org type) is
  refused without a Database and with an OrgAware repository, starts with plain repositories only (round 1, M2); a
  star projection and a childTypes cycle refuse as unknown; a route without a body is skipped; plus the round 1 and 2
  specs below.
- funktor/all `ApiMapperE2eSpec`, both backends through `matrixTest2d` (backend x case, 14 after round 1): own row
  200; foreign row, missing id, no selected org, a super-user's foreign row, an operator's foreign row through the
  plain mapper and a bare-key row for a caller without an org all 404.
  Per backend: `operatorIn` gives an operator the route org's row (200) and not another org's (404); a
  super-user of another type in that very org gets 404 (`operatorIn` is null).
- funktor/all `ApmRefBodyRefusedE2eSpec`: a full app with a `Ref<KaWidget>` body refuses the start with the message.
- Mutants of the first implementation (all RED, every restore cmp-identical; script
  `.build-claude/tools/u386-mutants.sh`):

| Mutant | Change | RED in |
|---|---|---|
| AD1 | ctor params not entered | saas unit, 5 tests |
| AD2 | type arguments not walked | saas unit |
| AD3 | polymorphic variants not walked | saas unit |
| AD4b | only `Stored` counted (Ref, New, Storable missed); AD4 did not compile and is not counted | saas unit, 3 |
| AD5 | the direct `OrgAware` branch dropped | saas unit, 3 (message) |
| AD7 | the cycle guard dropped | saas unit (self-referencing body) |
| AC1 | the org comparison dropped | e2e, 8: foreign, super-user and operator foreign rows on both backends, operatorIn |
| AC3 | `operatorIn` without the operator test | e2e, both backends |
| AD6 | the check not registered | refused-start e2e |
- Suites (one run under the heavy lock, XML counts): rest 157/0/0 (19 files), saas 96/0/0 (11; +8), funktor/all
  837/0/0 (81; +15), demo 68/0/0 (15), codegen 105/0/0 (9). The demo and funktor/all apps start: no existing body
  carries an org-owned entity.

### Gate

| Round | Rung | Verdict | Fixes |
|---|---|---|---|
| 1 | 2 (strict) | NOT clean: 2 MAJOR, MINORs | see below |
| 2 | 3 (strict) | CLEAN in all three charters; gate done | MINOR batch below |

Round 1 fixes (one commit):
- M1: the value type of a `Stored`, `New` or `Storable` is walked (not of a `Ref`, not when the entity is refused
  itself). Specs `New<BbRefHolder>` and `Stored<BbStoredListHolder>`.
- M2 (decision (a)): a `Ref` or `Storable` counts as org-owned when any repository of the `Database` can return an
  `OrgAware` row (`OrgOwnedTypes.orgAwareRepositoryNames`), and without a `Database` (fail closed); the message says a
  Ref id names its own collection (a `Storable` is treated like a `Ref`, fail closed; it does not decode to one).
  `BbPlainRef` is refused without a Database and with an OrgAware repository, and
  starts with only plain repositories. E2e on both backends: a body-style `Ref<ApmPlain>` awoken with a widget id
  resolves to the OrgAware widget. Option (b), a typed RefCodec, is pooled.
- `RefPrefixLookupE2eSpec` (ULTRA-00377) posted `List<Ref<Any>>`; M2 refuses that body, so it now posts ids and
  awakes them with the same rest codec in the handler (the RefCodec path it tests is unchanged).
- D-m1: type parameters are walked through their upper bounds; a star projection on any class is "cannot be listed".
- D-m2: spec for the default-type arm (`BbDefaulted`).
- D-m3: ApiMapper KDoc says what an operator gets; e2e: an operator with the plain mapper on a foreign org's
  `OrgAwareParam` route gets 404 (both backends). `forRoute(params)` is pooled.
- D-m4: the base-type overload (above) with `ApiMapperSpec` (unit, fake repositories).
- `UserProvider` is non-null again; the saas storage specs install `ultraSecurity(UltraSecurityConfig.testOnly)`.
- NITs: exhaustive `when` in both `bodyTypeOf` (also `RequiredGuardsBootCheck`), the five delegates in
  `OrgIsolationBootCheck` dropped, `operatorIn` without the Boolean `when`.
- Side effect to know: a raw `OrgAware` value in a body whose `org` is a constructor `Ref` is now refused through M2
  (its `org` Ref counts); raw `OrgAware` values in general stay pooled.
- Mutants (all RED, restores cmp-identical; `.build-claude/tools/u386r1-mutants.sh`): AE1 value walk off (M1); AE2
  Ref rule off (M2); AE3 no-Database arm off; AE4 upper bounds not walked; AE5 star projection ignored; AE6 default
  type arm dropped; AE7 runtime `OrgAware` check inverted (2 unit tests); AE8 / AE8e `org == null` dropped (unit, and
  e2e BARE_KEY_ROW_NO_ORG on both backends).
- Suites (flock, XML): rest 157/0/0 (19 files), saas 105/0/0 (12; +9), funktor/all 841/0/0 (81; +4), demo 68/0/0
  (15), codegen 105/0/0 (9).

Round 2 MINOR batch (one commit):
- Bodies: X's own hierarchy (X, its children, its default types; `OrgOwnedTypes.ownHierarchy`) counts besides what
  X's repository lists. Spec `BbRoBody` (a subtype the base repository does not list, with an OrgAware child).
- E2e, both backends: a sealed `ApmDoc` (OrgAware child with a persisted `org: Ref<Organisation>`, plain child)
  through the base repository: own row 200, plain row 404, foreign row 404.
- CHANGELOG lines above: `UserProvider` needed; "with a saas storage backend"; the single `load` signature.
- Wording: a `Storable` is treated like a `Ref` (fail closed); it does not decode to one (KDoc, comment, ticket).
- Refusal message: for a `New`, carry the fields and build the entity in the handler, with the org from
  `apiMapper.org`.
- One `<X : Any> load` per class, no `@JvmName`.
- NITs: `type()` renamed `walk()`; no second report when `returnable` throws (the value is not walked then);
  `primaryConstructor` inside the try; the unnamed parameter label; `UserProvider` and `org` read `by lazy`; stale
  ticket text (nullable, 12 to 14, BbPlainRef, the example message); long lines.
- Mutants (all RED, restores cmp-identical; `.build-claude/tools/u386r2-mutants.sh`): AF1 own hierarchy ignored; AF2
  New fix text inverted (2); AF3 a failing entity walked again (double report); AF4e runtime `OrgAware` check inverted
  (base-type e2e, both backends).
- Suites (flock, XML): rest 157/0/0 (19 files), saas 107/0/0 (12; +2), funktor/all 843/0/0 (81; +2), demo 68/0/0
  (15).

## The work

- A design section in this ticket, with an example API handler before and after, for the maintainer's review.

## Acceptance

- [ ] Design approved by the maintainer (then implementation tickets).

## History

- 2026-12-10: merged into master (`29a395e6a`); master suites saas 107, rest 157, funktor/all 843, demo 68, all
  green. CHANGELOG lines added. DOCS follow-up: ULTRA-00396. DONE.

- 2026-12-09: created.
- 2026-12-10: plan summary written for the maintainer (D1 body shape, D2 org source and superusers, D3 home and API,
  D4 storage filter, D5 bypass, D6 404); still DESIGNED, no code until agreed.
- 2026-12-10, maintainer: "A: refuse + ApiMapper (Rec.)": the start refuses `Ref`/`Stored` of `OrgAware` types
  anywhere in a request body; bodies carry plain ids, resolved per call by an `ApiMapper` in funktor/saas that loads
  by id and checks the org (the route's `{org}`, else the session's selected org); a foreign id answers 404 like a
  missing one; superusers only through an explicit operator mapper. (D1 to D6 as recommended in the plan summary.)
- 2026-12-10: plan written (OrgAwareBodyBootCheck, ApiMapper with `load` and `operatorIn`, in-memory org check,
  tests on both backends); implementation follows in its own commit.
- 2026-12-10: implemented (OrgAwareBodyBootCheck, ApiMapper, OrgOwnedTypes); mutants RED; sent for the strict gate.
- 2026-12-10: gate round 1 (rung 2) NOT clean, 2 MAJOR (M1 value walk, M2 any Ref); all "to fix" rows done in
  one commit.
- 2026-12-10: gate round 2 (rung 3) CLEAN, gate done; MINOR batch in one commit.
- 2026-12-10: DONE.
